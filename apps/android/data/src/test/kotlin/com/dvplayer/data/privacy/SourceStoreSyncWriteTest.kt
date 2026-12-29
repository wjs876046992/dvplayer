package com.dvplayer.data.privacy

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.dvplayer.core.SourceConfig
import com.dvplayer.core.config.SourceStore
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
class SourceStoreSyncWriteTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearStore() {
        context.getSharedPreferences("dv_sources", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun cfg(id: String, credential: String = "") = SourceConfig(
        id = id,
        name = id.uppercase(),
        kind = "emby",
        base = "http://127.0.0.1:8096",
        credential = credential,
    )

    @Test
    fun upsertSyncPersistsSanitizedConfigAndReturnsTrue() {
        val store = SourceStore(context)
        assertTrue(store.upsertSync(cfg("A", credential = "plain-secret")))

        val raw = context.getSharedPreferences("dv_sources", Context.MODE_PRIVATE)
            .getString("sources_json", null)
            .orEmpty()
        assertFalse(raw.contains("plain-secret"))
        assertEquals(listOf("A"), store.load().map { it.id })
        assertEquals("", store.load().single().credential)
    }

    @Test
    fun commitFailureReturnsFalseAndLeavesExistingSourcesUntouched() {
        val realPrefs = context.getSharedPreferences("dv_sources", Context.MODE_PRIVATE)
        val seedStore = SourceStore(context)
        assertTrue(seedStore.upsertSync(cfg("A")))
        val beforeRaw = realPrefs.getString("sources_json", null)

        val failingPrefs = proxyPrefs(realPrefs) { method, _ ->
            if (method == "edit") failingEditor() else null
        }
        val failingStore = SourceStore(FailingPrefsContext(context, failingPrefs))

        assertFalse(failingStore.upsertSync(cfg("B")))
        assertFalse(failingStore.saveSync(listOf(cfg("B"))))
        assertEquals(beforeRaw, realPrefs.getString("sources_json", null))
        assertNull(realPrefs.getString("other", null))
    }

    private class FailingPrefsContext(
        base: Context,
        private val failingPrefs: SharedPreferences,
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            if (name == "dv_sources") failingPrefs else super.getSharedPreferences(name, mode)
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
