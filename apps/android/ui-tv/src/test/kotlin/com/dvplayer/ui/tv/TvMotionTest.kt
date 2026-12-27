package com.dvplayer.ui.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 页面切换动效策略的纯逻辑单测：档位解析、掉帧追踪、口径常量。
 *
 * Choreographer 探针与 Settings 读取依赖平台，不在本机单测覆盖；
 * 档位解析与帧间隔追踪是全部决策逻辑，这里钉住。
 */
class TvMotionTest {

    // ------------------------------------------------------------ 档位解析

    @Test
    fun `减少动态效果开启时直接切换`() {
        assertEquals(TvMotionLevel.INSTANT, TvMotion.level(reduceMotion = true, jankDowngraded = false))
        // 减少动态效果优先级最高：即使已掉帧降档，也是直接切换。
        assertEquals(TvMotionLevel.INSTANT, TvMotion.level(reduceMotion = true, jankDowngraded = true))
    }

    @Test
    fun `掉帧降档后只留淡入`() {
        assertEquals(TvMotionLevel.FADE, TvMotion.level(reduceMotion = false, jankDowngraded = true))
    }

    @Test
    fun `正常档位是淡入加轻微位移`() {
        assertEquals(TvMotionLevel.SHIFT, TvMotion.level(reduceMotion = false, jankDowngraded = false))
    }

    // ------------------------------------------------------------ 口径常量

    @Test
    fun `纯进度控制条按 BACK 退场保持底部控制条形态不回退历史面板`() {
        // lastVisible 在可见期同步的是实时 sheetKind：纯进度条可见时它已被同步为 NONE。
        // 因此 BACK 隐藏后（current 已清 NONE、chromeVisible=false）应取到 lastVisible=NONE，
        // 保持底部控制条淡出（popupMode=false），不会像旧 shownSheet（只记非 NONE 的 PANEL）那样误切弹出形态。
        assertEquals(
            TvSheetKind.NONE,
            resolvePlaybackSheet(
                chromeVisible = false,
                current = TvSheetKind.NONE,
                lastVisible = TvSheetKind.NONE,
            ),
        )
        // 可见期 lastVisible 同步 None 的分支也直接覆盖：chromeVisible=true 时结果与 lastVisible 无关。
        assertEquals(
            TvSheetKind.NONE,
            resolvePlaybackSheet(
                chromeVisible = true,
                current = TvSheetKind.NONE,
                lastVisible = TvSheetKind.PANEL,
            ),
        )
    }

    @Test
    fun `菜单展开时 BACK 退场保持最后展开的面板内容`() {
        for (kind in listOf(TvSheetKind.PANEL, TvSheetKind.EPISODES, TvSheetKind.INFO)) {
            assertEquals(
                kind,
                resolvePlaybackSheet(chromeVisible = false, current = TvSheetKind.NONE, lastVisible = kind),
            )
        }
    }

    @Test
    fun `控制层可见时一律取实时形态不拿历史面板`() {
        assertEquals(
            TvSheetKind.NONE,
            resolvePlaybackSheet(chromeVisible = true, current = TvSheetKind.NONE, lastVisible = TvSheetKind.PANEL),
        )
        assertEquals(
            TvSheetKind.PANEL,
            resolvePlaybackSheet(chromeVisible = true, current = TvSheetKind.PANEL, lastVisible = TvSheetKind.NONE),
        )
    }

    @Test
    fun `换页时长落在 150-250 毫秒口径内`() {
        assertTrue(
            "换页时长 ${TvMotion.PAGE_DURATION_MS}ms 应在 150-250ms 内",
            TvMotion.PAGE_DURATION_MS in 150..250,
        )
    }

    @Test
    fun `换页位移落在 10-20dp 口径内`() {
        assertTrue(
            "换页位移 ${TvMotion.PAGE_SHIFT_DP}dp 应在 10-20dp 内",
            TvMotion.PAGE_SHIFT_DP in 10..20,
        )
    }

    // ------------------------------------------------------------ 掉帧追踪

    @Test
    fun `正常帧间隔不触发降档`() {
        val tracker = JankTracker()
        // 60Hz 与 30Hz 显示的正常帧间隔都远低于慢帧阈值。
        repeat(30) { assertFalse(tracker.feed(16L)) }
        repeat(10) { assertFalse(tracker.feed(33L)) }
        assertFalse(tracker.isTriggered)
    }

    @Test
    fun `连续两个慢帧触发降档`() {
        val tracker = JankTracker()
        assertFalse(tracker.feed(60L))
        assertTrue(tracker.feed(60L))
        assertTrue(tracker.isTriggered)
    }

    @Test
    fun `慢帧被正常帧打断后重新计数`() {
        val tracker = JankTracker()
        assertFalse(tracker.feed(60L))
        assertFalse(tracker.feed(16L))
        assertFalse(tracker.feed(60L))
        assertFalse("一个慢帧加一个正常帧不应触发", tracker.isTriggered)
        assertTrue(tracker.feed(60L))
        assertTrue(tracker.isTriggered)
    }

    @Test
    fun `恰好等于阈值不算慢帧`() {
        val tracker = JankTracker()
        // 阈值是「超过」才算慢帧：等于阈值属于正常范围（30Hz 设备余量）。
        assertFalse(tracker.feed(JankTracker.SLOW_FRAME_MS))
        assertFalse(tracker.feed(JankTracker.SLOW_FRAME_MS))
        assertFalse(tracker.isTriggered)
    }

    @Test
    fun `降档触发后粘滞不再回落`() {
        val tracker = JankTracker()
        tracker.feed(60L)
        tracker.feed(60L)
        assertTrue(tracker.isTriggered)
        // 触发后喂正常帧：仍返回已触发（标记粘滞，供后续切换读取）。
        assertTrue(tracker.feed(16L))
        assertTrue(tracker.isTriggered)
    }
}