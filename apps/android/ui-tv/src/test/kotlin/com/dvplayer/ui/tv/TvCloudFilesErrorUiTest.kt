package com.dvplayer.ui.tv

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import com.dvplayer.core.SourceConfig
import com.dvplayer.design.DvTheme
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicBoolean

/**
 * TV 网盘目录浏览（TvCloudHost 的 Files 路由）的读取失败错误态：整页拉取
 * 失败、无内容可浏览时，排序 / 倒序 / 多选 / 建库 / 操作当前目录这些对空
 * 内容起作用的控件不显示，页面以错误文案 + 重试为主体；顶部返回 / 刷新
 * 保留。重试后源恢复，内容控件恢复正常显示。与手机端目录页同一口径。
 *
 * 失败原因用「原网盘账号不可用」——核心在源配置缺失 / 被改时 page 操作
 * 的真实报错，gateway 假核心按同格式返回失败 envelope。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp")
class TvCloudFilesErrorUiTest : TvScreenTestBase() {

    @Before
    fun setUp() {
        clearTvTestState(context)
    }

    /** 触发节点的 OnClick 语义动作：Robolectric 下比注入触摸可靠（TV 测试惯例）。 */
    private fun SemanticsNodeInteraction.clickSemantic() {
        performSemanticsAction(SemanticsActions.OnClick) { it() }
    }

    private fun render(repo: FakeDvRepo, sourceId: String) {
        compose.setContent {
            CompositionLocalProvider(LocalDvRepo provides repo) {
                DvTheme(darkTheme = true) {
                    TvCloudHost(
                        repo = repo,
                        sourceId = sourceId,
                        onClose = {},
                        onOpenDetail = {},
                    )
                }
            }
        }
        settle()
    }

    /** 网盘首页出现后点「浏览网盘文件」进入目录浏览路由。 */
    private fun enterFiles() {
        awaitUi { hasNode("浏览网盘文件") }
        compose.onNodeWithText("浏览网盘文件").clickSemantic()
        settle()
    }

    private fun gatewayFor(failing: AtomicBoolean): (String) -> String = { payload ->
        when {
            payload.contains("\"op\":\"page\"") ->
                if (failing.get()) """{"ok":false,"error":"原网盘账号不可用，请重新连接"}"""
                else """{"ok":true,"data":{"nodes":[],"next":null}}"""
            payload.contains("\"op\":\"profile\"") -> """{"ok":false,"error":"资料暂不可用"}"""
            else -> """{"ok":true,"data":{"shortcuts":[],"libraries":[]}}"""
        }
    }

    @Test
    fun `page failure hides content controls and keeps retry`() {
        val sourceId = "tv-err-cf-1"
        val repo = FakeDvRepo(context).apply { makeReady() }
        repo.addSource(SourceConfig(id = sourceId, name = "115", kind = "p115", base = ""))
        repo.catalog.gateway = gatewayFor(AtomicBoolean(true))
        render(repo, sourceId)
        enterFiles()

        // 错误态上屏：失败原因 + 重试出口。
        awaitUi { hasNode("原网盘账号不可用", substring = true) }
        compose.onNodeWithText("重试").assertExists()

        // 对空内容起作用的控件不显示。
        compose.onNodeWithText("排序：名称").assertDoesNotExist()
        compose.onNodeWithText("多选文件夹").assertDoesNotExist()
        compose.onNodeWithText("用当前目录建库").assertDoesNotExist()
        compose.onNodeWithText("操作当前目录").assertDoesNotExist()

        // 顶部导航保留：返回 / 刷新。
        compose.onNodeWithText("返回").assertExists()
        compose.onNodeWithText("刷新").assertExists()
    }

    @Test
    fun `retry after source recovers restores content controls`() {
        val sourceId = "tv-err-cf-2"
        val repo = FakeDvRepo(context).apply { makeReady() }
        repo.addSource(SourceConfig(id = sourceId, name = "115", kind = "p115", base = ""))
        val failing = AtomicBoolean(true)
        repo.catalog.gateway = gatewayFor(failing)
        render(repo, sourceId)
        enterFiles()
        awaitUi { hasNode("原网盘账号不可用", substring = true) }

        // 源恢复：点重试（refreshTick 同入口）重拉目录。
        failing.set(false)
        compose.onNodeWithText("重试").clickSemantic()

        // 空目录文案上屏、错误退场，内容控件恢复。
        awaitUi { hasNode("此目录下没有文件") }
        compose.onNodeWithText("原网盘账号不可用", substring = true).assertDoesNotExist()
        compose.onNodeWithText("排序：名称").assertExists()
        compose.onNodeWithText("多选文件夹").assertExists()
    }

    /** awaitUi 的轮询条件用：文案节点在屏（组合还在跑时 fetch 可能抛，吞掉）。 */
    private fun hasNode(text: String, substring: Boolean = false): Boolean = runCatching {
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false)
}
