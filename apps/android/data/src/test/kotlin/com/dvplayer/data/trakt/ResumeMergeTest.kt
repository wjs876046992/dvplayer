package com.dvplayer.data.trakt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [ResumeMerge.resolve]：跨源 / Trakt 续播合并裁决。
 *
 * 与 Windows `ResumeMergeTests` / macOS `applyMergedResume` 同语义：
 * 另一条明显更大（>1%）才覆盖；≥99.5% 视为看完、从头播；片长未知不合并。
 */
class ResumeMergeTest {

    @Test
    fun `unknown duration keeps the own resume point`() {
        // 片长没解析出来：换算不了进度，直接用本源续播点。
        val d = ResumeMerge.resolve(ownSeconds = 600, durationSeconds = 0, best = 0.9)
        assertNull(d.mergedStartSeconds)
        assertEquals(600L, d.resumeSeconds)

        val neg = ResumeMerge.resolve(ownSeconds = 600, durationSeconds = -1, best = 0.5)
        assertNull(neg.mergedStartSeconds)
        assertEquals(600L, neg.resumeSeconds)
    }

    @Test
    fun `finished progress restarts from zero`() {
        // 别的设备 / 源看到 ≥99.5%：视为看完，从头播（别让内核一加载就 EOF）。
        val d = ResumeMerge.resolve(ownSeconds = 300, durationSeconds = 1200, best = 0.995)
        assertEquals(0L, d.mergedStartSeconds)
        assertEquals(0L, d.resumeSeconds)

        val full = ResumeMerge.resolve(ownSeconds = 0, durationSeconds = 1200, best = 1.0)
        assertEquals(0L, full.mergedStartSeconds)
        assertEquals(0L, full.resumeSeconds)
    }

    @Test
    fun `much larger progress elsewhere overrides the resume point`() {
        // 本源 25%（300s / 1200s），Trakt 上 70%：覆盖到 840s。
        val d = ResumeMerge.resolve(ownSeconds = 300, durationSeconds = 1200, best = 0.7)
        assertEquals(840L, d.mergedStartSeconds)
        assertEquals(840L, d.resumeSeconds)
    }

    @Test
    fun `slightly larger progress keeps the own resume point`() {
        // 差不足 1% 当作同一位置：本源 50%（600s），另一条 50.5% 不覆盖。
        val d = ResumeMerge.resolve(ownSeconds = 600, durationSeconds = 1200, best = 0.505)
        assertNull(d.mergedStartSeconds)
        assertEquals(600L, d.resumeSeconds)

        // 另一条更小也不回退。
        val less = ResumeMerge.resolve(ownSeconds = 600, durationSeconds = 1200, best = 0.3)
        assertNull(less.mergedStartSeconds)
        assertEquals(600L, less.resumeSeconds)
    }

    @Test
    fun `override is clamped to the duration`() {
        // best 略超 1（服务端进度异常）：秒数夹到片长，不越界。
        val d = ResumeMerge.resolve(ownSeconds = 0, durationSeconds = 1200, best = 1.2)
        // 1.2 ≥ 0.995 走「看完」分支；用 0.99 验证夹取路径。
        assertEquals(0L, d.mergedStartSeconds)

        val near = ResumeMerge.resolve(ownSeconds = 0, durationSeconds = 1200, best = 0.99)
        assertEquals(1188L, near.mergedStartSeconds)
    }

    @Test
    fun `half-up rounding matches the desktop`() {
        // Windows 用 MidpointRounding.AwayFromZero：1201 × 0.5 = 600.5 → 601。
        val d = ResumeMerge.resolve(ownSeconds = 0, durationSeconds = 1201, best = 0.5)
        assertEquals(601L, d.mergedStartSeconds)
    }

    @Test
    fun `best progress takes the max of sources and trakt`() {
        assertEquals(0.8, ResumeMerge.bestProgress(listOf(0.3, 0.8, 0.5), null), 1e-9)
        assertEquals(0.9, ResumeMerge.bestProgress(listOf(0.3), 0.9), 1e-9)
        assertEquals(0.4, ResumeMerge.bestProgress(emptyList(), 0.4), 1e-9)
        assertEquals(0.0, ResumeMerge.bestProgress(emptyList(), null), 1e-9)
        // 异常值（NaN / 负数）不进裁决。
        assertEquals(0.0, ResumeMerge.bestProgress(listOf(Double.NaN, -0.5), null), 1e-9)
    }
}