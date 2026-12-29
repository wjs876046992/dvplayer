package com.dvplayer.ui.phone.screens

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.dvplayer.core.CoreException
import com.dvplayer.core.ItemSource
import com.dvplayer.core.ListQuery
import com.dvplayer.core.MediaDetail
import com.dvplayer.core.MediaItem
import com.dvplayer.core.Page
import com.dvplayer.core.Person
import com.dvplayer.core.PlayRecord
import com.dvplayer.data.DvRepository
import com.dvplayer.design.DvTheme
import com.dvplayer.ui.phone.ui.LocalRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 详情页「标记已看」钮跟选中集同步的整页交互（纯逻辑见 [DetailWatchedSyncTest]）。
 *
 * 回归口径（实报场景）：剧集详情进页自动选中续播集，改选已看过的集后动作行钮
 * 必须跟着显示已看态、点击取消的是选中的那一集（不再标剧容器）；改选未看集
 * 回未标记态。电影没有选中集，钮仍按条目级 isWatched、标条目本身（原行为不劣化）。
 *
 * 取数走 [FakeRepo] 注入（核心 JNI 在 JVM 不可用，与 DetailRetentionUiTest
 * 同一注入口径）；寄存缓存按（仓库, 条目 id）键控，每个用例独立仓库实例。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// 视口加高到 1200dp：详情页内容被 heightIn(min = LocalDvWindow.height) 撑高，
// 默认视口下选集行整体在视口外、视口外的 item 不组合（同 DetailRetentionUiTest）。
@Config(sdk = [35], qualifiers = "w411dp-h1200dp")
class DetailWatchedSyncUiTest {

    @get:Rule
    val compose = createComposeRule()

    /** 取数替身：setWatched 只记调用（不真写核心），其余取数口按夹具给。 */
    private class FakeRepo(context: Context) : DvRepository(context) {
        val details = mutableMapOf<String, MediaDetail>()
        val childPages = mutableMapOf<String, List<MediaItem>>()
        var recordList: List<PlayRecord> = emptyList()
        val setWatchedCalls = mutableListOf<Pair<String, Boolean>>()

        override suspend fun detail(itemId: String): MediaDetail =
            details[itemId] ?: throw CoreException("没有夹具：$itemId")

        override suspend fun children(
            parentId: String,
            page: Int,
            pageSize: Int,
            query: ListQuery?,
        ): Page<MediaItem> {
            val items = childPages[parentId].orEmpty()
            return Page(items = items, total = items.size.toLong(), page = page, pageSize = pageSize)
        }

        override suspend fun records(): List<PlayRecord> = recordList

        override suspend fun people(itemId: String): List<Person> = emptyList()

        override suspend fun detailVersions(
            itemId: String,
            currentOnly: Boolean,
            privateSessionSourceId: String?,
        ): List<ItemSource> = emptyList()

        override suspend fun setWatched(itemId: String, watched: Boolean) {
            setWatchedCalls += itemId to watched
        }
    }

    private fun episode(id: String, number: Int, isWatched: Boolean? = null, progress: Double = 0.0) =
        MediaItem(
            id = id,
            title = "第${number}集",
            kind = "episode",
            sourceId = "s1",
            episodeNumber = number,
            isWatched = isWatched,
            progress = progress,
        )

    private fun record(itemId: String, positionSeconds: Long, durationSeconds: Long) =
        PlayRecord(
            itemId = itemId,
            title = itemId,
            sourceId = "s1",
            positionSeconds = positionSeconds,
            durationSeconds = durationSeconds,
            lastPlayed = 1_700_000_000L,
        )

    private fun render(repo: FakeRepo, itemId: String) {
        compose.setContent {
            DvTheme(darkTheme = true) {
                CompositionLocalProvider(LocalRepo provides repo) {
                    DetailScreen(
                        repo = repo,
                        itemId = itemId,
                        onBack = {},
                        onPlay = { _, _, _, _, _ -> },
                        onOpenDetail = {},
                    )
                }
            }
        }
    }

    /** 等文本上屏：取数可能切调度器，waitForIdle 不等它，轮询到存在为止。 */
    private fun awaitText(text: String) {
        val deadline = System.currentTimeMillis() + 30_000
        while (true) {
            compose.waitForIdle()
            if (compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()) return
            if (System.currentTimeMillis() >= deadline) {
                compose.onNodeWithText(text).assertExists()
            }
            Thread.sleep(25)
        }
    }

    private fun awaitCondition(desc: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30_000
        while (true) {
            compose.waitForIdle()
            if (condition()) return
            if (System.currentTimeMillis() >= deadline) fail("等待条件超时：$desc")
            Thread.sleep(25)
        }
    }

