package com.dvplayer.ui.tv

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.dvplayer.design.DvTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 添加源类型弹层在画布上的形态：每一项左侧带源种类图标，末项（自定义源）
 * 完整落在画布内、可直接聚焦。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp")
class TvDialogsLayoutUiTest : TvScreenTestBase() {

    @Test
    fun `source kind picker shows icons and keeps the last option inside the canvas`() {
        val manager = TvSourceManager()
        manager.openAdd()
        compose.setContent {
            CompositionLocalProvider(LocalDvRepo provides FakeDvRepo(context)) {
                DvTheme(darkTheme = true) {
                    val scope = rememberCoroutineScope()
                    TvSourceManagerDialogs(manager, scope)
                }
            }
        }
        settle()
        compose.onNodeWithText("添加源").assertExists()
        // 每个源类型左侧都有一张图标：图标节点的 contentDescription 合进列表项语义。
        val icons = compose.onAllNodes(hasContentDescription("源图标")).fetchSemanticsNodes()
        assertTrue(
            "每个源类型左侧都要有图标：${icons.size} < ${TvSourceKinds.ids.size}",
            icons.size >= TvSourceKinds.ids.size,
        )
        // 末项「自定义源」在画布内完整可见（画布按根节点尺寸合计）。
        val canvas = compose.onRoot().getBoundsInRoot()
        val last = compose.onNodeWithText("自定义源").getBoundsInRoot()
        assertTrue(
            "自定义源应在画布内完整可见：$last vs $canvas",
            last.bottom <= canvas.bottom && last.top >= canvas.top,
        )
    }
}
