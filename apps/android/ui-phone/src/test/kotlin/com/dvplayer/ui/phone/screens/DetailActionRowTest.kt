package com.dvplayer.ui.phone.screens

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 操作行等宽列口径：收藏 / 从头播放 / 标记已看 / Trakt（仅登录时入列）/
 * 轨道钮全列等宽 [ActionColumnWidth] = 56dp，轨道钮标签写死「音轨」/「字幕」。
 *
 * 断言覆盖：各钮态总宽与 360dp 小屏可用宽（320dp）的关系——未登录态最多
 * 五钮（312dp）不超小屏可用宽、不换行不滚动；登录 + 双轨道钮的六钮态
 * （376dp）超出时走横向滚动兜底；最长标签「从头播放 / 标记已看」（四字
 * @ Micro ≈ 46dp）在 56dp 列里完整放下；等宽列不窄于圆钮直径 44dp（圆钮不被裁）。
 */
class DetailActionRowTest {

    @Test
    fun `四钮态总宽不超360dp小屏可用宽`() {
        // 4×56 + 3×8 = 248dp；360dp 屏扣左右 20dp 边距 = 320dp 可用。
        assertEquals(248.dp, actionRowWidth(columnCount = 4))
        assertTrue(actionRowWidth(4) <= 320.dp)
    }

    @Test
    fun `五钮态总宽不超360dp小屏可用宽`() {
        // 5×56 + 4×8 = 312dp；360dp 屏扣左右 20dp 边距 = 320dp 可用。
        // 未登录态的上限钮态（三基础钮 + Trakt 隐藏 + 双轨道钮）。
        assertEquals(312.dp, actionRowWidth(columnCount = 5))
        assertTrue(actionRowWidth(5) <= 320.dp)
    }

    @Test
    fun `六钮态在360dp小屏超出可用宽，走横向滚动兜底`() {
        // 6×56 + 5×8 = 376dp > 320dp：登录 + 双轨道钮的六钮态，窄屏
        // （360dp）放不下六列，BoxWithConstraints 量出总宽超出可用宽时
        // 退横向滚动；416dp 以上（测试机 443dp 这类）仍放得下、保持居中。
        assertEquals(376.dp, actionRowWidth(columnCount = 6))
        assertTrue(actionRowWidth(6) > 320.dp)
        assertTrue(actionRowWidth(6) <= 443.dp - 40.dp)
    }

    @Test
    fun `三钮态总宽184dp`() {
        // 3×56 + 2×8 = 184dp。
        assertEquals(184.dp, actionRowWidth(columnCount = 3))
    }

    @Test
    fun `未登录时Trakt钮不入列`() {
        // 账号没连接时动作行不出 Trakt 钮：三基础钮恒在，Trakt 不计列；
        // 双轨道钮齐全也只有五列（312dp），360dp 小屏不必横向滚动。
        assertEquals(3, actionColumnCount(traktLoggedIn = false, showAudio = false, showSubtitle = false))
        assertEquals(5, actionColumnCount(traktLoggedIn = false, showAudio = true, showSubtitle = true))
        assertTrue(actionRowWidth(actionColumnCount(false, true, true)) <= 320.dp)
    }

    @Test
    fun `登录时Trakt钮入列`() {
        // 登录后 Trakt 入列：三基础钮 + Trakt = 四列；双轨道钮齐全六列。
        assertEquals(4, actionColumnCount(traktLoggedIn = true, showAudio = false, showSubtitle = false))
        assertEquals(6, actionColumnCount(traktLoggedIn = true, showAudio = true, showSubtitle = true))
    }

    @Test
    fun `下载钮只在可直连源入列`() {
        // 下载钮入列：基础三钮 + 下载 = 四列；登录 + 双轨道 + 下载七列
        // （440dp，360dp 小屏走横向滚动兜底）。不传入参（默认不显示）
        // 时列数与合并前口径一致。
        assertEquals(
            4,
            actionColumnCount(traktLoggedIn = false, showAudio = false, showSubtitle = false, showDownload = true),
        )
        assertEquals(
            7,
            actionColumnCount(traktLoggedIn = true, showAudio = true, showSubtitle = true, showDownload = true),
        )
        assertEquals(
            actionColumnCount(traktLoggedIn = false, showAudio = true, showSubtitle = true),
            actionColumnCount(traktLoggedIn = false, showAudio = true, showSubtitle = true, showDownload = false),
        )
    }

    @Test
    fun `等宽列不窄于圆钮直径`() {
        // 列宽窄于圆钮 44dp 时圆钮本身会被裁。
        assertTrue(ActionColumnWidth >= 44.dp)
    }

    @Test
    fun `最长固定标签在等宽列里完整放下`() {
        // 「从头播放 / 标记已看」四字 CJK @ Micro（11.5sp）行宽 ≈ 46dp，
        // 56dp 等宽列留 ~10dp 余量，完整不截断。
        assertTrue(ActionColumnWidth >= 46.dp)
    }

    @Test
    fun `零钮返回零宽`() {
        assertEquals(0.dp, actionRowWidth(columnCount = 0))
    }
}