package com.dvplayer.data.trakt

import com.dvplayer.data.DvRepository
import com.dvplayer.data.childrenAll
import com.dvplayer.data.runCatchingNoCancellation

/**
 * 跨源同集进度探测（剧集专用；macOS `loadCrossSourceEpisodeProgress` /
 * Windows `EpisodeProgressAsync` 同语义）：在另一个源的同一部剧里找同季
 * 同集号的那一集，返回它的播放进度（0–1）；没找到、不在有效区间
 * （1%–99.5%，见 [ResumeMerge.validCrossEpisodeProgress]）或出错返回 null。
 *
 * 取数路径与桌面端一致：
 * - 源根下有季容器 → 按季号定位季，再进季里找集；否则直接当单季源找；
 * - 集号优先、按序兜底（[ResumeMerge.pickSameEpisode]）；
 * - 网盘源（p115 / quark）用索引里的 progress（直链只在明确点播放时解析）；
 *   其余源走 playSource 的 position / duration（飞牛等不给 duration 时
 *   退到条目的片长）。
 *
 * 多源取最大值的裁决在调用方（详情页 / TV 详情页各扫一遍资源行）。
 */
suspend fun crossEpisodeProgress(
    repo: DvRepository,
    sourceItemId: String,
    season: Int?,
    number: Int,
): Double? {
    val kids = runCatchingNoCancellation { repo.childrenAll(sourceItemId) }.getOrNull()
        ?: return null

    val episode = if (kids.any { ResumeMerge.isSeasonItem(it) }) {
        val seasonItem = ResumeMerge.pickSeasonItem(kids, season) ?: return null
        val items = runCatchingNoCancellation { repo.childrenAll(seasonItem.id) }.getOrNull()
            ?: return null
        ResumeMerge.pickSameEpisode(items, number)
    } else {
        ResumeMerge.pickSameEpisode(kids, number)
    } ?: return null

    // 网盘条目用索引进度（不解析直链）；其余源解析播放源取位置 / 片长。
    val ownerKind = repo.configs
        .firstOrNull { it.id == sourceItemId.substringBefore(':', "") }
        ?.kind
    if (ResumeMerge.isCloudSourceKind(ownerKind)) {
        return ResumeMerge.validCrossEpisodeProgress(episode.progress)
    }

    val play = runCatchingNoCancellation { repo.playSource(episode.id) }.getOrNull()
        ?: return null
    val duration = if (play.durationSeconds > 0) {
        play.durationSeconds
    } else {
        episode.runtimeSeconds ?: 0
    }
    if (duration <= 0) return null
    return ResumeMerge.validCrossEpisodeProgress(
        play.positionSeconds.toDouble() / duration,
    )
}