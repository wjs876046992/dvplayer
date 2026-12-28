package com.dvplayer.data.trakt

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
}