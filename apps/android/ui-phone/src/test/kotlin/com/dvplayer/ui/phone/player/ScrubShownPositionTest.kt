package com.dvplayer.ui.phone.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 进度条圆点应显示的位置（item 837）。
 *
 * 预期交互：视频区左右横滑时圆点停在当前播放位置不动（seek 目标只通过气泡
 * 提示），拖动进度条本身时圆点跟手。老实现两种拖拽都把圆点切到拖拽预览值，且
 * [ScrubSource] 对应的 seekPreviewMs 曾用 `remember(model)`——播放期间 model 因
 * reportedAspect / 选集记录到达而重键时会生成新 State（初值 = 续播点），圆点便
 * 「闪回」续播点、松手又跳回。现在来源用 [ScrubSource] 区分、状态改稳定 remember。
 */
class ScrubShownPositionTest {

    @Test
    fun `未拖拽时显示引擎位置`() {
        assertEquals(
            90_000L,
            scrubShownPositionMs(
                scrubSource = null,
                seekPreviewMs = 10_000,
                pendingSeekMs = null,
                enginePositionMs = 90_000,
                demoPositionMs = 0,
            ),
        )
    }

    @Test
    fun `未拖拽时 seek 乐观值优先于引擎位置`() {
        assertEquals(
            120_000L,
            scrubShownPositionMs(
                scrubSource = null,
                seekPreviewMs = 0,
                pendingSeekMs = 120_000,
                enginePositionMs = 90_000,
                demoPositionMs = 0,
            ),
        )
    }

    @Test
    fun `未拖拽且无引擎位置时退回 demo 位置`() {
        assertEquals(
            5_000L,
            scrubShownPositionMs(
                scrubSource = null,
                seekPreviewMs = 0,
                pendingSeekMs = null,
                enginePositionMs = null,
                demoPositionMs = 5_000,
            ),
        )
    }

    @Test
    fun `拖进度条时圆点跟手`() {
        // BAR：圆点切到拖拽预览（即使有乐观值 / 引擎位置也不管）。
        assertEquals(
            42_000L,
            scrubShownPositionMs(
                scrubSource = ScrubSource.BAR,
                seekPreviewMs = 42_000,
                pendingSeekMs = 120_000,
                enginePositionMs = 90_000,
                demoPositionMs = 0,
            ),
        )
    }

    @Test
    fun `视频区横滑时圆点停当前位置不切到手势目标`() {
        // item 837 核心：GESTURE 横滑时 seekPreviewMs 已被写入手势目标（150s），
        // 但圆点必须仍显示引擎位置（90s），既不跟目标也不「闪回」续播点。
        assertEquals(
            90_000L,
            scrubShownPositionMs(
                scrubSource = ScrubSource.GESTURE,
                seekPreviewMs = 150_000,
                pendingSeekMs = null,
                enginePositionMs = 90_000,
                demoPositionMs = 0,
            ),
        )
    }

    @Test
    fun `视频区横滑且无引擎位置时退回 demo 位置`() {
        assertEquals(
            7_000L,
            scrubShownPositionMs(
                scrubSource = ScrubSource.GESTURE,
                seekPreviewMs = 150_000,
                pendingSeekMs = null,
                enginePositionMs = null,
                demoPositionMs = 7_000,
            ),
        )
    }
}