package com.dvplayer.data.privacy

import android.content.Context
import android.content.SharedPreferences
import com.dvplayer.core.SourceConfig
import com.dvplayer.core.config.SourceStore
import com.dvplayer.core.privacy.PrivacySourceRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PrivacySourceStoreTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearStores() {
        context.getSharedPreferences("dv_private_sources", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("dv_sources", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun recordsPersistAcrossInstancesAndRemoveIndependently() {
        val store = PrivacySourceStore(context)
        val withPassword = PrivacySourceRecord.passwordProtected("pw", iterations = 1_000)
        val withoutPassword = PrivacySourceRecord.passwordless()

        assertTrue(store.save("server-pw", withPassword))
        assertTrue(store.save("server-open", withoutPassword))

        val reloaded = PrivacySourceStore(context).loadAll()
        assertTrue(reloaded is PrivacyLoadResult.Loaded)
        val map = (reloaded as PrivacyLoadResult.Loaded).records
        assertEquals(withPassword, map["server-pw"])
        assertEquals(withoutPassword, map["server-open"])
        assertTrue(map.getValue("server-pw").hasPassword)
        assertFalse(map.getValue("server-open").hasPassword)

        assertTrue(store.remove("server-pw"))
        val afterOneRemove = (PrivacySourceStore(context).loadAll() as PrivacyLoadResult.Loaded).records
        assertFalse(afterOneRemove.containsKey("server-pw"))
        assertEquals(withoutPassword, afterOneRemove["server-open"])

        assertTrue(store.remove(listOf("server-open", "nonexistent")))
        assertTrue((PrivacySourceStore(context).loadAll() as PrivacyLoadResult.Loaded).records.isEmpty())
    }

    @Test
    fun brokenSingleValueProducesProtectedRecordWithoutDroppingKey() {
        val prefs = context.getSharedPreferences("dv_private_sources", Context.MODE_PRIVATE)
        val good = PrivacySourceRecord.passwordless()
        prefs.edit()
            .putString("good", PrivacySourceRecord.toJson(good))
            .putString("broken-json", "{oops")
            .putString("empty-object", "{}")
            .commit()

        val loaded = PrivacySourceStore(context).loadAll() as PrivacyLoadResult.Loaded
        assertEquals(good, loaded.records["good"])
        for (key in listOf("broken-json", "empty-object")) {
            val record = loaded.records[key]
            assertTrue(record != null && record.hasPassword)
            assertFalse(record!!.isWellFormed)
            assertFalse(record.verify(""))
        }
        assertTrue(prefs.contains("broken-json"))
        assertTrue(prefs.contains("empty-object"))
        assertTrue(PrivacySourceStore(context).get("broken-json")!!.hasPassword)
    }

    @Test
    fun missingKeyReadsAsNull() {
        assertNull(PrivacySourceStore(context).get("never-saved"))
    }

    @Test
    fun storeLevelReadExceptionReturnsFailedSignalWithoutOverwriting() {
        val realPrefs = context.getSharedPreferences("dv_private_sources", Context.MODE_PRIVATE)
        val record = PrivacySourceRecord.passwordless()
        PrivacySourceStore(realPrefs).save("keep-me", record)
        val beforeRaw = realPrefs.getString("keep-me", null)

        val throwingPrefs = proxyPrefs(realPrefs) { method, args ->
            if (method == "getAll") throw IllegalStateException("simulated read failure")
            null
        }
        val result = PrivacySourceStore(throwingPrefs).loadAll()
        assertEquals(PrivacyLoadResult.Failed, result)
        assertEquals(beforeRaw, realPrefs.getString("keep-me", null))
        assertEquals(realPrefs.getString("keep-me", null), PrivacySourceStore(realPrefs).get("keep-me")?.let { PrivacySourceRecord.toJson(it) })
    }

    @Test
    fun commitFailureIsReportedAsFalse() {
        val realPrefs = context.getSharedPreferences("dv_private_sources", Context.MODE_PRIVATE)
        val failingPrefs = proxyPrefs(realPrefs) { method, args ->
            when (method) {
                "edit" -> failingEditor()
                else -> null
            }
        }
        val store = PrivacySourceStore(failingPrefs)
        assertFalse(store.save("a", PrivacySourceRecord.passwordless()))
        assertFalse(store.remove("a"))
        assertFalse(store.restore(mapOf("a" to null)))
        assertTrue(realPrefs.all.isEmpty())
    }

    @Test
    fun restoreRollsBackToPreviousValuesAndDeletesNewKeys() {
        val store = PrivacySourceStore(context)
        val oldA = PrivacySourceRecord.passwordProtected("old", iterations = 1_000)
        val newA = PrivacySourceRecord.passwordProtected("new", iterations = 1_000)
        assertTrue(store.save("A", oldA))

        val before = mapOf("A" to store.get("A"), "B" to store.get("B"))
        assertTrue(store.save("A", newA))
        assertTrue(store.save("B", PrivacySourceRecord.passwordless()))

        assertTrue(store.restore(before))
        assertEquals(oldA, store.get("A"))
        assertNull(store.get("B"))
    }

    @Test
    fun privacyFieldsNeverEnterDvSourcesJson() {
        val source = SourceConfig(id = "cloud-1", name = "Nas", kind = "emby", base = "http://127.0.0.1:8096")
        SourceStore(context).save(listOf(source))
        val record = PrivacySourceRecord.passwordProtected("super-private-pw", iterations = 1_000)
        assertTrue(PrivacySourceStore(context).save(source.id, record))

        val rawSources = context.getSharedPreferences("dv_sources", Context.MODE_PRIVATE)
            .getString("sources_json", null).orEmpty()
        for (needle in listOf("hasPassword", "salt", "hash", "iterations", "super-private-pw", record.hash)) {
            assertFalse("dv_sources leaked $needle", rawSources.contains(needle))
        }
        assertEquals(listOf(source.id), SourceStore(context).load().map { it.id })
    }

    private fun proxyPrefs(
        delegate: SharedPreferences,
        overrideCall: (method: String, args: Array<out Any?>) -> Any?,
    ): SharedPreferences = Proxy.newProxyInstance(
        SharedPreferences::class.java.classLoader,
        arrayOf(SharedPreferences::class.java),
    ) { _, method, args ->
        overrideCall(method.name, args ?: emptyArray()) ?: when (method.name) {
            "getAll" -> delegate.all
            "getString" -> delegate.getString(args[0] as String, args[1] as String?)
            "contains" -> delegate.contains(args[0] as String)
            "edit" -> delegate.edit()
            else -> method.invoke(delegate, *(args ?: emptyArray()))
        }
    } as SharedPreferences

    private fun failingEditor(): SharedPreferences.Editor {
        lateinit var self: SharedPreferences.Editor
        self = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "commit" -> false
                "apply" -> Unit
                else -> self
            }
        } as SharedPreferences.Editor
        return self
    }
}
