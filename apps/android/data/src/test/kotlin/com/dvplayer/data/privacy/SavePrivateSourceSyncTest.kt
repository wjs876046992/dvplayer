package com.dvplayer.data.privacy

import android.content.Context
import com.dvplayer.core.SourceConfig
import com.dvplayer.core.privacy.PrivacySourceRecord
import com.dvplayer.data.DvRepository
import com.dvplayer.data.LibraryCollageOptions
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SavePrivateSourceSyncTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearStores() {
        context.getSharedPreferences("dv_private_sources", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("dv_sources", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun cfg(id: String) =
        SourceConfig(id = id, name = "Server-$id", kind = "emby", base = "http://127.0.0.1:8096")

    /** 同步源写入失败的注入口：`.commit()` 返回 false 时 persistSourceSync 返回 false。 */
    private class FailingSyncRepo(context: Context) : DvRepository(context) {
        var failSync = false
        override fun persistSourceSync(config: SourceConfig, coverOptions: LibraryCollageOptions?): Boolean =
            if (failSync) false else super.persistSourceSync(config, coverOptions)
    }

    /** 直接走 savePrivateSource 的 false 分支（不抛异常）。 */
    private class FalseSaveSeamRepo(context: Context) : DvRepository(context) {
        override fun savePrivateSourceConfig(config: SourceConfig): Boolean = false
    }

    @Test
    fun syncSourceWriteFailureRollsBackNewPrivacyRecord() = runBlocking {
        val repo = FailingSyncRepo(context)
        repo.failSync = true
        val result = repo.savePrivateSource(cfg("A"), "pw-123")

        assertTrue(result.isFailure)
        assertNull(repo.privacyStore.get("A"))
        assertFalse(repo.isPrivateSource("A"))
        assertTrue(repo.configs.isEmpty())
        assertTrue(repo.privacyRecords.isEmpty())
        assertNull(
            context.getSharedPreferences("dv_sources", Context.MODE_PRIVATE)
                .getString("sources_json", null),
        )
    }

    @Test
    fun syncSourceWriteFailureRestoresPreviousPrivacyRecord() = runBlocking {
        val repo = FailingSyncRepo(context)
        val source = cfg("A")
        repo.addSource(source)
        val priorRecord = PrivacySourceRecord.passwordProtected("old-pw", iterations = 1_000)
        assertTrue(repo.privacyStore.save("A", priorRecord))
        repo.reloadPrivacyRecords()

        repo.failSync = true
        val result = repo.savePrivateSource(source, "new-pw")

        assertTrue(result.isFailure)
        assertEquals(priorRecord, repo.privacyStore.get("A"))
        assertEquals(listOf("A"), repo.configs.map { it.id })
        assertTrue(repo.isPrivateSource("A"))
    }

    @Test
    fun falseSourceSaveResultAlsoRollsBackPrivacyRecord() = runBlocking {
        val repo = FalseSaveSeamRepo(context)
        val source = cfg("B")
        repo.addSource(source)
        val priorRecord = PrivacySourceRecord.passwordless()
        assertTrue(repo.privacyStore.save("B", priorRecord))
        repo.reloadPrivacyRecords()

        val result = repo.savePrivateSource(source, "pw")

        assertTrue(result.isFailure)
        assertEquals(priorRecord, repo.privacyStore.get("B"))
    }
}
