package com.dvplayer.data.trakt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [TraktScrobbleGate]：播放中 scrobble 的状态机裁决。
 *
 * 与 macOS `PlayerSession` / Windows `PlayWindow` 的口径对齐：
 * 起播 5 秒后才报 start；暂停报 pause、恢复报 start；收尾报 stop；
 * 进度夹到 0.1–100。
 */
class TraktScrobbleGateTest {

    private fun frame(
        positionMs: Long = 0,
        durationMs: Long = 0,
        paused: Boolean = false,
        ended: Boolean = false,
    ) = TraktScrobbleGate.Frame(positionMs, durationMs, paused, ended)

    @Test
    fun `idle does not report before the start threshold`() {
        // 加载慢 / 刚起播：位置没过 5 秒门槛，不报。
        val early = TraktScrobbleGate.decide(
            TraktScrobbleGate.State.IDLE,
            frame(positionMs = 4_000, durationMs = 60_000),
        )
        assertNull(early.action)
        assertEquals(TraktScrobbleGate.State.IDLE, early.next)

        // 时长未知（0）也不报。
        val noDuration = TraktScrobbleGate.decide(
            TraktScrobbleGate.State.IDLE,
            frame(positionMs = 30_000, durationMs = 0),
        )
        assertNull(noDuration.action)

        // 暂停中起播（续播进来就是暂停态）不报。
        val paused = TraktScrobbleGate.decide(
            TraktScrobbleGate.State.IDLE,
            frame(positionMs = 30_000, durationMs = 60_000, paused = true),
        )
        assertNull(paused.action)

        // 播完（ended）不报。
        val ended = TraktScrobbleGate.decide(
            TraktScrobbleGate.State.IDLE,
            frame(positionMs = 30_000, durationMs = 60_000, ended = true),
        )
        assertNull(ended.action)
    }

    @Test
    fun `idle reports start once past the threshold`() {
        // 真出画 5 秒后：报 start，进 PLAYING。
        val started = TraktScrobbleGate.decide(
            TraktScrobbleGate.State.IDLE,
            frame(positionMs = 6_000, durationMs = 60_000),
        )
        assertEquals("start", started.action)
        assertEquals(TraktScrobbleGate.State.PLAYING, started.next)
    }

    @Test
    fun `playing reports pause only when paused`() {
        val still = TraktScrobbleGate.decide(
            TraktScrobbleGate.State.PLAYING,
            frame(positionMs = 10_000, durationMs = 60_000),
        )
        assertNull(still.action)
        assertEquals(TraktScrobbleGate.State.PLAYING, still.next)

        val paused = TraktScrobbleGate.decide(
            TraktScrobbleGate.State.PLAYING,
            frame(positionMs = 10_000, durationMs = 60_000, paused = true),
        )
        assertEquals("pause", paused.action)
        assertEquals(TraktScrobbleGate.State.PAUSED, paused.next)
    }

    @Test
    fun `paused reports start on resume and stays idle otherwise`() {
        // 暂停态里继续暂停：不重复报。
        val still = TraktScrobbleGate.decide(
            TraktScrobbleGate.State.PAUSED,
            frame(positionMs = 10_000, durationMs = 60_000, paused = true),
        )
        assertNull(still.action)
        assertEquals(TraktScrobbleGate.State.PAUSED, still.next)

        // 恢复：报 start，回 PLAYING。
        val resumed = TraktScrobbleGate.decide(
            TraktScrobbleGate.State.PAUSED,
            frame(positionMs = 10_000, durationMs = 60_000),
        )
        assertEquals("start", resumed.action)
        assertEquals(TraktScrobbleGate.State.PLAYING, resumed.next)
    }

    @Test
    fun `stop only reports from playing or paused`() {
        val idle = TraktScrobbleGate.stopDecision(TraktScrobbleGate.State.IDLE)
        assertNull(idle.action)
        assertEquals(TraktScrobbleGate.State.IDLE, idle.next)

        val stopped = TraktScrobbleGate.stopDecision(TraktScrobbleGate.State.STOPPED)
        assertNull(stopped.action)

        val playing = TraktScrobbleGate.stopDecision(TraktScrobbleGate.State.PLAYING)
        assertEquals("stop", playing.action)
        assertEquals(TraktScrobbleGate.State.STOPPED, playing.next)

        val paused = TraktScrobbleGate.stopDecision(TraktScrobbleGate.State.PAUSED)
        assertEquals("stop", paused.action)
        assertEquals(TraktScrobbleGate.State.STOPPED, paused.next)
    }

    @Test
    fun `stopped never reports again`() {
        // 切集 / 退出后状态事件还在来（内核轮询）：不再报任何东西。
        val d = TraktScrobbleGate.decide(
            TraktScrobbleGate.State.STOPPED,
            frame(positionMs = 30_000, durationMs = 60_000),
        )
        assertNull(d.action)
        assertEquals(TraktScrobbleGate.State.STOPPED, d.next)
    }

    @Test
    fun `progress is clamped to the trakt valid range`() {
        // 与桌面 max(0.1, min(100, ratio)) 同口径。
        assertEquals(50.0, TraktScrobbleGate.progressPercent(30_000, 60_000), 1e-9)
        assertEquals(0.1, TraktScrobbleGate.progressPercent(0, 60_000), 1e-9)
        assertEquals(0.1, TraktScrobbleGate.progressPercent(1, 60_000), 1e-9)
        assertEquals(100.0, TraktScrobbleGate.progressPercent(60_000, 60_000), 1e-9)
        // 异常值（进度超 100%）夹到 100。
        assertEquals(100.0, TraktScrobbleGate.progressPercent(90_000, 60_000), 1e-9)
        // 时长未知：给最低有效值，别让 0 被 Trakt 当无效。
        assertEquals(0.1, TraktScrobbleGate.progressPercent(30_000, 0), 1e-9)
        assertEquals(0.1, TraktScrobbleGate.progressPercent(30_000, 500), 1e-9)
    }

    @Test
    fun `full session sequence matches the desktop order`() {
        // 起播 → 暂停 → 恢复 → 退出：start / pause / start / stop。
        var state = TraktScrobbleGate.State.IDLE
        val actions = mutableListOf<String>()

        fun step(positionMs: Long, paused: Boolean, ended: Boolean = false) {
            val d = TraktScrobbleGate.decide(
                state,
                frame(positionMs, 60_000, paused, ended),
            )
            state = d.next
            d.action?.let { actions += it }
        }

        step(1_000, paused = false)   // 还在加载：不报
        step(6_000, paused = false)   // 出画 5 秒：start
        step(10_000, paused = true)   // 暂停：pause
        step(10_000, paused = false)  // 恢复：start
        val stop = TraktScrobbleGate.stopDecision(state)
        stop.action?.let { actions += it }

        assertEquals(listOf("start", "pause", "start", "stop"), actions)
    }
}