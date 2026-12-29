package com.dvplayer.ui.phone.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 详情页「资源」卡：一行摆放、左右滑动（卡宽定宽与其他端对齐，不再全宽
 * 堆叠），卡内两行左右布局（四端统一口径）：上行源名左、「当前」标右
 * 且单行不折行；下行分辨率 chip 左、进度右；分辨率缺省退版本标签 chip。
 * 用边界矩形钉「左 / 右 / 上下行 / 同一行横排」关系，不靠肉眼读截图。
 *
 * 取数走 [FakeRepo] 注入（核心 JNI 在 JVM 不可用，与 DetailSkeletonUiTest
 * 同一注入口径）；观感截图同 [DetailSkeletonUiTest] 的落盘模式，设
 * `DV_EVIDENCE_DIR` 才导出，常规测试静默跳过。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h1200dp")
class SourceCardLayoutUiTest {

    @get:Rule
    val compose = createComposeRule()

    /** 取数替身：detail 回一部电影，版本行按夹具给资源列表。 */
    private class FakeRepo(context: Context) : DvRepository(context) {
        var sources: List<ItemSource> = emptyList()

        override suspend fun detail(itemId: String): MediaDetail =
            MediaDetail(id = itemId, title = "测试电影", kind = "movie")

        override suspend fun children(
            parentId: String,
            page: Int,
            pageSize: Int,
            query: ListQuery?,
        ): Page<MediaItem> = Page()

        override suspend fun records(): List<PlayRecord> = emptyList()

        override suspend fun people(itemId: String): List<Person> = emptyList()

        override suspend fun detailVersions(
            itemId: String,
            currentOnly: Boolean,
        ): List<ItemSource> = sources
    }

