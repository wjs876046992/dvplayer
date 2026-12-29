package com.dvplayer.data.trakt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [TraktMatchRules.decide]：搜索结果 → 条目的裁决，与 macOS
 * `TraktClient.match` / Windows `MatchAsync` 同语义。
 *
 * 核心原则「宁可没有也不挂错」：重拍版 / 同名不同片不能挂错，
 * 挂错的代价（续播点、评分记到别的片子上）比不挂大得多。
 */
class TraktMatchRulesTest {

    private fun item(id: Int, title: String, year: Int?) =
        TraktSearchItem(traktId = id, slug = null, title = title, year = year)

    @Test
    fun `normalized strips whitespace punctuation and case`() {
        assertEquals("spiritedaway", TraktMatchRules.normalized("Spirited Away"))
        assertEquals("进击的巨人", TraktMatchRules.normalized("进击的巨人"))
        assertEquals("abc123", TraktMatchRules.normalized("a-b c! 123"))
        assertEquals("", TraktMatchRules.normalized("（） "))
    }

    @Test
    fun `exact title with close year is accepted`() {
        val items = listOf(item(1, "Dune", 2021), item(2, "Dune", 1984))
        // 本地 2021：第一条同名同年，直接认。
        assertEquals(1, TraktMatchRules.decide(items, 2021, "dune")?.traktId)
        // 首映年 vs 文件年份差 1 年内也认。
        assertEquals(2, TraktMatchRules.decide(listOf(item(2, "Dune", 1984)), 1985, "dune")?.traktId)
    }

    @Test
    fun `exact title with far year is rejected`() {
        // 重拍版：同名但年份差太远，不认（宁可不挂）。
        val items = listOf(item(1, "Dune", 1984))
        assertNull(TraktMatchRules.decide(items, 2021, "dune"))
    }

    @Test
    fun `exact title without local year is accepted`() {
        val items = listOf(item(7, "Some Movie", 1999))
        assertEquals(7, TraktMatchRules.decide(items, null, "somemovie")?.traktId)
    }

    @Test
    fun `different title falls back to year only when both years exist`() {
        // 中文片名在 Trakt 上显示成原名：标题对不上，只按年份认第一条。
        val items = listOf(
            item(1, "Attack on Titan", 2013),
            item(2, "Something Else", 2020),
        )
        assertEquals(1, TraktMatchRules.decide(items, 2013, "进击的巨人")?.traktId)
        // 本地没年份：年份兜底不生效（多结果无从判断）。
        assertNull(TraktMatchRules.decide(items, null, "进击的巨人"))
    }

    @Test
    fun `year fallback needs both years`() {
        // 结果没年份、本地有：不挂。
        val items = listOf(item(1, "Unknown Year Movie", null))
        assertNull(TraktMatchRules.decide(items, 2020, "whatever"))
        // 结果有年份、本地没有、多于一条：不挂。
        val multi = listOf(item(1, "A", 2020), item(2, "B", 2021))
        assertNull(TraktMatchRules.decide(multi, null, "zzz"))
    }

    @Test
    fun `single result without local year is adopted`() {
        // 常见于刚上映的片子：本地没年份、结果只有一条，采用它。
        val items = listOf(item(42, "Brand New Movie", 2026))
        assertEquals(42, TraktMatchRules.decide(items, null, "随便什么标题")?.traktId)
    }

    @Test
    fun `empty results decide nothing`() {
        assertNull(TraktMatchRules.decide(emptyList(), 2020, "dune"))
        assertNull(TraktMatchRules.decide(emptyList(), null, "dune"))
    }

    @Test
    fun `normalized title match ignores punctuation in local title too`() {
        // 本地「沙丘：第二部分」Trakt「Dune: Part Two」对不上名字，
        // 但本地「沙丘（第二部分）」归一化后与「沙丘第二部分」一致。
        val items = listOf(item(9, "沙丘第二部分", 2024))
        assertEquals(9, TraktMatchRules.decide(items, 2024, TraktMatchRules.normalized("沙丘（第二部分）"))?.traktId)
    }
}
