package com.dvplayer.data

import com.dvplayer.core.MediaItem

/**
 * 详情页「选集」区标题尾标的派生（手机 / TV 同源）：
 * 季号取**选中季**的服务器 `seasonNumber`——与播放胶囊「播放 S6 E1」
 * 的季号 S 同源（胶囊取 `seasons.firstOrNull { it.id == selectedSeasonId }
 * ?.seasonNumber`），不再用季容器数：容器数会把「选择器在看第几季」
 * 错报成「全剧共几季」（单容器多季号的综艺、多容器剧都会对不上胶囊）。
 *
 * 回退：源不提供 seasonNumber（未刮削目录等）时维持旧口径用季容器数；
 * 没选季（单季直接铺集、季列表未到位）只显示集数。
 */
fun episodeSectionTrailing(
    seasons: List<MediaItem>,
    selectedSeasonId: String?,
    episodeCount: Int,
): String {
    if (selectedSeasonId == null) return "$episodeCount 集"
    val seasonNumber = seasons.firstOrNull { it.id == selectedSeasonId }?.seasonNumber
    val seasonPart = seasonNumber?.let { "S$it" } ?: "${seasons.size} 季"
    return "$seasonPart · $episodeCount 集"
}
