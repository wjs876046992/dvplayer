package com.dvplayer.data.trakt

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * 播放会话交给 scrobble 协调器的条目元数据。
 *
 * 字段口径与桌面端播放会话传给 Trakt 的一致：剧 / 片用同一个标题
 * （剧集是剧名，不是单集标题），id 优先 TMDB / IMDb。[enabled] 是
 * 会话创建时读的总开关快照（设置页改动不热切换，同桌面端）。
 */
data class TraktScrobbleInfo(
    /** 匹配用的标题：剧集传剧名，电影传片名（与弹幕匹配同一口径）。 */
    val title: String,
    val year: Int?,
    /** 剧集（show）还是电影（movie）。 */
    val series: Boolean,
    val tmdbId: String?,
    val imdbId: String?,
    /** 季号；电影为 null。 */
    val season: Int?,
    /** 集号；电影为 null。 */
    val episode: Int?,
    /** 总开关（设置页快照）；false 时整个协调器空转。 */
    val enabled: Boolean,
)

/**
 * 播放中的 Trakt scrobble 协调器：状态机驱动 + 串行上报。
 *
 * 与 Windows `PlayWindow` 的 `_traktChain` 同一意图：start / pause / stop
 * 必须按顺序到 Trakt，并发时先发的 stop 可能比 start 先到、进度被后到的
 * start 覆盖——所以上报走单消费者 channel 串行发。
 *
 * 生命周期：播放会话在状态事件里调 [onFrame]，退出 / 切集前调
 * [stop]（报完即关 channel，内部协程消费完队列自然退出，不泄漏）。
 * 未登录 / 开关关着 / 标题为空时静默跳过（与桌面一致，不报错）。
 */
class TraktScrobbler(
    private val client: TraktClient,
    private val info: TraktScrobbleInfo,
) {

    private companion object {
        const val TAG = "DvTrakt"
    }

    /** 待上报队列：动作 + 决策那一刻的进度快照（stop 的位置来自调用方）。 */
    private data class Pending(val action: String, val progress: Double)

    private val channel = Channel<Pending>(Channel.UNLIMITED)
    private var state = TraktScrobbleGate.State.IDLE

    /** 上报协程：自带 scope，不随播放会话的 scope 取消（stop 要发得出去）；
     * [stop] 关 channel 后消费完队列自然退出，不泄漏。 */
    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for (pending in channel) {
                runCatching { send(pending) }
                    .onFailure { Log.w(TAG, "scrobble ${pending.action} 失败：${it.message}") }
            }
        }
    }

    /** 一帧播放状态：按 [TraktScrobbleGate] 裁决，要报就入队。 */
    fun onFrame(positionMs: Long, durationMs: Long, paused: Boolean, ended: Boolean) {
        if (!info.enabled || info.title.isBlank()) return
        val decision = TraktScrobbleGate.decide(
            state,
            TraktScrobbleGate.Frame(positionMs, durationMs, paused, ended),
        )
        state = decision.next
        val action = decision.action ?: return
        channel.trySend(
            Pending(action, TraktScrobbleGate.progressPercent(positionMs, durationMs)),
        )
    }

    /**
     * 收尾（退出播放 / 切集前）：playing / paused 才报 stop；
     * 报完关 channel，内部协程消费完队列退出。重复调用安全。
     */
    fun stop(positionMs: Long, durationMs: Long) {
        if (!info.enabled || info.title.isBlank()) {
            channel.close()
            return
        }
        val decision = TraktScrobbleGate.stopDecision(state)
        state = decision.next
        decision.action?.let {
            channel.trySend(
                Pending(it, TraktScrobbleGate.progressPercent(positionMs, durationMs)),
            )
        }
        channel.close()
    }

    /** 串行发送：登录检查 → 匹配（客户端有落盘缓存，同剧多集不重搜）→ scrobble。 */
    private suspend fun send(pending: Pending) {
        if (!client.isLoggedIn()) return
        val match = client.match(
            title = info.title,
            year = info.year,
            series = info.series,
            tmdbId = info.tmdbId,
            imdbId = info.imdbId,
        ) ?: run {
            Log.i(TAG, "没匹配到「${info.title}」，跳过 ${pending.action}")
            return
        }
        client.scrobble(
            action = pending.action,
            match = match,
            season = info.season,
            episode = info.episode,
            progress = pending.progress,
        )
        Log.i(TAG, "${pending.action} ${match.title} ${pending.progress.toInt()}%")
    }
}