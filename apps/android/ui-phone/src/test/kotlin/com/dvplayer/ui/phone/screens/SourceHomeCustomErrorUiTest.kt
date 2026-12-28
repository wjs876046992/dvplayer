package com.dvplayer.ui.phone.screens

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.dvplayer.core.CoreException
import com.dvplayer.core.HomeFeed
import com.dvplayer.core.HomeSection
import com.dvplayer.core.ListQuery
import com.dvplayer.core.MediaItem
import com.dvplayer.core.MediaLibrary
import com.dvplayer.core.Page
import com.dvplayer.core.PlayRecord
import com.dvplayer.core.SourceConfig
import com.dvplayer.core.SourceConnection
import com.dvplayer.data.DvRepository
import com.dvplayer.design.DvTheme
import com.dvplayer.ui.phone.data.HomeLibraryPrefs
import com.dvplayer.ui.phone.ui.LocalRepo
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicInteger

/**
 * 自定义源首页加载失败的错误态（首页「失败出错误 + 重试」口径的手机版）。
 *
 * 回归钉：自定义（站点类）源首页加载失败时，旧实现静默回退按库拉取，
 * 站点类源没有库时首页整片空白、没有任何出口（桌面端同场景还会误出
 * 「接入第一个媒体库」空态引导）。现在屏上无内容时出错误态（源名 + 原因 +
 * 重试），不出空态文案；屏上有内容时不报错。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class SourceHomeCustomErrorUiTest {

    @get:Rule
    val compose = createComposeRule()

    /** 取数替身：customHome 可配置失败 / 成功；没有库（站点类源口径）。 */
    private class FakeRepo(context: Context) : DvRepository(context) {
        var sourceId: String = ""
        var homeError: Boolean = false
        var homeMessage: String = "站点未返回首页内容"
        var homeFeed: HomeFeed? = null
        var homeCalls = 0

        override suspend fun customHome(sourceId: String): HomeFeed {
            homeCalls++
            if (homeError) throw CoreException(homeMessage)
            return homeFeed ?: throw CoreException(homeMessage)
        }

        override fun libraryOf(sourceId: String): List<MediaLibrary> = emptyList()

        override suspend fun items(
            libraryId: String,
            page: Int,
            pageSize: Int,
            query: ListQuery?,
        ): Page<MediaItem> = Page(items = emptyList(), total = 0)

        override suspend fun records(): List<PlayRecord> = emptyList()
    }

    private fun feedWithSection() = HomeFeed(sections = listOf(
        HomeSection(
            id = "s1", title = "推荐", moreId = null,
            items = listOf(MediaItem(id = "i1", title = "条目一", kind = "movie", sourceId = "x")),
        ),
    ))

    private fun seedCustomSource(repo: FakeRepo, id: String) {
        repo.sourceId = id
        repo.addSource(SourceConfig(id = id, name = "黄果短剧", kind = "custom", base = "http://x"))
        repo.connections[id] = SourceConnection(
            id = id, name = "黄果短剧", kind = "custom", ok = true,
        )
    }

    private fun render(repo: DvRepository, sourceId: String, context: Context) {
        compose.setContent {
            DvTheme(darkTheme = true) {
                CompositionLocalProvider(LocalRepo provides repo) {
                    SourceHomeScreen(
                        repo = repo,
                        sourceId = sourceId,
                        homePrefs = HomeLibraryPrefs(context),
                        onOpenCategory = { _, _ -> },
                        onOpenDetail = {},
                        onOpenSwitcher = {},
                        onOpenMyMedia = {},
                        onOpenWatch = {},
                    )
                }
            }
        }
    }

    @Test
    fun `custom home failure shows error state with retry`() {
        val context = RuntimeEnvironment.getApplication()
        val repo = FakeRepo(context).also {
            seedCustomSource(it, "src-home-err-1")
            it.homeError = true
        }
        render(repo, repo.sourceId, context)
        compose.waitForIdle()
        // 错误态上屏：标题 + 重试按钮 + 源名与失败原因。
        awaitText(compose, "首页加载失败")
        compose.onNodeWithText("重试").assertExists()
        awaitText(compose, "黄果短剧", substring = true)
        awaitText(compose, "站点未返回首页内容", substring = true)
        // 失败时不出空态文案——源不是空的，是这次没加载出来。
        compose.onNodeWithText("这个源里还没有内容").assertDoesNotExist()
    }

    @Test
    fun `custom home success shows content and no error state`() {
        val context = RuntimeEnvironment.getApplication()
        val repo = FakeRepo(context).also {
            seedCustomSource(it, "src-home-err-2")
            it.homeFeed = feedWithSection()
        }
        render(repo, repo.sourceId, context)
        compose.waitForIdle()
        awaitText(compose, "推荐")
        compose.onNodeWithText("首页加载失败").assertDoesNotExist()
        compose.onNodeWithText("这个源里还没有内容").assertDoesNotExist()
    }

    @Test
    fun `retry re-fetches and recovers`() {
        val context = RuntimeEnvironment.getApplication()
        val repo = FakeRepo(context).also {
            seedCustomSource(it, "src-home-err-3")
            it.homeError = true
        }
        render(repo, repo.sourceId, context)
        compose.waitForIdle()
        awaitText(compose, "首页加载失败")

        // 源恢复：重试按钮触发重拉（与下拉刷新同一入口）。
        repo.homeError = false
        repo.homeFeed = feedWithSection()
        compose.onNodeWithText("重试").performClick()

        // 错误态退场、栏目内容上屏。
        awaitText(compose, "推荐")
        compose.onNodeWithText("首页加载失败").assertDoesNotExist()
    }

    /**
     * 源已连上（登录成功），但媒体库列表请求被服务端拒绝（如 Emby /Views 回
     * 403）：旧实现把失败源静默从整表库列表里跳过，首页和「我的媒体」都误报
     * 「还没有内容 / 还没有媒体库」。现在出「媒体库加载失败」+ 原因 + 重试，
     * 重试重取库列表后恢复。
     */
    private class FakeEmbyRepo(context: Context) : DvRepository(context) {
        var sourceId: String = ""
        var libs: List<MediaLibrary> = emptyList()
        var error: String? = "库列表被服务端拒绝（HTTP 403）"
        var onRefresh: (() -> Unit)? = null
        val refreshCalls = AtomicInteger(0)
        /** items 的返回；库列表读取成功前为空（首屏 effect 也拿不到库）。 */
        var itemsResult: List<MediaItem> = emptyList()

        override fun libraryOf(sourceId: String): List<MediaLibrary> =
            libs.filter { it.sourceId == sourceId }

        override suspend fun refreshLibraries() {
            refreshCalls.incrementAndGet()
            onRefresh?.invoke()
        }

        override suspend fun items(
            libraryId: String,
            page: Int,
            pageSize: Int,
            query: ListQuery?,
        ): Page<MediaItem> = Page(items = itemsResult, total = itemsResult.size.toLong())

        override suspend fun records(): List<PlayRecord> = emptyList()

        fun failLibraries(reason: String?) {
            libraryErrors = reason?.let { mapOf(sourceId to it) } ?: emptyMap()
        }

        /** 库列表读取恢复：库清单与失败原因一起换新（真实 refreshLibraries 同口径）。 */
        fun restoreLibraries(libs: List<MediaLibrary>) {
            this.libs = libs
            libraries = libs
            libraryErrors = emptyMap()
        }
    }

    private fun seedEmbySource(repo: FakeEmbyRepo, id: String) {
        repo.sourceId = id
        repo.addSource(SourceConfig(id = id, name = "片库", kind = "emby", base = "http://x"))
        repo.connections[id] = SourceConnection(id = id, name = "片库", kind = "emby", ok = true)
        repo.failLibraries(repo.error)
    }

    @Test
    fun `connected source with failed library fetch shows library error with retry`() {
        val context = RuntimeEnvironment.getApplication()
        val repo = FakeEmbyRepo(context).also { seedEmbySource(it, "src-lib-err-1") }
        render(repo, repo.sourceId, context)
        compose.waitForIdle()
        awaitText(compose, "媒体库加载失败")
        compose.onNodeWithText("重试").assertExists()
        awaitText(compose, "库列表被服务端拒绝（HTTP 403）", substring = true)
        compose.onNodeWithText("这个源里还没有内容").assertDoesNotExist()
        compose.onNodeWithText("这个源还没有媒体库").assertDoesNotExist()
        compose.onNodeWithText("首页加载失败").assertDoesNotExist()
    }

    @Test
    fun `library error retry refetches libraries and recovers`() {
        val context = RuntimeEnvironment.getApplication()
        val repo = FakeEmbyRepo(context).also { seedEmbySource(it, "src-lib-err-2") }
        repo.onRefresh = {
            // 库能读了：先补条目，再放库列表，首屏 effect 一开拉就有内容。
            repo.itemsResult = listOf(
                MediaItem(id = "m1", title = "沙丘", kind = "movie", sourceId = "src-lib-err-2"),
            )
            repo.restoreLibraries(
                listOf(MediaLibrary(id = "lib-1", title = "电影", sourceId = "src-lib-err-2")),
            )
        }
        render(repo, repo.sourceId, context)
        compose.waitForIdle()
        awaitText(compose, "媒体库加载失败")

        compose.onNodeWithText("重试").performClick()
        awaitText(compose, "沙丘")
        assertTrue(repo.refreshCalls.get() > 0)
        compose.onNodeWithText("媒体库加载失败").assertDoesNotExist()
        compose.onNodeWithText("这个源里还没有内容").assertDoesNotExist()
    }
}
