package com.dvplayer.ui.tv

import com.dvplayer.core.MediaLibrary
import com.dvplayer.core.SourceConfig
import com.dvplayer.core.SourceConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 长按标题键态机与隐私会话纯辅助函数的 JVM 单测（不依赖 Compose / Android 框架）。 */
class TvPrivacyLongPressTest {

    @Test
    fun `initial state is idle`() {
        val machine = TvLongPressStateMachine()
        assertEquals(TvLongPressState.Idle, machine.state)
    }

    @Test
    fun `release before 500ms does not trigger and consumes up`() {
        val machine = TvLongPressStateMachine()
        val down = machine.handle(TvLongPressEvent.Pressed)
        assertEquals(TvLongPressState.Holding, down.state)
        assertTrue(down.consumed)
        assertFalse(down.trigger)

        // 499ms 内松开（未到 500ms 超时点）：不触发回调，消费 UP 回 Idle。
        val up = machine.handle(TvLongPressEvent.Released)
        assertEquals(TvLongPressState.Idle, up.state)
        assertTrue(up.consumed)
        assertFalse(up.trigger)

        // 迟到（或取消后残留的）超时事件也不再触发。
        val lateTimeout = machine.handle(TvLongPressEvent.Timeout)
        assertEquals(TvLongPressState.Idle, lateTimeout.state)
        assertFalse(lateTimeout.trigger)
    }

    @Test
    fun `500ms timeout fires once and repeat downs are ignored and final up is consumed`() {
        val machine = TvLongPressStateMachine()
        machine.handle(TvLongPressEvent.Pressed)
        val timeout = machine.handle(TvLongPressEvent.Timeout)
        assertEquals(TvLongPressState.Fired, timeout.state)
        assertTrue(timeout.consumed)
        assertTrue(timeout.trigger)

        // 触发后的 repeat KeyDown 不再重复触发，但仍消费避免穿透。
        repeat(3) {
            val repeat = machine.handle(TvLongPressEvent.Pressed)
            assertEquals(TvLongPressState.Fired, repeat.state)
            assertTrue(repeat.consumed)
            assertFalse(repeat.trigger)
        }

        // 最终 KeyUp 消费并回 Idle，阻止底层合成 click。
        val up = machine.handle(TvLongPressEvent.Released)
        assertEquals(TvLongPressState.Idle, up.state)
        assertTrue(up.consumed)
        assertFalse(up.trigger)
    }

    @Test
    fun `focus loss while holding cancels timer so late timeout never fires`() {
        val machine = TvLongPressStateMachine()
        machine.handle(TvLongPressEvent.Pressed)
        val cancelled = machine.handle(TvLongPressEvent.Cancelled)
        assertEquals(TvLongPressState.Idle, cancelled.state)
        assertFalse(cancelled.trigger)
        assertFalse(machine.handle(TvLongPressEvent.Timeout).trigger)
        // 失焦后的 UP 不再被长按锚点消费（避免误吞其它焦点目标的抬起）。
        assertFalse(machine.handle(TvLongPressEvent.Released).consumed)
    }

    @Test
    fun `disabled press when a private flow is already open never triggers`() {
        val machine = TvLongPressStateMachine()
        val down = machine.handle(TvLongPressEvent.Pressed, enabled = false)
        assertEquals(TvLongPressState.Idle, down.state)
        assertFalse(down.trigger)
        assertFalse(machine.handle(TvLongPressEvent.Timeout).trigger)
    }

    @Test
    fun `idle up is not consumed and cancel from fired resets cleanly for next press`() {
        val machine = TvLongPressStateMachine()
        assertFalse(machine.handle(TvLongPressEvent.Released).consumed)
        machine.handle(TvLongPressEvent.Pressed)
        machine.handle(TvLongPressEvent.Timeout)
        // 弹层抢焦点导致锚点失焦（Cancelled）后，下一次长按仍能重新计时触发。
        machine.handle(TvLongPressEvent.Cancelled)
        assertEquals(TvLongPressState.Idle, machine.state)
        assertEquals(TvLongPressState.Holding, machine.handle(TvLongPressEvent.Pressed).state)
        assertTrue(machine.handle(TvLongPressEvent.Timeout).trigger)
    }

    @Test
    fun `normal active source id falls back to null when pointing to hidden or deleted source`() {
        val normal = listOf(
            SourceConfig(id = "n1", name = "客厅", kind = "emby", base = "http://a"),
            SourceConfig(id = "n2", name = "卧室", kind = "emby", base = "http://b"),
        )
        assertEquals("n2", tvNormalActiveSourceId("n2", normal))
        assertNull(tvNormalActiveSourceId("hidden1", normal))
        assertNull(tvNormalActiveSourceId("", normal))
    }

    @Test
    fun `unlock entry requires ok connection or offline index with non empty libraries`() {
        val ok = SourceConnection(id = "h", name = "H", kind = "emby", ok = true)
        val offline = SourceConnection(id = "h", name = "H", kind = "emby", ok = false, offlineIndex = true)
        val failed = SourceConnection(id = "h", name = "H", kind = "emby", ok = false, error = "超时")

        assertTrue(tvPrivateUnlockAllowed(ok, libraryCount = 0))
        assertTrue(tvPrivateUnlockAllowed(offline, libraryCount = 2))
        assertFalse(tvPrivateUnlockAllowed(offline, libraryCount = 0))
        assertFalse(tvPrivateUnlockAllowed(failed, libraryCount = 5))
        assertFalse(tvPrivateUnlockAllowed(null, libraryCount = 5))
    }

    @Test
    fun `private session libraries only contain target source and exclude hidden category`() {
        val libs = listOf(
            MediaLibrary(id = "l1", title = "电影", sourceId = "h", category = "movie"),
            MediaLibrary(id = "l2", title = "隐藏", sourceId = "h", category = "hidden"),
            MediaLibrary(id = "l3", title = "其它源", sourceId = "n1", category = "movie"),
        )
        assertEquals(listOf("l1"), tvPrivateSessionLibraries(libs, "h").map { it.id })
    }
}
