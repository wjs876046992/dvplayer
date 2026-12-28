package com.dvplayer.data

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 卡片左上角的源色团取图标主色，不能出现「蓝图标压在青卡上」。
 *
 * WebDAV 图标换成项目历史标志（蓝云 + web DAV 字样）后，卡片主色
 * 钉到 logo 的品牌蓝 #3681F7；别名写法也走同一档。
 */
class SourceBrandColorTest {

    @Test
    fun `webdav card color matches historical logo blue`() {
        val fallback = Color(0xFF000000)
        assertEquals(Color(0xFF3681F7), sourceBrandColor("webdav", fallback))
        assertEquals(Color(0xFF3681F7), sourceBrandColor("WEBDAV", fallback))
    }
}