    /** 把选集行滚进视口：视口外的 LazyRow item 不组合，集卡片要点得到先得滚进来。 */
    private fun scrollEpisodesIntoView() {
        awaitText("选集")
        compose.onNodeWithText("选集").performScrollTo()
    }

    private fun textCount(text: String): Int =
        compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test
    fun `剧集详情改选已看集后钮跟选中集同步_点击取消那一集`() {
        val repo = FakeRepo(RuntimeEnvironment.getApplication())
        val seriesId = "ws-series"
        repo.details[seriesId] = MediaDetail(id = seriesId, title = "标记同步剧", kind = "series")
        // 第 1 集已看（服务器标记），第 2 集看到 30%。
        repo.childPages[seriesId] = listOf(
            episode("$seriesId-e1", 1, isWatched = true),
            episode("$seriesId-e2", 2, progress = 0.3),
        )
        // 续播点停在第 2 集：进页自动选中它（未看）→ 钮未标记。
        repo.recordList = listOf(record("$seriesId-e2", 18, 60))

        render(repo, seriesId)
        scrollEpisodesIntoView()
        awaitText("第 1 集")

        // 初始选中续播的第 2 集（未看）：钮未标记；第 1 集卡有「已看」角标。
        compose.onNodeWithText("标记已看").assertExists()
        compose.onNodeWithText("已看").assertExists()

        // 改选第 1 集（已看）：钮必须跟过去显示已看态（回归核心）。
        compose.onNodeWithText("第 1 集").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("已观看").assertExists()
        assertEquals(0, textCount("标记已看"))

        // 点击取消标记：目标是选中的第 1 集本身（不再标剧容器），
        // 乐观更新后钮回未标记态、第 1 集角标消失。
        compose.onNodeWithText("已观看").performClick()
        awaitCondition("setWatched(e1, false) 落地") {
            repo.setWatchedCalls == listOf("$seriesId-e1" to false)
        }
        compose.waitForIdle()
        compose.onNodeWithText("标记已看").assertExists()
        assertEquals(0, textCount("已看"))

        // 再点标记：标回第 1 集，钮与角标一起回来。
        compose.onNodeWithText("标记已看").performClick()
        awaitCondition("setWatched(e1, true) 落地") {
            repo.setWatchedCalls == listOf("$seriesId-e1" to false, "$seriesId-e1" to true)
        }
        compose.waitForIdle()
        compose.onNodeWithText("已观看").assertExists()
        assertEquals(1, textCount("已看"))
    }

    @Test
    fun `改选未看集钮回未标记态`() {
        val repo = FakeRepo(RuntimeEnvironment.getApplication())
        val seriesId = "ws-series-2"
        repo.details[seriesId] = MediaDetail(id = seriesId, title = "标记同步剧二", kind = "series")
        // 第 1 集未看、第 2 集已看；续播点停在第 1 集。
        repo.childPages[seriesId] = listOf(
            episode("$seriesId-e1", 1),
            episode("$seriesId-e2", 2, isWatched = true),
        )
        repo.recordList = listOf(record("$seriesId-e1", 5, 60))

        render(repo, seriesId)
        scrollEpisodesIntoView()
        awaitText("第 2 集")

        // 初始选中第 1 集（未看）→ 钮未标记。改选已看的第 2 集 → 已看态。
        compose.onNodeWithText("标记已看").assertExists()
        compose.onNodeWithText("第 2 集").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("已观看").assertExists()
        // 再改回未看的第 1 集 → 回未标记态。
        compose.onNodeWithText("第 1 集").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("标记已看").assertExists()
        assertEquals(0, textCount("已观看"))
    }

    @Test
    fun `电影没有选中集_钮仍按条目级标记条目本身`() {
        val repo = FakeRepo(RuntimeEnvironment.getApplication())
        val movieId = "ws-movie"
        repo.details[movieId] = MediaDetail(id = movieId, title = "标记同步电影", kind = "movie")

        render(repo, movieId)
        awaitText("标记已看")

        // 电影无选集：钮标条目本身，两态切换照旧。
        compose.onNodeWithText("标记已看").performClick()
        awaitCondition("setWatched(movie, true) 落地") {
            repo.setWatchedCalls == listOf(movieId to true)
        }
        compose.waitForIdle()
        compose.onNodeWithText("已观看").assertExists()

        compose.onNodeWithText("已观看").performClick()
        awaitCondition("setWatched(movie, false) 落地") {
            repo.setWatchedCalls == listOf(movieId to true, movieId to false)
        }
        compose.waitForIdle()
        compose.onNodeWithText("标记已看").assertExists()
    }
}