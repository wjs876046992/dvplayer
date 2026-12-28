package com.dvplayer.data.trakt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [isTraktSeriesKind]：详情页 kind 是否剧集类——与 macOS `detailIsSeries`
 * 同口径（series / tv / season / episode 四类都算剧集）。
 */
class TraktItemActionsTest {

    @Test
    fun `series-like kinds are series`() {
        assertTrue(isTraktSeriesKind("series"))
        assertTrue(isTraktSeriesKind("tv"))
        assertTrue(isTraktSeriesKind("season"))
        assertTrue(isTraktSeriesKind("episode"))
    }

    @Test
    fun `case does not matter`() {
        assertTrue(isTraktSeriesKind("Series"))
        assertTrue(isTraktSeriesKind("EPISODE"))
    }

    @Test
    fun `movie-like kinds are not series`() {
        assertFalse(isTraktSeriesKind("movie"))
        assertFalse(isTraktSeriesKind("video"))
        assertFalse(isTraktSeriesKind("folder"))
        assertFalse(isTraktSeriesKind("channel"))
    }

    @Test
    fun `null and unknown kinds are not series`() {
        // 没详情 / 没 kind：宁当电影也不按剧集匹配（匹配错了更糟）。
        assertFalse(isTraktSeriesKind(null))
        assertFalse(isTraktSeriesKind(""))
        assertFalse(isTraktSeriesKind("whatever"))
    }
}