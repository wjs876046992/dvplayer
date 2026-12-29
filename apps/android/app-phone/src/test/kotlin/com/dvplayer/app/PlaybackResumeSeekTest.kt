package com.dvplayer.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 续播起播位置前置后的守卫判定单测：内核按 load 的 startPositionMs 从续播点
 * 起播（首帧即在续播点），时长报出时若位置已落位就不必再 seek（重复 seek 会
 * 重建解码链，起播平白多一次缓冲顿挫）。容差与进度层追平窗同值（1500ms）。
 */
class PlaybackResumeSeekTest {

    @Test
    fun `位置已落在续播点附近视为落位`() {
        // 起播位置前置生效：首帧就在续播点，不必再 seek。
        assertTrue(resumeSeekLanded(positionMs = 1_745_000, targetMs = 1_745_000))
        assertTrue(resumeSeekLanded(positionMs = 1_745_200, targetMs = 1_745_000))
        assertTrue(resumeSeekLanded(positionMs = 1_744_000, targetMs = 1_745_000))
        // 容差边界（±1500ms，与进度层追平窗同值）。
        assertTrue(resumeSeekLanded(positionMs = 1_746_500, targetMs = 1_745_000))
        assertTrue(resumeSeekLanded(positionMs = 1_743_500, targetMs = 1_745_000))
    }

    @Test
    fun `位置超出容差不算落位仍要兜底 seek`() {
        // 内核忽略了起播位置（从 0 起播）：必须补 seek。
        assertFalse(resumeSeekLanded(positionMs = 0, targetMs = 1_745_000))
        assertFalse(resumeSeekLanded(positionMs = 1_743_499, targetMs = 1_745_000))
        assertFalse(resumeSeekLanded(positionMs = 1_746_501, targetMs = 1_745_000))
    }

    @Test
    fun `从头播的目标位 0 起播即落位`() {
        // 片尾兜底目标 0：引擎从 0 起播即已落位，不重复 seek。
        assertTrue(resumeSeekLanded(positionMs = 0, targetMs = 0))
        assertTrue(resumeSeekLanded(positionMs = 300, targetMs = 0))
        assertFalse(resumeSeekLanded(positionMs = 2_000, targetMs = 0))
    }
}