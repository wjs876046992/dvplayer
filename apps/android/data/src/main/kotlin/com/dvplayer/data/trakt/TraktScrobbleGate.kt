package com.dvplayer.data.trakt

/**
 * 播放中 scrobble 的状态机裁决（纯函数，不碰网络与 Android，可单测）。
 *
 * 与 macOS `PlayerSession` 的 traktStartIfNeeded / traktPause / traktResume /
 * traktStop、Windows `PlayWindow` 的 TraktStartIfNeeded / TraktPauseOrResume /
 * TraktStop 同一份口径：
 *
 * - 真正出画 5 秒后才算开始看：加载慢、拖进度都不该报 start
 *   （位置 > 5s、时长 > 1s、没暂停、没播完）；
 * - 暂停报 pause、恢复报 start，只在对应状态里报（幂等，状态事件重复驱动安全）；
 * - 停止（退出播放 / 切集）报 stop，只在 playing / paused 里报；
 * - 进度 = 位置 / 时长 × 100，夹到 0.1–100（0 会被 Trakt 当无效值）。
 */
object TraktScrobbleGate {

    /** 会话内的上报状态；每次状态事件后按裁决迁移。 */
    enum class State {
        /** 还没开始看（起播 / 切集后的初始态）。 */
        IDLE,

        /** 已报过 start，正在看。 */
        PLAYING,

        /** 已报过 pause，停在暂停。 */
        PAUSED,

        /** 已报过 stop（本集收尾完毕；切集 / 退出后不再报）。 */
        STOPPED,
    }

    /** 一帧播放状态（取自内核状态事件）。 */
    data class Frame(
        val positionMs: Long,
        val durationMs: Long,
        val paused: Boolean,
        val ended: Boolean,
    )

    /** 裁决结果：要报的动作（null = 不报）与迁移后的状态。 */
    data class Decision(val action: String?, val next: State)

    /** 起播门槛：位置超过这个秒数才算「真的在看」（桌面端 position > 5）。 */
    const val START_POSITION_MS = 5_000L

    /** 时长门槛：时长不超过这个毫秒数视为未知 / 无效，不报（桌面端 duration > 1s）。 */
    const val MIN_DURATION_MS = 1_000L

    /**
     * 按当前状态与这一帧裁决动作。规则（与桌面一致）：
     * - IDLE：没暂停、没播完、位置 > 5s、时长 > 1s → 报 start，进 PLAYING；
     * - PLAYING：暂停了 → 报 pause，进 PAUSED；
     * - PAUSED：恢复了 → 报 start，回 PLAYING；
     * - 其余不报、状态不动。
     */
    fun decide(state: State, frame: Frame): Decision = when (state) {
        State.IDLE ->
            if (!frame.paused && !frame.ended &&
                frame.positionMs > START_POSITION_MS &&
                frame.durationMs > MIN_DURATION_MS
            ) {
                Decision("start", State.PLAYING)
            } else {
                Decision(null, state)
            }

        State.PLAYING ->
            if (frame.paused) Decision("pause", State.PAUSED) else Decision(null, state)

        State.PAUSED ->
            if (!frame.paused && !frame.ended) Decision("start", State.PLAYING)
            else Decision(null, state)

        State.STOPPED -> Decision(null, state)
    }

    /**
     * 收尾动作（退出播放 / 切集前）：playing / paused 才报 stop，
     * 报完进 STOPPED；idle / 已停过不报。
     */
    fun stopDecision(state: State): Decision =
        if (state == State.PLAYING || state == State.PAUSED) {
            Decision("stop", State.STOPPED)
        } else {
            Decision(null, state)
        }

    /**
     * 上报用的进度百分比：位置 / 时长 × 100，夹到 0.1–100
     * （与桌面 `max(0.1, min(100, ratio))` 同口径；Trakt 把 0 当无效值）。
     * 时长未知时给 0.1（最低有效值）。
     */
    fun progressPercent(positionMs: Long, durationMs: Long): Double {
        if (durationMs <= MIN_DURATION_MS) return 0.1
        val ratio = positionMs.toDouble() / durationMs * 100.0
        return ratio.coerceIn(0.1, 100.0)
    }
}