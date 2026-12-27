package com.dvplayer.data

import android.content.Context
import com.dvplayer.core.SourceConfig
import com.dvplayer.core.config.SourceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 本地源（local / strm）保存 → 重开的持久化语义。
 *
 * 钉住用户报的「手动录入保存后，再次打开没有了」在数据层不成立：
 * [DvRepository.addSource] 落盘后，冷启动回读（`SourceStore.load()`，
 * 与 [DvRepository.connect] 读的是同一份）本地源原样在列——base / paths /
 * kind 都不丢。界面侧「再次打开目录栏空了」的根因在编辑表单预填
 * （SourceAddress.parse 把纯路径解析成 null），由 ui-phone 的
 * LocalSourceFormTest 钉住修复。
 *
 * 存储是 SharedPreferences + JSON，用 Robolectric 的真实现；测试模式参照
 * [DvRepositoryLineSwitchTest]。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalSourcePersistenceTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearStore() {
        context.getSharedPreferences("dv_sources", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    /** 落盘的那份配置；「重开回读」与冷启动读的是同一份。 */
    private fun stored(id: String): SourceConfig? =
        SourceStore(context).load().firstOrNull { it.id == id }

    /** 表单提交产出的本地源配置（与 AddSourceSheet.submit 同形：单目录只写 base）。 */
    private fun localConfig(id: String, base: String, paths: List<String> = emptyList()) =
        SourceConfig(
            id = id,
            name = "本地文件夹",
            kind = "local",
            base = base,
            paths = paths,
            dataDir = "",
        )

    @Test
    fun `single-dir local source survives save and reload`() {
        val repo = DvRepository(context)
        repo.addSource(localConfig("s-local1", "/sdcard/Movies"))

        val persisted = stored("s-local1")
        assertTrue("保存后重开，本地源必须还在", persisted != null)
        assertEquals("/sdcard/Movies", persisted!!.base)
        assertEquals("local", persisted.kind)
        assertTrue("单目录只写 base，paths 留空", persisted.paths.isEmpty())
    }

    @Test
    fun `multi-dir local source keeps every path`() {
        val repo = DvRepository(context)
        val dirs = listOf("/sdcard/Movies", "/sdcard/TV Shows", "/sdcard/Download/films")
        repo.addSource(localConfig("s-local2", dirs.first(), dirs))

        val persisted = stored("s-local2")!!
        assertEquals(dirs.first(), persisted.base)
        assertEquals("多目录要整份存下，重开一个都不能少", dirs, persisted.paths)
    }

    @Test
    fun `strm source survives save and reload`() {
        val repo = DvRepository(context)
        repo.addSource(
            SourceConfig(
                id = "s-strm1",
                name = "STRM 文件夹",
                kind = "strm",
                base = "/sdcard/strm",
                onlineScrape = true,
            ),
        )

        val persisted = stored("s-strm1")!!
        assertEquals("strm", persisted.kind)
        assertEquals("/sdcard/strm", persisted.base)
        assertTrue("STRM 的联网刮削开关也要原样回来", persisted.onlineScrape)
    }

    @Test
    fun `local source coexists with server sources after reload`() {
        val repo = DvRepository(context)
        repo.addSource(localConfig("s-local3", "/sdcard/Movies"))
        repo.addSource(
            SourceConfig(
                id = "s-emby1",
                name = "Emby",
                kind = "emby",
                base = "http://10.0.0.11:8096",
            ),
        )

        val all = SourceStore(context).load()
        assertEquals(listOf("s-local3", "s-emby1"), all.map { it.id })
        assertEquals("/sdcard/Movies", all.first { it.id == "s-local3" }.base)
        assertEquals("http://10.0.0.11:8096", all.first { it.id == "s-emby1" }.base)
    }

    @Test
    fun `editing a local source keeps id and replaces in place`() {
        val repo = DvRepository(context)
        repo.addSource(localConfig("s-local4", "/sdcard/Movies"))
        // 编辑保存：同 id 覆盖（AddSourceSheet 编辑时沿用 initial.id）。
        repo.addSource(localConfig("s-local4", "/sdcard/Movies", listOf("/sdcard/Movies", "/sdcard/TV Shows")))

        val all = SourceStore(context).load()
        assertEquals("编辑是同 id 覆盖，不会多出一条", 1, all.count { it.id == "s-local4" })
        assertEquals(listOf("/sdcard/Movies", "/sdcard/TV Shows"), all.single { it.id == "s-local4" }.paths)
    }
}