    private fun render(repo: FakeRepo, itemId: String = "item-1") {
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

    /** 等详情带出的资源区进视口：分栏在 hero 之下，整页滚到底再取边界。 */
    private fun awaitSources() {
        val verticalScroller = hasScrollAction() and
            SemanticsMatcher("vertical scroll container") { node ->
                SemanticsProperties.VerticalScrollAxisRange in node.config
            }
        compose.onNode(verticalScroller).performSemanticsAction(
            SemanticsActions.ScrollBy,
        ) { scrollBy -> scrollBy(0f, 10_000f) }
        compose.waitForIdle()
    }

    private fun verticalOverlap(a: androidx.compose.ui.geometry.Rect, b: androidx.compose.ui.geometry.Rect) =
        a.top < b.bottom && b.top < a.bottom

    @Test
    fun `source card renders two-row left-right layout`() {
        val repo = FakeRepo(RuntimeEnvironment.getApplication()).apply {
            // 当前源排第一张（横滑行首张完整可见；boundsInRoot 会被滚动容器
            // 裁剪，视口外节点的边界矩形不可靠，行内关系测首卡）。
            sources = listOf(
                ItemSource(itemId = "item-1", sourceId = "s1", sourceName = "源A", resolution = "4K"),
                ItemSource(itemId = "other", sourceId = "s2", sourceName = "源B", resolution = "1080p", progress = 0.42),
            )
        }
        render(repo)
        compose.waitForIdle()
        awaitSources()

        val name = compose.onNodeWithText("源A").fetchSemanticsNode().boundsInRoot
        val tag = compose.onNodeWithText("当前").fetchSemanticsNode().boundsInRoot
        val chip = compose.onNodeWithText("4K").fetchSemanticsNode().boundsInRoot
        val progress = compose.onNodeWithText("未看").fetchSemanticsNode().boundsInRoot

        // 上行：名左标右、同一行；标在名右侧不叠名。
        assertTrue(
            "「当前」应与源名同一行：name=$name tag=$tag",
            verticalOverlap(name, tag),
        )
        assertTrue("「当前」应在源名右侧", tag.left >= name.right - 2f)
        // 下行：分辨率左、进度右、同一行；进度钉右（chip 与进度之间留白，
        // 不是贴着 chip——weight fill=false 不占位的回归钉在这）。
        assertTrue("分辨率与进度应同一行", verticalOverlap(chip, progress))
        assertTrue("进度应在分辨率右侧", progress.left > chip.right)
        assertTrue(
            "进度应钉在卡右而非贴着 chip：chip.right=${chip.right} progress.left=${progress.left}",
            progress.left - chip.right > 20f,
        )
        // 两行：下行整体在上行之下。
        assertTrue("分辨率行应在源名行之下", chip.top >= name.bottom - 1f)
        // 「当前」单行不折行：高度不超过同字号（11sp 档）的单行进度文字。
        assertTrue(
            "「当前」标折行了：${tag.height} vs 单行 ${progress.height}",
            tag.height <= progress.height + 2f,
        )
    }

    @Test
    fun `source cards lay out in one horizontally scrollable row`() {
        val repo = FakeRepo(RuntimeEnvironment.getApplication()).apply {
            sources = listOf(
                ItemSource(itemId = "other", sourceId = "s1", sourceName = "源A", resolution = "4K"),
                ItemSource(itemId = "item-1", sourceId = "s2", sourceName = "源B", resolution = "1080p"),
            )
        }
        render(repo)
        compose.waitForIdle()
        awaitSources()

        val nameA = compose.onNodeWithText("源A").fetchSemanticsNode().boundsInRoot
        val nameB = compose.onNodeWithText("源B").fetchSemanticsNode().boundsInRoot
        // 一张卡一行：两张卡的源名同一水平线、后卡在先卡右侧（不再上下堆叠）。
        assertTrue("两张源卡应在同一行：A.bottom=${nameA.bottom} B.top=${nameB.top}", verticalOverlap(nameA, nameB))
        assertTrue("第二张卡应在第一张右侧：A.left=${nameA.left} B.left=${nameB.left}", nameB.left > nameA.right)
        // 卡宽定宽（桌面 / TV 同档 250dp），不随屏宽摊满：第二张卡起点
        // 距第一张起点约一个卡宽 + 间距，而非整屏。
        assertTrue(
            "卡宽应定宽而非全宽：B.left-A.left=${nameB.left - nameA.left}",
            (nameB.left - nameA.left) < 411f,
        )
        // 资源行可左右滑动：页面里存在横向滚动容器（语义轴可滚）。
        val horizontalScroller = hasScrollAction() and
            SemanticsMatcher("horizontal scroll container") { node ->
                SemanticsProperties.HorizontalScrollAxisRange in node.config
            }
        compose.onNode(horizontalScroller).assertExists()
    }

    @Test
    fun `source card chip falls back to label when resolution missing`() {
        val repo = FakeRepo(RuntimeEnvironment.getApplication()).apply {
            sources = listOf(
                ItemSource(itemId = "item-1", sourceId = "s1", sourceName = "红果", label = "某短剧.第01集.mp4"),
            )
        }
        render(repo)
        compose.waitForIdle()
        awaitSources()
        // 分辨率缺省：chip 退版本标签，不再空着也不另占一行。
        compose.onNodeWithText("某短剧.第01集.mp4").assertExists()
        compose.onNodeWithText("未看").assertExists()
    }

    /** 观感证据：把资源区滚进视口后整根 View 画进位图落盘（与真机同一套代码）。 */
    @Test
    fun `dump source card png for evidence when env set`() {
        val dir = System.getenv("DV_EVIDENCE_DIR") ?: return
        val repo = FakeRepo(RuntimeEnvironment.getApplication()).apply {
            sources = listOf(
                ItemSource(
                    itemId = "item-1",
                    sourceId = "s1",
                    sourceName = "红果",
                    resolution = "4K",
                    progress = 0.42,
                ),
                ItemSource(itemId = "other", sourceId = "s2", sourceName = "飞牛私有云", resolution = "1080p"),
            )
        }
        var root: android.view.View? = null
        compose.setContent {
            val v = androidx.compose.ui.platform.LocalView.current
            androidx.compose.runtime.LaunchedEffect(v) { root = v }
            DvTheme(darkTheme = true) {
                CompositionLocalProvider(LocalRepo provides repo) {
                    DetailScreen(
                        repo = repo,
                        itemId = "item-1",
                        onBack = {},
                        onPlay = { _, _, _, _, _ -> },
                        onOpenDetail = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        awaitSources()
        val view = root ?: error("root view not captured")
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        java.io.File(dir, "phone-source-card.png").outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        // 位图尺寸自检：别落一张空图充证据。
        assertTrue("证据位图不能是空图", image.width > 0 && image.height > 0)
    }
}