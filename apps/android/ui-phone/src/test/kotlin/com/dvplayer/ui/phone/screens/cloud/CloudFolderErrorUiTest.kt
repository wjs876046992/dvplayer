package com.dvplayer.ui.phone.screens.cloud

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.dvplayer.core.CatalogNode
import com.dvplayer.data.DvRepository
import com.dvplayer.design.DvTheme
import com.dvplayer.ui.phone.screens.awaitText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 网盘目录页的读取失败错误态：整页拉取失败、无内容可浏览时，对空内容起
 * 作用的控件（筛选框 / 排序 / 类型筛选 / 选择 / 列表切换 / 操作）不显示，
 * 页面以错误文案 + 重试为主体；重试与「刷新」同一入口，重拉目录。
 *
 * 失败原因用「原网盘账号不可用」——核心在源配置缺失 / 被改时 page 操作的
 * 真实报错（catalog 源解析），gateway 假核心按同格式返回失败 envelope。
 * 每个用例独立 sourceId：状态缓存按（源, 入口目录）寄存，避免串状态。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CloudFolderErrorUiTest {

    @get:Rule
    val compose = createComposeRule()

    private fun pageJson(sourceId: String) =
        """{"ok":true,"data":{"nodes":[""" +
            """{"source":"$sourceId","raw":"f1","name":"文件1","kind":"video",""" +
                """"itemId":"$sourceId:f1"}""" +
            """],"next":null}}"""

    private fun homeJson() = """{"ok":true,"data":{"shortcuts":[],"libraries":[]}}"""

    private fun render(repo: DvRepository, sourceId: String) {
        compose.setContent {
            DvTheme(darkTheme = true) {
                CloudFolderScreen(
                    repo = repo,
                    parentId = "$sourceId:root",
                    title = "测试目录",
                    onBack = {},
                    onOpenDetail = {},
                    startNode = CatalogNode.root(sourceId, "根目录"),
                )
            }
        }
    }

    @Test
    fun `page failure hides content controls and shows retry`() {
        val repo = DvRepository(RuntimeEnvironment.getApplication())
        val failing = AtomicBoolean(true)
        repo.catalog.gateway = { payload ->
            when {
                payload.contains("\"op\":\"page\"") ->
                    if (failing.get()) """{"ok":false,"error":"原网盘账号不可用，请重新连接"}"""
                    else pageJson("src-err-cf-1")
                else -> homeJson()
            }
        }
        render(repo, "src-err-cf-1")

        // 错误态上屏：失败原因 + 重试出口。
        awaitText(compose, "原网盘账号不可用", substring = true)
        compose.onNodeWithText("重试").assertExists()

        // 对空内容起作用的控件不显示：筛选框、排序 / 类型筛选、选择 / 刷新、
        // 列表切换与操作（错误态下它们没有可作用的内容）。
        compose.onNodeWithText("筛选当前文件夹").assertDoesNotExist()
        compose.onNodeWithText("文件夹置顶").assertDoesNotExist()
        compose.onNodeWithText("视频").assertDoesNotExist()
        compose.onNodeWithText("选择").assertDoesNotExist()
        compose.onNodeWithText("刷新").assertDoesNotExist()
        compose.onNodeWithText("操作").assertDoesNotExist()
        compose.onNodeWithText("列表").assertDoesNotExist()
    }

    @Test
    fun `retry refetches directory and restores controls`() {
        val repo = DvRepository(RuntimeEnvironment.getApplication())
        val failing = AtomicBoolean(true)
        repo.catalog.gateway = { payload ->
            when {
                payload.contains("\"op\":\"page\"") ->
                    if (failing.get()) """{"ok":false,"error":"原网盘账号不可用，请重新连接"}"""
                    else pageJson("src-err-cf-2")
                else -> homeJson()
            }
        }
        render(repo, "src-err-cf-2")
        awaitText(compose, "原网盘账号不可用", substring = true)

        // 源恢复：点重试（与「刷新」同一入口）重拉目录。
        failing.set(false)
        compose.onNodeWithText("重试").performClick()

        // 内容上屏、错误退场，控件恢复正常显示。
        awaitText(compose, "文件1")
        awaitText(compose, "按名称升序", substring = true)
        compose.onNodeWithText("原网盘账号不可用", substring = true).assertDoesNotExist()
        compose.onNodeWithText("筛选当前文件夹").assertExists()
        compose.onNodeWithText("刷新").assertExists()
    }
}
