package com.dvplayer.data.trakt

import com.dvplayer.core.MediaItem
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * 跨源 / Trakt 续播合并裁决（纯函数，不碰网络与 Android，可单测；
 * 与 macOS `DetailPage.applyMergedResume`、Windows `ResumeMerge.Resolve`
 * 同语义）：
 *
 * 同一部片在其它源 / Trakt 上看得更多时，取较长的那条续播；只在另一条
 * 明显更大（>1%）时覆盖，≥99.5% 视为看完、从头播。换到别的源播放时片长
 * 可能略有出入，用当前源的时长换算秒数。
 */
object ResumeMerge {

    /** 进度 ≥ 这个值视为已看完：不拿它覆盖续播点，从头播（别让内核一加载就 EOF）。 */
    const val FINISHED_PROGRESS = 0.995

    /** 另一条要比当前源大出这个比例才覆盖：差不足 1% 当作同一位置，用当前源自己的续播点。 */
    const val OVERRIDE_THRESHOLD = 0.01

    /**
     * 裁决结果。
     *
     * @param mergedStartSeconds 起播覆盖秒数；null = 用当前资源自己的续播点，
     *   0 = 从头播（已看完），>0 = 从这一秒起播。
     * @param resumeSeconds 详情页播放按钮上显示的续播秒数（与起播同口径）。
     */
    data class Decision(
        val mergedStartSeconds: Long?,
        val resumeSeconds: Long,
    )

    /**
     * @param ownSeconds 当前资源自己的续播位置（秒）。
     * @param durationSeconds 当前源的片长（秒）；≤0 表示未知，不合并、
     *   直接用当前源自己的续播点。
     * @param best 其它源 / Trakt 上同一部片的最大进度（0–1）；没有就是 0。
     */
    fun resolve(ownSeconds: Long, durationSeconds: Long, best: Double): Decision {
        if (durationSeconds <= 0) {
            return Decision(mergedStartSeconds = null, resumeSeconds = ownSeconds)
        }
        val own = ownSeconds.toDouble() / durationSeconds
        if (best >= FINISHED_PROGRESS) {
            return Decision(mergedStartSeconds = 0L, resumeSeconds = 0L)
        }
        if (best > own + OVERRIDE_THRESHOLD) {
            val seconds = min(
                durationSeconds,
                (durationSeconds.toDouble() * best).roundToLong(),
            )
            return Decision(mergedStartSeconds = seconds, resumeSeconds = seconds)
        }
        return Decision(mergedStartSeconds = null, resumeSeconds = ownSeconds)
    }

    /**
     * 「其它源 / Trakt 的最大进度」：电影取其它资源卡进度与 Trakt 整片进度
     * 的最大值；没有候选就是 0。剧集不走这里（整剧进度是最近一集的比例，
     * 直接比会跳错；桌面端剧集只比跨源同集，Trakt 不参与）。
     */
    fun bestProgress(otherSourceProgress: Iterable<Double>, traktProgress: Double?): Double {
        var best = traktProgress ?: 0.0
        for (p in otherSourceProgress) {
            if (p.isFinite() && p > best) best = p
        }
        return best.coerceIn(0.0, 1.0)
    }

    // ------------------------------------------------------------------
    // 剧集跨源同集合并（只比「同一集」：macOS loadCrossSourceEpisodeProgress /
    // Windows EpisodeProgressAsync 同语义。整剧 progress 是最近一集的比例，
    // 直接比会跳错；Trakt 不参与剧集合并）。
    // ------------------------------------------------------------------

    /** 这条是不是季容器（找同集时要不要再下钻一层的判据）。 */
    fun isSeasonItem(item: MediaItem): Boolean = item.kind == "season"

    /**
     * 在源根的子条目里找 [season] 对应的季容器；season 为 null 按第 1 季
     * （与桌面端 `season ?? 1` 同口径）。找不到返回 null。
     */
    fun pickSeasonItem(items: List<MediaItem>, season: Int?): MediaItem? =
        items.firstOrNull { (it.seasonNumber ?: 0) == (season ?: 1) }

    /**
     * 在集列表里找同集号的那一集：集号优先（未刮削条目没集号就跳过）；
     * 未刮削目录里常没有 episodeNumber，按顺序补第 N 集（number 在
     * 1..size 内才按序兜底）。找不到返回 null。
     */
    fun pickSameEpisode(items: List<MediaItem>, number: Int): MediaItem? {
        // 只认真正带该集号的条目：未刮削目录 episodeNumber 为 null，
        // 不能拿 0 兜底冒充集号（number 本身越界时该走下面的按序兜底）。
        val byNumber = items.firstOrNull { it.episodeNumber == number }
        if (byNumber != null) return byNumber
        return if (number >= 1 && number <= items.size) items[number - 1] else null
    }

    /**
     * 跨源进度有效区间过滤：只认 (1%, 99.5%)。
     * - ≤1%：另一源基本没看过，不值得覆盖；
     * - ≥99.5%：另一源已看完——不拿来覆盖，免得把这一集从 0 重播
     *   （与 [FINISHED_PROGRESS] 同一判据，这里直接滤掉而不是交给裁决）。
     * 区间外返回 null。
     */
    fun validCrossEpisodeProgress(progress: Double): Double? =
        if (progress.isFinite() &&
            progress > OVERRIDE_THRESHOLD &&
            progress < FINISHED_PROGRESS
        ) {
            progress
        } else {
            null
        }

    /**
     * 是不是网盘源（p115 / quark，与核心 `SourceStore.isCloud` 同口径，
     * 大小写不敏感）：网盘条目的直链只在用户明确点播放时解析，跨源进度
     * 用索引里的 progress 字段（不走 playSource）。
     */
    fun isCloudSourceKind(kind: String?): Boolean =
        kind.equals("p115", ignoreCase = true) || kind.equals("quark", ignoreCase = true)
}