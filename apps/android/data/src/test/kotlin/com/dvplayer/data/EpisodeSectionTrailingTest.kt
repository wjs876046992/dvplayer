package com.dvplayer.data

import com.dvplayer.core.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「选集」区标题尾标的口径：季号 = 选中季的服务器 seasonNumber（与播放
 * 胶囊「播放 S6 E1」的 S 同源），不再用季容器数；seasonNumber 缺失回退
 * 容器数（旧口径），没选季只显示集数。
 */
class EpisodeSectionTrailingTest {

    private fun season(id: String, seasonNumber: Int?) = MediaItem(
        id = id,
        title = "",
        kind = "season",
        sourceId = "s",
        seasonNumber = seasonNumber,
    )

    @Test
    fun `单容器多季号取服务器季号`() {
        // 综艺系列级编号：只有一个季容器，但服务器季号是 6——
        // 旧口径报「1 季 · 7 集」，与胶囊「播放 S6 E1」对不上。
        val seasons = listOf(season("s1", seasonNumber = 6))
        assertEquals("S6 · 7 集", episodeSectionTrailing(seasons, "s1", episodeCount = 7))
    }

    @Test
    fun `多容器剧取选中季的季号不报容器数`() {
        // 6 个季容器、选中第 1 季 26 集：旧口径报「6 季 · 26 集」，
        // 与胶囊「播放 S1 E1」对不上。
        val seasons = (1..6).map { season("s$it", seasonNumber = it) }
        assertEquals("S1 · 26 集", episodeSectionTrailing(seasons, "s1", episodeCount = 26))
    }

    @Test
    fun `季号跟着选中季走`() {
        val seasons = (1..6).map { season("s$it", seasonNumber = it) }
        assertEquals("S3 · 12 集", episodeSectionTrailing(seasons, "s3", episodeCount = 12))
    }

    @Test
    fun `seasonNumber 缺失回退容器数`() {
        // 未刮削目录没有季号：维持旧口径报季容器数。
        val seasons = (1..6).map { season("s$it", seasonNumber = null) }
        assertEquals("6 季 · 26 集", episodeSectionTrailing(seasons, "s4", episodeCount = 26))
    }

    @Test
    fun `选中季 id 过期不在列表里也回退容器数`() {
        val seasons = listOf(season("s1", seasonNumber = 2), season("s2", seasonNumber = 3))
        assertEquals("2 季 · 5 集", episodeSectionTrailing(seasons, "gone", episodeCount = 5))
    }

    @Test
    fun `没选季只显示集数`() {
        // 单季直接铺集 / 季列表未到位：没有季号可报。
        val seasons = listOf(season("s1", seasonNumber = 1))
        assertEquals("7 集", episodeSectionTrailing(seasons, selectedSeasonId = null, episodeCount = 7))
    }

    @Test
    fun `季号 0 与胶囊同源照服务器口径显示`() {
        // 胶囊对 seasonNumber 只判非 null（特辑季号 0 也显示 S0），尾标同口径。
        val seasons = listOf(season("sp", seasonNumber = 0))
        assertEquals("S0 · 3 集", episodeSectionTrailing(seasons, "sp", episodeCount = 3))
    }
}
