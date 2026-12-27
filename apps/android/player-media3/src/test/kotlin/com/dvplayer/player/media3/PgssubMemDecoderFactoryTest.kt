package com.dvplayer.player.media3

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PgssubMemDecoderFactoryTest {

    private val base = 1_000_980_000_000L

    @Test
    fun zeroTimestampGapClearIsSkipped() {
        // 真机样本中假清屏与下一组非空显示集 timeUs 完全相等（dt=0），必须被拦截
        assertTrue(shouldSkipTransientClear(base, base))
    }

    @Test
    fun shortGapClearUpTo320msIsSkipped() {
        assertTrue(shouldSkipTransientClear(base + 20_000L, base))
        assertTrue(shouldSkipTransientClear(base + 320_000L, base))
    }

    @Test
    fun gapOver320msIsKeptAsRealEndingClear() {
        assertFalse(shouldSkipTransientClear(base + 320_001L, base))
        // 真机实测真结束清屏到下一组的间隔均在 1.1s 以上
        assertFalse(shouldSkipTransientClear(base + 1_168_000L, base))
        assertFalse(shouldSkipTransientClear(base + 6_799_000L, base))
    }

    @Test
    fun nullOrOutOfOrderNextTimestampIsKept() {
        assertFalse(shouldSkipTransientClear(null, base))
        assertFalse(shouldSkipTransientClear(base - 1L, base))
    }
}
