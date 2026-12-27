package com.dvplayer.app.tv

import android.view.KeyEvent
import com.dvplayer.ui.tv.TvEpisode
import com.dvplayer.ui.tv.TvPlaybackTab
import com.dvplayer.ui.tv.TvPlaybackUi
import com.dvplayer.ui.tv.TvTrackPanelKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放页键路由判定的单测：逐条钉住遥控器键语义——OK 让位 / 重试 / 暂停、
 * 标签行聚焦时 OK 与 ↓ 同向进内容第一项（内容在标签行下方展开）、
 * ↓ / MENU 唤出底部标签行、↑ 不唤出，标签聚焦即展开内容后再按 ↓ 进内容
 * 第一项、内容区 ↑ 逐项上移、首项再回标签行（多季抽屉剧集行先回季胶囊行）、
 * BACK 由 Activity 处理、←→ 与快进/快退媒体键共用按住累计与窗口合并 seek、物理媒体键
 * （播放暂停 / 停止 / 上下集）、会话缺失时的让位、非 ACTION_DOWN 放行。
 * 快进 / 快退媒体键的「所有 UP 进合并窗口、期满单次合并提交」单独钉在
 * [routeMediaSeekKey] + [TvSeekAccumulator]（单击 UP 不即提交窗口期满提交 /
 * 连续点按全程合并不提交 / 拆对与慢速点按簇内不提交簇停提交 /
 * 按住 repeat 窗口提交 / 漏 UP 继续累计 / 假 UP 窗口期 repeat 恢复 /
 * 换方向重起 / seek 中再按的 floor / 无按下 UP 放行 / 直播与无会话边界 /
 * reset）。键语义或判定顺序的任何变化都先在这里红。
 */
class TvKeyRoutingTest {

    /** 假会话：只记调用，不碰引擎。 */
    private class FakeControls(
        override var errorText: String? = null,
        override var positionMs: Long = 0,
    ) : TvPlaybackControls {
        val calls = mutableListOf<String>()
        override fun togglePause() { calls += "togglePause" }
        override fun retry() { calls += "retry" }
        override fun seekTo(positionMs: Long) {
            calls += "seekTo:$positionMs"
            this.positionMs = positionMs
        }

        override fun stop() { calls += "stop" }
        override fun discNav(action: String) { calls += "discNav:$action" }
    }

    private val down = KeyEvent.ACTION_DOWN
    private val up = KeyEvent.ACTION_UP

    // ------------------------------------------------------------ OK 键

    @Test
    fun `OK 在抽屉开着时放行`() {
        val ui = TvPlaybackUi().apply { drawerOpen = true }
        val controls = FakeControls()
        assertFalse(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, controls))
        assertTrue(controls.calls.isEmpty())
    }

    @Test
    fun `OK 在面板开着时放行`() {
        val ui = TvPlaybackUi().apply { panelOpen = true }
        val controls = FakeControls()
        assertFalse(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, controls))
        assertTrue(controls.calls.isEmpty())
    }

    @Test
    fun `OK 在标签行聚焦时进内容第一项`() {
        // 新键位：内容在标签行下方展开，OK 与 ↓ 同向——标签行聚焦时 OK 进内容。
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            focusTag(TvPlaybackTab.ORIGINAL)
        }
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, controls))
        assertTrue(ui.panelOpen)
        assertTrue(ui.panelFocused)
        assertTrue(ui.panelContentFocused)
        assertEquals(1, ui.panelFocusTick)
        assertFalse(ui.barFocused)
        assertTrue("进内容不该碰会话", controls.calls.isEmpty())
    }

    @Test
    fun `OK 在信息标签聚焦时放行`() {
        // 信息标签没有内容：OK 放行进焦点系统（点击 = 重聚焦空操作）。
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            focusInfoTag()
        }
        assertFalse(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, FakeControls()))
    }

    @Test
    fun `OK 在会话缺失时放行`() {
        val ui = TvPlaybackUi()
        assertFalse(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, null))
    }

    @Test
    fun `OK 在加载失败时触发重新加载`() {
        var retries = 0
        val ui = TvPlaybackUi().apply { retryLoad = { retries++ } }
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, null))
        assertEquals(1, retries)
    }

    @Test
    fun `OK 有错误时重试`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(errorText = "解码失败")
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, controls))
        assertEquals(listOf("retry"), controls.calls)
    }

    @Test
    fun `OK 无错误时切换暂停`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, controls))
        assertEquals(listOf("togglePause"), controls.calls)
    }

    @Test
    fun `OK 暂停不唤出控制条`() {
        // 新键位：OK 只切暂停，不唤出控制层（只有 ↓ / MENU 唤出）。
        val ui = TvPlaybackUi().apply { controlsVisible = false }
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, controls))
        assertFalse(ui.controlsVisible)
        assertFalse(ui.focusBarRequested)
        assertEquals(1, ui.controlsTick)
    }

    // ------------------------------------------------------------ MENU 键

    @Test
    fun `MENU 唤出控制栏且消费`() {
        val ui = TvPlaybackUi()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MENU, ui, null))
        assertTrue(ui.focusBarRequested)
        assertTrue(ui.controlsVisible)
        assertFalse(ui.infoOpen)
    }

    @Test
    fun `唤出控制条的键同步翻 controlsVisible`() {
        // 竞态回归：controlsVisible 必须在 routeTvKey 返回前同步置真，
        // 不能等 LaunchedEffect 异步翻旗；↑ 不再唤出。
        val downUi = TvPlaybackUi()
        routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, downUi, null)
        assertTrue(downUi.controlsVisible)
        val menu = TvPlaybackUi()
        routeTvKey(down, KeyEvent.KEYCODE_MENU, menu, null)
        assertTrue(menu.controlsVisible)
        // 收抽屉 / 收面板回条的两个分支同样要翻回来（控制条保持可见）。
        val drawer = TvPlaybackUi().apply {
            controlsVisible = true
            drawerOpen = true
        }
        routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, drawer, null)
        assertTrue(drawer.controlsVisible)
        val panel = TvPlaybackUi().apply {
            controlsVisible = true
            panelOpen = true
        }
        routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, panel, null)
        assertTrue(panel.controlsVisible)
    }

    @Test
    fun `MENU 不需要会话`() {
        // 唤控制栏与播放会话无关：会话为 null 也消费。
        val ui = TvPlaybackUi()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MENU, ui, null))
        assertTrue(ui.focusBarRequested)
    }

    // ------------------------------------------------------------ ↓ 键

    @Test
    fun `DOWN 在抽屉或面板开着时放行`() {
        val drawerUi = TvPlaybackUi().apply { drawerOpen = true }
        assertFalse(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, drawerUi, FakeControls()))
        val panelUi = TvPlaybackUi().apply {
            panelOpen = true
            panelFocused = true
        }
        assertFalse(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, panelUi, FakeControls()))
    }

    @Test
    fun `第一下 DOWN 只唤出进度控制条第二下才送焦点展开菜单`() {
        val ui = TvPlaybackUi()
        // 第一下 ↓：只弹底部进度控制条，不送焦点、不展开菜单
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls()))
        assertTrue(ui.controlsVisible)
        assertFalse(ui.focusBarRequested)
        assertFalse(ui.panelOpen)
        assertFalse(ui.drawerOpen)
        assertFalse(ui.barFocused)

        // 第二下 ↓：送焦点进标签行（由屏幕层 focusTag 展开菜单）
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls()))
        assertTrue(ui.focusBarRequested)
        assertTrue(ui.controlsVisible)
        assertFalse(ui.panelOpen)
    }

    @Test
    fun `标签聚焦后再按 DOWN 进入当前标签内容第一项`() {
        // 标签行聚焦（焦点回调已展开当前标签内容）：↓ 把焦点送进内容第一项。
        val plain = TvPlaybackUi().apply {
            controlsVisible = true
            focusTag(TvPlaybackTab.ORIGINAL)
        }
        assertTrue(plain.panelOpen)
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, plain, FakeControls()))
        assertTrue(plain.panelOpen)
        assertEquals(TvPlaybackTab.ORIGINAL, plain.activeTab)
        assertTrue(plain.panelFocused)
        assertTrue(plain.panelContentFocused)
        assertEquals(1, plain.panelFocusTick)
        assertFalse(plain.barFocused)
        assertFalse(plain.drawerOpen)

        val episodic = TvPlaybackUi().apply {
            controlsVisible = true
            episodesAvailable = true
            focusTag(TvPlaybackTab.EPISODES)
        }
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, episodic, FakeControls()))
        assertTrue(episodic.panelOpen)
        assertEquals(TvPlaybackTab.EPISODES, episodic.activeTab)
        assertTrue(episodic.drawerOpen)
        assertTrue(episodic.panelContentFocused)
        assertEquals(1, episodic.panelFocusTick)
    }

    @Test
    fun `连按两次 DOWN 进面板且每次自增焦点请求`() {
        val ui = TvPlaybackUi().apply { episodesAvailable = true }
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls()))
        assertEquals(0, ui.panelFocusTick)
        // 模拟屏幕层把焦点落进控制条。
        ui.focusBarRequested = false
        ui.barFocused = true
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls()))
        assertTrue(ui.panelOpen)
        assertEquals(1, ui.panelFocusTick)
        assertTrue(ui.panelFocused)
    }

    // ------------------------------------------------------------ ↑ 键

    @Test
    fun `UP 在非控制态不唤出控制条也不碰会话`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, controls))
        assertFalse(ui.controlsVisible)
        assertFalse(ui.focusBarRequested)
        assertTrue(controls.calls.isEmpty())
    }

    @Test
    fun `UP 在抽屉剧集行先回季胶囊层`() {
        // A2 键位：多季抽屉剧集行 ↑ 请求落季胶囊行（单季没有胶囊，由屏幕层
        // 回退落标签行——路由层只发请求，不判季数）。内容（抽屉）保持展开。
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            openPanel(TvPlaybackTab.EPISODES)
            focusPanelContent()
        }
        val tickBefore = ui.panelFocusTick
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, controls))
        assertTrue(ui.panelOpen)
        assertTrue(ui.drawerOpen)
        assertTrue(ui.panelOnSeasonsRequest)
        assertFalse(ui.panelOnTabRowRequest)
        assertTrue(ui.panelContentFocused)
        assertFalse(ui.barFocused)
        assertEquals(tickBefore + 1, ui.panelFocusTick)
        assertFalse(ui.focusBarRequested)
        assertTrue(ui.controlsVisible)
        assertTrue("回季胶囊这一步不该碰会话", controls.calls.isEmpty())
    }

    @Test
    fun `UP 在季胶囊行回标签行且内容保持展开`() {
        // 季胶囊行 ↑ 直接回标签行（焦点胶囊回调维护 drawerOnSeasons）。
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            openPanel(TvPlaybackTab.EPISODES)
            focusPanelContent()
            drawerOnSeasons = true
        }
        val tickBefore = ui.panelFocusTick
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, controls))
        // 回标签行：内容（抽屉）保持展开，焦点请求落当前标签胶囊。
        assertTrue(ui.panelOpen)
        assertTrue(ui.drawerOpen)
        assertTrue(ui.barFocused)
        assertTrue(ui.tagRowFocused)
        assertFalse(ui.panelContentFocused)
        assertTrue(ui.panelOnTabRowRequest)
        assertFalse(ui.panelOnSeasonsRequest)
        assertFalse(ui.drawerOnSeasons)
        assertEquals(tickBefore + 1, ui.panelFocusTick)
        assertFalse(ui.focusBarRequested)
        assertTrue(ui.controlsVisible)
        assertTrue("回标签行这一步不该碰会话", controls.calls.isEmpty())
    }

    @Test
    fun `UP 在面板首项回标签行不动面板`() {
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            focusTag(TvPlaybackTab.ORIGINAL)
            focusPanelContent()
        }
        assertTrue("进入面板内容默认落第一项", ui.panelFirstItemFocused)
        val tickBefore = ui.panelFocusTick
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, controls))
        assertTrue(ui.panelOpen)
        assertTrue(ui.tagRowFocused)
        assertTrue(ui.panelOnTabRowRequest)
        assertFalse(ui.panelContentFocused)
        assertFalse(ui.panelFirstItemFocused)
        assertEquals(tickBefore + 1, ui.panelFocusTick)
        assertFalse(ui.focusBarRequested)
        assertTrue(ui.controlsVisible)
        assertTrue(controls.calls.isEmpty())
    }

    @Test
    fun `UP 在面板非首项放行给焦点系统逐项上移`() {
        // 焦点在「拉伸填满」等非首项：↑ 不抢回标签行，放行让焦点系统移到上一项。
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            focusTag(TvPlaybackTab.ORIGINAL)
            focusPanelContent()
            panelFirstItemFocused = false
        }
        val tickBefore = ui.panelFocusTick
        val controls = FakeControls()
        assertFalse(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, controls))
        assertTrue(ui.panelOpen)
        assertTrue(ui.panelContentFocused)
        assertFalse(ui.barFocused)
        assertFalse(ui.tagRowFocused)
        assertFalse(ui.panelOnTabRowRequest)
        assertEquals(tickBefore, ui.panelFocusTick)
        assertTrue(controls.calls.isEmpty())
    }

    @Test
    fun `UP 在面板过渡帧仍回标签行兜底`() {
        // 面板开着但焦点标志未落稳（panelContentFocused=false）：沿用旧兜底回标签行。
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            panelOpen = true
            activeTab = TvPlaybackTab.ORIGINAL
            panelFocused = true
            tagRowFocused = false
        }
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, controls))
        assertTrue(ui.panelOpen)
        assertTrue(ui.tagRowFocused)
        assertTrue(ui.panelOnTabRowRequest)
        assertEquals(1, ui.panelFocusTick)
        assertFalse(ui.focusBarRequested)
        assertTrue(ui.controlsVisible)
        assertTrue(controls.calls.isEmpty())
    }

    @Test
    fun `UP 在抽屉剧集行不受面板首项标志影响`() {
        // 抽屉（选集）保持原语义：剧集行 ↑ 先请求回季胶囊（单季屏幕层回退标签行）。
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            episodesAvailable = true
            focusTag(TvPlaybackTab.EPISODES)
            focusPanelContent()
        }
        assertFalse("抽屉不适用面板首项标志", ui.panelFirstItemFocused)
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, controls))
        assertTrue(ui.panelOnSeasonsRequest)
        assertFalse(ui.panelOnTabRowRequest)
    }

    @Test
    fun `UP 在标签行不收起面板也不改焦点`() {
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            focusTag(TvPlaybackTab.ORIGINAL)
        }
        val tickBefore = ui.panelFocusTick
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, controls))
        // 标签行聚焦即展开：↑ 不再收起面板，内容保持展开。
        assertTrue(ui.panelOpen)
        assertTrue(ui.barFocused)
        assertTrue(ui.tagRowFocused)
        assertFalse(ui.panelOnTabRowRequest)
        assertEquals(tickBefore, ui.panelFocusTick)
        assertTrue(ui.controlsVisible)
        assertTrue(controls.calls.isEmpty())
    }

    @Test
    fun `DOWN 和 MENU 在 EPISODES 标签上把焦点送进抽屉`() {
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            episodesAvailable = true
            focusTag(TvPlaybackTab.EPISODES)
        }
        val controls = FakeControls()
        val tickBefore = ui.panelFocusTick
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, controls))
        assertTrue(ui.drawerOpen)
        assertTrue(ui.panelOpen)
        assertEquals(TvPlaybackTab.EPISODES, ui.activeTab)
        assertEquals(tickBefore + 1, ui.panelFocusTick)
        assertFalse(ui.tagRowFocused)
        assertTrue(ui.panelFocused)
        assertTrue(ui.panelContentFocused)

        val menuUi = TvPlaybackUi().apply {
            controlsVisible = true
            episodesAvailable = true
            focusTag(TvPlaybackTab.EPISODES)
        }
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MENU, menuUi, controls))
        assertTrue(menuUi.drawerOpen)
        assertTrue(menuUi.panelOpen)
        assertTrue(menuUi.panelContentFocused)
        assertTrue(controls.calls.isEmpty())
    }

    @Test
    fun `MENU 在标签行聚焦时进入内容第一项`() {
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            focusTag(TvPlaybackTab.SUBTITLE)
        }
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MENU, ui, FakeControls()))
        assertTrue(ui.panelContentFocused)
        assertTrue(ui.panelFocused)
        assertEquals(1, ui.panelFocusTick)
    }

    @Test
    fun `DOWN 在信息标签聚焦时消费且不动面板内容`() {
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            focusInfoTag()
        }
        val tickBefore = ui.panelFocusTick
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls()))
        assertTrue(ui.infoOpen)
        assertFalse(ui.panelOpen)
        assertFalse(ui.panelContentFocused)
        assertEquals(tickBefore, ui.panelFocusTick)
    }

    @Test
    fun `UP 在控制条焦点时不隐藏控制条`() {
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            barFocused = true
        }
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, controls))
        assertTrue(ui.controlsVisible)
        assertTrue(ui.barFocused)
        assertTrue(controls.calls.isEmpty())
    }

    @Test
    fun `UP 在控制条可见但焦点不在任何处时保持显示`() {
        val ui = TvPlaybackUi().apply { controlsVisible = true }
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, FakeControls()))
        assertTrue(ui.controlsVisible)
        assertFalse(ui.focusBarRequested)
    }

    // ------------------------------------------------------------ ←→ 键（与快进/快退媒体键同一累计状态机）

    private fun routeDpadSeek(
        action: Int,
        keyCode: Int,
        ui: TvPlaybackUi,
        controls: TvPlaybackControls?,
        seek: TvSeekAccumulator,
        nowMs: Long,
        repeatCount: Int = 0,
        focusProbe: (() -> Boolean)? = null,
    ) = routeMediaSeekKey(action, keyCode, repeatCount, ui, controls, seek, nowMs, focusProbe)

    @Test
    fun `右键按下只累计预览不立即 seek 松开后窗口期满才单次跳转`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 65_000)
        val seek = TvSeekAccumulator(10_000L, 500L)
        assertTrue(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_RIGHT, ui, controls, seek, 0))
        assertEquals("快进 10s", ui.seekHint)
        assertTrue("按下时不应立即触发 seek（避免立即缓冲）", controls.calls.isEmpty())
        assertFalse(ui.controlsVisible)

        assertTrue(routeDpadSeek(up, KeyEvent.KEYCODE_DPAD_RIGHT, ui, controls, seek, 80))
        assertTrue(controls.calls.isEmpty())
        // 窗口 80+500=580ms 期满前不提交，期满返回单次目标 75s
        assertNull(seek.commitIfExpired(579))
        val target = seek.commitIfExpired(580)
        assertEquals(75_000L, target)
        controls.seekTo(target!!)
        assertEquals(listOf("seekTo:75000"), controls.calls)
    }

    @Test
    fun `方向键连续点按合并成停下后单次 seek 且刷新提示 tick`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 65_000)
        val seek = TvSeekAccumulator(10_000L, 500L)
        // 4 次快速连点（每次按 80ms、松开后再隔 100ms 按下一次，远小于 500ms 窗口）
        var now = 0L
        var lastUpMs = 0L
        repeat(4) { i ->
            val tickBefore = ui.seekHintTick
            assertTrue(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_RIGHT, ui, controls, seek, now))
            assertEquals("快进 ${(i + 1) * 10}s", ui.seekHint)
            assertEquals(tickBefore + 1, ui.seekHintTick)
            now += 80
            assertTrue(routeDpadSeek(up, KeyEvent.KEYCODE_DPAD_RIGHT, ui, controls, seek, now))
            lastUpMs = now
            now += 100
        }
        // 连按全程一次都没 seek；最后一次松开后 500ms 窗口期满才提交单次目标
        assertTrue(controls.calls.isEmpty())
        assertNull(seek.commitIfExpired(lastUpMs + 499))
        assertEquals(105_000L, seek.commitIfExpired(lastUpMs + 500))
    }

    @Test
    fun `方向键长按重复累计不按了才单次跳`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 65_000)
        val seek = TvSeekAccumulator(10_000L, 500L)
        routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_RIGHT, ui, controls, seek, 0, repeatCount = 0)
        routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_RIGHT, ui, controls, seek, 60, repeatCount = 1)
        routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_RIGHT, ui, controls, seek, 120, repeatCount = 2)
        assertEquals(3, seek.steps)
        assertEquals("快进 30s", ui.seekHint)
        assertTrue(controls.calls.isEmpty())
        routeDpadSeek(up, KeyEvent.KEYCODE_DPAD_RIGHT, ui, controls, seek, 180)
        assertEquals(95_000L, seek.commitIfExpired(680))
        assertTrue(controls.calls.isEmpty()) // 纯状态机不碰会话，由 Activity 窗口回调执行
    }

    @Test
    fun `左键快退累计不低于零`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 15_000)
        val seek = TvSeekAccumulator(10_000L, 500L)
        routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_LEFT, ui, controls, seek, 0)
        routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_LEFT, ui, controls, seek, 50, repeatCount = 1)
        assertEquals("快退 20s", ui.seekHint)
        assertEquals(0L, seek.targetMs)
        assertTrue(controls.calls.isEmpty())
        routeDpadSeek(up, KeyEvent.KEYCODE_DPAD_LEFT, ui, controls, seek, 100)
        assertEquals(0L, seek.commitIfExpired(600))
    }

    @Test
    fun `纯进度控制条左右键累计 seek 不弹菜单也不送焦点`() {
        val ui = TvPlaybackUi().apply { controlsVisible = true }
        val controls = FakeControls(positionMs = 65_000)
        val seek = TvSeekAccumulator(10_000L, 500L)
        assertTrue(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_LEFT, ui, controls, seek, 0))
        assertEquals("快退 10s", ui.seekHint)
        assertTrue(controls.calls.isEmpty())
        assertFalse(ui.focusBarRequested)
        assertFalse(ui.panelOpen)
        assertFalse(ui.barFocused)
        assertTrue(ui.controlsVisible)
    }

    @Test
    fun `左右键在菜单焦点抽屉面板或焦点请求途中不 seek`() {
        val seek = TvSeekAccumulator(10_000L, 500L)
        val barUi = TvPlaybackUi().apply { controlsVisible = true; barFocused = true }
        val barControls = FakeControls(positionMs = 65_000)
        assertFalse(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_LEFT, barUi, barControls, seek, 0))
        assertFalse(seek.pressing)
        assertTrue(barControls.calls.isEmpty())

        val panelUi = TvPlaybackUi().apply { controlsVisible = true; panelOpen = true }
        val panelControls = FakeControls(positionMs = 65_000)
        assertFalse(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_RIGHT, panelUi, panelControls, seek, 0))
        assertFalse(seek.pressing)
        assertTrue(panelControls.calls.isEmpty())

        // 焦点请求途中：消费掉但既不累计也不 seek，等焦点落标签行
        val inflight = TvPlaybackUi().apply { controlsVisible = true; focusBarRequested = true }
        assertTrue(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_LEFT, inflight, barControls, seek, 0))
        assertFalse(seek.pressing)
        assertTrue(barControls.calls.isEmpty())
        // 抽屉 / 会话缺失放行
        assertFalse(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_LEFT, TvPlaybackUi().apply { drawerOpen = true }, FakeControls(), seek, 0))
        assertFalse(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_RIGHT, TvPlaybackUi(), null, seek, 0))
    }

    // ------------------------------------------------------------ 物理媒体键

    @Test
    fun `播放暂停键切换暂停且消费`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, ui, controls))
        assertEquals(listOf("togglePause"), controls.calls)
        assertFalse(ui.controlsVisible)
    }

    @Test
    fun `播放暂停键有错时重试`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(errorText = "流断了")
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, ui, controls))
        assertEquals(listOf("retry"), controls.calls)
    }

    @Test
    fun `播放暂停键在会话缺失时仍消费`() {
        val ui = TvPlaybackUi()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, ui, null))
    }

    @Test
    fun `播放暂停键在抽屉开着时也生效`() {
        // 媒体键始终有效：不让位 UI 状态。
        val ui = TvPlaybackUi().apply { drawerOpen = true }
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, ui, controls))
        assertEquals(listOf("togglePause"), controls.calls)
    }

    // ------------------------------------------- 快进 / 快退媒体键（所有 UP 进合并窗口、期满单次合并提交）

    /** 合并窗口长与生产口径同值（见 TvPlaybackActivity 的窗口常量）。 */
    private val mergeWindowMs = 1_000L

    private fun newSeek() = TvSeekAccumulator(10_000L, mergeWindowMs)

    /** 模拟 Activity 的窗口定时回调：期满提交的目标经 seekTo 落地。 */
    private fun commit(seek: TvSeekAccumulator, controls: FakeControls, nowMs: Long): Long? {
        val target = seek.commitIfExpired(nowMs) ?: return null
        controls.seekTo(target)
        return target
    }

    @Test
    fun `单击快进 UP 不即提交窗口期满提交一步`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 65_000)
        val seek = newSeek()
        // 首次按下：计一步、不 seek，提示累计预览。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0))
        assertTrue(controls.calls.isEmpty())
        assertEquals("快进 10s", ui.seekHint)
        // 松开：不立即 seek，进合并窗口（单击也付出窗口延迟——产品定案）。
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 100))
        assertTrue(controls.calls.isEmpty())
        assertEquals("快进 10s", ui.seekHint)
        assertFalse(seek.pressing)
        // 窗口未满：不提交。
        assertNull(seek.commitIfExpired(100 + mergeWindowMs - 1))
        assertTrue(controls.calls.isEmpty())
        // 窗口期满：合并单次 seek 到累计目标。
        assertEquals(75_000L, commit(seek, controls, 100 + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:75000"), controls.calls)
    }

    @Test
    fun `连续点按全程不提交簇停后单次合并`() {
        // 5 次连续点按（间隔 200ms，都在合并窗口内）：每次按下计一步、
        // 松开进窗口、下一次按下取消待提交继续累计；全程不 seek，
        // 最后一次松开后窗口期满单次合并提交。
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 0)
        val seek = newSeek()
        var now = 0L
        repeat(5) { i ->
            assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, now))
            assertEquals("快进 ${(i + 1) * 10}s", ui.seekHint)
            now += 100
            assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, now))
            now += 100
            assertTrue("簇内点按不该提交", controls.calls.isEmpty())
        }
        // 最后一次松开后合并窗口期满：单次合并 seek（+50s）。
        assertEquals(50_000L, commit(seek, controls, now + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:50000"), controls.calls)
    }

    @Test
    fun `拆对按住对间隔超旧窗口簇内不提交簇停后单次提交`() {
        // 盒子把长按拆成多对 DOWN/UP、对间隔 800ms（大于旧 500ms 窗口、小于
        // 合并窗口）：所有 UP 一律进窗口、簇内不提交，簇停后单次合并——
        // 缓冲不出现在按键动作中间。
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 65_000)
        val seek = newSeek()
        // 按住首段：带 repeat 累计 3 步（+30s 未落地）。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 1, ui, controls, seek, 100))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 2, ui, controls, seek, 200))
        // 首段松开：所有 UP 一律进合并窗口，不立即提交。
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 300))
        assertTrue(controls.calls.isEmpty())
        // 拆对（对间隔 800ms > 旧 500ms 窗口）：仍在合并窗口内，簇内不提交。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 1_100))
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 1_200))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 2_000))
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 2_100))
        assertTrue("拆对期间不该出现 seek", controls.calls.isEmpty())
        // 簇停（最后一次松开）后窗口期满：单次合并提交 +50s。
        assertEquals(115_000L, commit(seek, controls, 2_100 + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:115000"), controls.calls)
    }

    @Test
    fun `媒体键每类事件都刷新 seek 提示计时`() {
        // 首次 DOWN / 重复 DOWN / UP 都走 showSeekHint：tick 逐事件自增，
        // 屏幕层按 tick 重新计时，按住累计期间提示持续在屏。
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 0)
        val seek = newSeek()
        routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0)
        assertEquals("快进 10s", ui.seekHint)
        assertEquals(1, ui.seekHintTick)
        routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 1, ui, controls, seek, 50)
        assertEquals("快进 20s", ui.seekHint)
        assertEquals(2, ui.seekHintTick)
        routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 100)
        assertEquals("快进 20s", ui.seekHint)
        assertEquals(3, ui.seekHintTick)
    }

    @Test
    fun `同文案重复触发也刷新 seek 提示计时`() {
        // 新一簇累计与上一簇出同文案（如都从「快进 10s」起）：tick 必须继续
        // 自增，否则同文案赋值不重启自清计时，提示会在操作中途消失。
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 0)
        val seek = newSeek()
        routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0)
        routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 100)
        assertEquals("快进 10s", ui.seekHint)
        assertEquals(2, ui.seekHintTick)
        assertEquals(10_000L, commit(seek, controls, 100 + mergeWindowMs + 1))
        // 第二簇首按（间隔 > 合并窗口）：同文案「快进 10s」再现。
        routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 2_000)
        assertEquals("快进 10s", ui.seekHint)
        assertEquals(3, ui.seekHintTick)
    }

    @Test
    fun `跨窗口两簇点按各 seek 一次`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 10_000)
        val seek = newSeek()
        // 第一簇：3 次点按（间隔 200ms < 合并窗口）全程合并、不提交。
        var now = 0L
        repeat(3) {
            routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, now)
            now += 100
            routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, now)
            now += 100
        }
        assertTrue(controls.calls.isEmpty())
        // 跨过合并窗口（>1000ms 无新按下）：第一簇提交（+30s）。
        assertEquals(40_000L, commit(seek, controls, now + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:40000"), controls.calls)
        // 第二簇：2 次点按（位置已落地 40s），同样全程合并。
        repeat(2) {
            routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, now)
            now += 100
            routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, now)
            now += 100
        }
        assertEquals(60_000L, commit(seek, controls, now + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:40000", "seekTo:60000"), controls.calls)
    }

    @Test
    fun `按住 repeat 后 UP 窗口期满单次提交`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 65_000)
        val seek = newSeek()
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0))
        // 系统重复：每事件累计一步，期间不 seek。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 1, ui, controls, seek, 100))
        assertEquals("快进 20s", ui.seekHint)
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 2, ui, controls, seek, 200))
        assertEquals("快进 30s", ui.seekHint)
        assertTrue(controls.calls.isEmpty())
        // 松开：所有 UP 一律进合并窗口，不立即 seek。
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 300))
        assertTrue(controls.calls.isEmpty())
        assertEquals("快进 30s", ui.seekHint)
        // 窗口未满：不提交。
        assertNull(seek.commitIfExpired(300 + mergeWindowMs - 1))
        assertTrue(controls.calls.isEmpty())
        // 窗口期满：单次 seek 到累计目标（+30s）。
        assertEquals(95_000L, commit(seek, controls, 300 + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:95000"), controls.calls)
    }

    @Test
    fun `快退媒体键不低于零`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 5_000)
        val seek = newSeek()
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_REWIND, 0, ui, controls, seek, 0))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_REWIND, 1, ui, controls, seek, 100))
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_REWIND, 0, ui, controls, seek, 200))
        assertEquals(0L, commit(seek, controls, 200 + mergeWindowMs + 1))
        // 5s − 20s 夹到 0，不倒负。
        assertEquals(listOf("seekTo:0"), controls.calls)
    }

    @Test
    fun `seek 进行中再按以未落地目标做 floor`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 65_000)
        val seek = newSeek()
        // 第一次点按：窗口期满提交 75s。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0))
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 100))
        assertEquals(75_000L, commit(seek, controls, 100 + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:75000"), controls.calls)
        // 引擎 seek 还在路上：位置没落地（FakeControls 的 seekTo 会同步更新位置，
        // 手动拨回 seek 前的值模拟）。
        controls.positionMs = 65_000
        // 再按（间隔 > 合并窗口，独立新簇）：floor = 上次未落地的目标 75s
        // （不用旧位置 65s，不倒走；没有 floor 会跳回 75s 而不是 85s）。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 2_000))
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 2_100))
        assertEquals(85_000L, commit(seek, controls, 2_100 + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:75000", "seekTo:85000"), controls.calls)
    }

    @Test
    fun `漏 UP 后新 DOWN 继续累计不重置`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 65_000)
        val seek = newSeek()
        // 按住累计 3 步（目标 95s）后漏 UP：又收到 repeatCount=0 的 DOWN。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 1, ui, controls, seek, 50))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 2, ui, controls, seek, 100))
        // 同方向新 DOWN：不重置步数，在未落地目标上继续累计一步（不是回到 1 步 / 75s）。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 150))
        assertEquals(4, seek.steps)
        assertEquals(105_000L, seek.targetMs)
        // 松开：有 repeat 证据 → 进合并窗口，期满单次提交。
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 200))
        assertEquals(105_000L, commit(seek, controls, 200 + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:105000"), controls.calls)
    }

    @Test
    fun `待提交窗口内的重复事件恢复累计防假 UP`() {
        // 漏 UP 防御（窗口期变体）：UP 之后 repeat 又来 = 键其实没松开，
        // 恢复累计并取消待提交——假 UP 不会造成窗口中途 seek。
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 65_000)
        val seek = newSeek()
        // 按住累计 2 步后来了一个假 UP：进合并窗口。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 1, ui, controls, seek, 100))
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 200))
        assertTrue(seek.pendingTargetMs >= 0)
        // 窗口内 repeat 又来：按住仍在继续 → 恢复累计、取消待提交。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 2, ui, controls, seek, 400))
        assertTrue(seek.pressing)
        assertEquals(-1L, seek.pendingTargetMs)
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 3, ui, controls, seek, 500))
        assertEquals(3, seek.steps)
        assertEquals(95_000L, seek.targetMs)
        // 真松开：进窗口，期满单次合并提交——假 UP 期间从未出现中途 seek。
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 600))
        assertTrue(controls.calls.isEmpty())
        assertEquals(95_000L, commit(seek, controls, 600 + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:95000"), controls.calls)
    }

    @Test
    fun `提交后迟到重复不 seek 不出零秒提示`() {
        // 单击提交后（无按下态、无待提交）迟到的 repeat：空操作、不刷提示，
        // 避免「快进 0s」这类无意义文案。
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 0)
        val seek = newSeek()
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0))
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 100))
        assertTrue(controls.calls.isEmpty())
        assertEquals(10_000L, commit(seek, controls, 100 + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:10000"), controls.calls)
        val tickAfterCommit = ui.seekHintTick
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 1, ui, controls, seek, 2_500))
        assertEquals(listOf("seekTo:10000"), controls.calls)
        assertEquals("快进 10s", ui.seekHint)
        assertEquals(tickAfterCommit, ui.seekHintTick)
    }

    @Test
    fun `换方向起新累计丢弃未落地目标`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 65_000)
        val seek = newSeek()
        // 按住快进累计 3 步（95s 未落地）后（漏 UP）直接按快退：意图改变，
        // 旧未落地目标作废，从当前位置重新起算。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 1, ui, controls, seek, 50))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 2, ui, controls, seek, 100))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_REWIND, 0, ui, controls, seek, 150))
        assertEquals(1, seek.steps)
        assertEquals(55_000L, seek.targetMs)
        // 快退松开进合并窗口，期满提交。
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_REWIND, 0, ui, controls, seek, 200))
        assertTrue(controls.calls.isEmpty())
        assertEquals(55_000L, commit(seek, controls, 200 + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:55000"), controls.calls)
    }

    @Test
    fun `无按下的 UP 放行`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 65_000)
        val seek = newSeek()
        assertFalse(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0))
        assertTrue(controls.calls.isEmpty())
    }

    @Test
    fun `快进快退媒体键在会话缺失时消费不 seek`() {
        val seek = newSeek()
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, TvPlaybackUi(), null, seek, 0))
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, TvPlaybackUi(), null, seek, 100))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_REWIND, 0, TvPlaybackUi(), null, seek, 200))
        // 无会话的 UP 顺手清状态：没有待提交残留。
        assertEquals(-1L, seek.pendingTargetMs)
    }

    @Test
    fun `reset 清按下态待提交窗口与 floor`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 65_000)
        val seek = newSeek()
        // 第一簇点按：窗口期满提交（floor=75s）。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0))
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 100))
        assertEquals(75_000L, commit(seek, controls, 100 + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:75000"), controls.calls)
        // 引擎位置没落地；第二簇按住进合并窗口（待提交）。
        controls.positionMs = 65_000
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 2_000))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 1, ui, controls, seek, 2_050))
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 2_100))
        assertTrue(seek.pendingTargetMs >= 0)
        // 模拟换会话 / 其它 seek 入口：按下态、待提交窗口与 floor 一起清。
        seek.reset()
        assertFalse(seek.pressing)
        assertNull(seek.commitIfExpired(10_000))
        assertEquals(listOf("seekTo:75000"), controls.calls)
        // floor 已清：基准回到当前位置 65s（不清则 floor=75s，会跳到 85s）。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 3_000))
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 3_100))
        assertEquals(75_000L, commit(seek, controls, 3_100 + mergeWindowMs + 1))
        assertEquals(listOf("seekTo:75000", "seekTo:75000"), controls.calls)
    }

    @Test
    fun `停止键消费并停会话`() {
        // 停止 = 退出播放：会话释放内核；页面退出由 Activity 收尾。
        val ui = TvPlaybackUi().apply { drawerOpen = true }
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MEDIA_STOP, ui, controls))
        assertEquals(listOf("stop"), controls.calls)
    }

    @Test
    fun `停止键在会话缺失时仍消费`() {
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MEDIA_STOP, TvPlaybackUi(), null))
    }

    @Test
    fun `下一集上一集键走入口回调`() {
        val deltas = mutableListOf<Int>()
        val ui = TvPlaybackUi().apply { playNeighborEpisode = { deltas += it } }
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MEDIA_NEXT, ui, FakeControls()))
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MEDIA_PREVIOUS, ui, FakeControls()))
        assertEquals(listOf(1, -1), deltas)
    }

    @Test
    fun `无选集时上下集键忽略不报错`() {
        // 入口为 null（没有选集 / 直播 / 未注册）：消费掉、不出错。
        val ui = TvPlaybackUi()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MEDIA_NEXT, ui, FakeControls()))
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MEDIA_PREVIOUS, ui, null))
    }

    // ------------------------------------------------------------ 通用语义

    @Test
    fun `非 ACTION_DOWN 一律放行且不动状态`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls()
        assertFalse(routeTvKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, ui, controls))
        assertFalse(routeTvKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU, ui, controls))
        assertEquals(0, ui.controlsTick)
        assertFalse(ui.infoOpen)
    }

    @Test
    fun `未处理的键放行但仍算控制条活动`() {
        // BACK 等不在这里消费（放行进默认链），但控制层要重新出现：
        // controlsTick 照加。
        val ui = TvPlaybackUi()
        val controls = FakeControls()
        assertFalse(routeTvKey(down, KeyEvent.KEYCODE_BACK, ui, controls))
        assertEquals(1, ui.controlsTick)
        assertTrue(controls.calls.isEmpty())
        assertFalse(ui.controlsVisible)
    }

    @Test
    fun `每次 ACTION_DOWN 都算控制条活动`() {
        val ui = TvPlaybackUi()
        routeTvKey(down, KeyEvent.KEYCODE_BACK, ui, null)
        routeTvKey(down, KeyEvent.KEYCODE_MENU, ui, null)
        assertEquals(2, ui.controlsTick)
    }

    @Test
    fun `任意其它键都不唤出控制层`() {
        val ui = TvPlaybackUi()
        routeTvKey(down, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, ui, FakeControls())
        routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, FakeControls())
        routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_RIGHT, ui, FakeControls(positionMs = 1_000), TvSeekAccumulator(10_000L, 500L), 0)
        routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, FakeControls())
        routeTvKey(down, KeyEvent.KEYCODE_VOLUME_UP, ui, FakeControls())
        routeTvKey(down, KeyEvent.KEYCODE_INFO, ui, FakeControls())
        assertFalse(ui.controlsVisible)
        assertFalse(ui.focusBarRequested)
        assertFalse(ui.panelOpen)
    }

    // ------------------------------------------------------------ 直播直链（seek 禁用）

    @Test
    fun `直播下左右键吃掉不 seek`() {
        // 直播无时长语义：←→ 消费掉但不累计、不动会话、不出提示。
        val ui = TvPlaybackUi().apply { live = true }
        val controls = FakeControls(positionMs = 65_000)
        val seek = TvSeekAccumulator(10_000L, 500L)
        assertTrue(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_RIGHT, ui, controls, seek, 0))
        assertTrue(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_LEFT, ui, controls, seek, 10))
        assertFalse(seek.pressing)
        assertTrue(controls.calls.isEmpty())
        assertNull(ui.seekHint)
    }

    @Test
    fun `直播下左右键在条焦点或会话缺失时仍放行`() {
        val liveUi = TvPlaybackUi().apply {
            live = true
            barFocused = true
        }
        assertFalse(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_RIGHT, liveUi, FakeControls(), TvSeekAccumulator(10_000L, 500L), 0))
        val nullControls = TvPlaybackUi().apply { live = true }
        assertFalse(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_LEFT, nullControls, null, TvSeekAccumulator(10_000L, 500L), 0))
    }

    @Test
    fun `直播下快进快退媒体键吃掉不 seek`() {
        val ui = TvPlaybackUi().apply { live = true }
        val controls = FakeControls(positionMs = 65_000)
        val seek = newSeek()
        // 三类事件都吃掉：不累计、不 seek、无待提交残留。
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 0))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 1, ui, controls, seek, 100))
        assertTrue(routeMediaSeekKey(up, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0, ui, controls, seek, 200))
        assertTrue(routeMediaSeekKey(down, KeyEvent.KEYCODE_MEDIA_REWIND, 0, ui, controls, seek, 300))
        assertTrue(controls.calls.isEmpty())
        assertNull(ui.seekHint)
        assertFalse(seek.pressing)
        assertNull(seek.commitIfExpired(10_000))
    }

    @Test
    fun `直播下 OK 暂停与重试照旧`() {
        val pauseUi = TvPlaybackUi().apply { live = true }
        val pauseControls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, pauseUi, pauseControls))
        assertEquals(listOf("togglePause"), pauseControls.calls)

        val retryUi = TvPlaybackUi().apply { live = true }
        val retryControls = FakeControls(errorText = "流断了")
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, retryUi, retryControls))
        assertEquals(listOf("retry"), retryControls.calls)
    }

    @Test
    fun `直播下 UP 不唤出 MENU 唤出`() {
        val ui = TvPlaybackUi().apply { live = true }
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, controls))
        assertFalse(ui.controlsVisible)
        assertFalse(ui.focusBarRequested)
        assertTrue(controls.calls.isEmpty())
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MENU, ui, controls))
        assertTrue(ui.controlsVisible)
        assertTrue(ui.focusBarRequested)
    }

    @Test
    fun `直播下两次 DOWN 后标签行聚焦再按进面板但不进选集抽屉`() {
        // 直播无选集（episodesAvailable 恒 false）：两次 ↓ 后焦点送标签行落「原画」，再按 ↓ 进面板内容。
        val ui = TvPlaybackUi().apply { live = true }
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls()))
        assertFalse(ui.focusBarRequested)
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls()))
        assertTrue(ui.focusBarRequested)
        assertFalse(ui.drawerOpen)
        ui.focusBarRequested = false
        ui.barFocused = true
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls()))
        assertTrue(ui.panelOpen)
        assertEquals(com.dvplayer.ui.tv.TvPlaybackTab.ORIGINAL, ui.activeTab)
        assertFalse(ui.drawerOpen)
    }

    // ------------------------------------------------------------ 邻集纯函数

    private fun episode(id: String) =
        TvEpisode(id = id, title = id, image = null, current = false)

    @Test
    fun `邻集函数按列表顺序取下一集上一集`() {
        val list = listOf(episode("e1"), episode("e2"), episode("e3"))
        assertEquals("e3", neighborEpisodeId(list, "e2", 1))
        assertEquals("e1", neighborEpisodeId(list, "e2", -1))
    }

    @Test
    fun `邻集函数边界与缺参照给空`() {
        val list = listOf(episode("e1"), episode("e2"))
        // 首 / 尾边界、当前集不在列表、空列表、delta 0：都 null（忽略不报错）。
        assertNull(neighborEpisodeId(list, "e1", -1))
        assertNull(neighborEpisodeId(list, "e2", 1))
        assertNull(neighborEpisodeId(list, "nope", 1))
        assertNull(neighborEpisodeId(emptyList(), "e1", 1))
        assertNull(neighborEpisodeId(list, "e1", 0))
    }

    // ------------------------------------------------------------ 隐藏态残留焦点标志（防死状态守卫）

    /**
     * 回归（Bug 报告序列）：DOWN → DOWN（选集抽屉进剧集行）→ BACK（隐藏控制栏）
     * → 再按 ↓。BACK 走 closeControls 全清标志，隐藏态 ↓ 正常唤出控制条，无死
     * 状态；探针给 false（焦点已不在）也必须唤出——守卫不能挡正常路径。
     */
    @Test
    fun `报告序列 DOWN DOWN BACK 再按 DOWN 无死状态`() {
        val ui = TvPlaybackUi().apply { episodesAvailable = true }
        // ↓ #1：唤出进度控制条（未进标签行）；↓ #2：送焦点进标签行并展开选集抽屉。
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls()))
        assertTrue(ui.controlsVisible)
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls()))
        assertTrue(ui.focusBarRequested)
        ui.focusBarRequested = false
        ui.focusTag(TvPlaybackTab.EPISODES)
        assertTrue(ui.drawerOpen)
        // ↓ #3：焦点从标签行进剧集内容。
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls()))
        assertTrue(ui.panelContentFocused)
        assertTrue(ui.drawerOpen)
        // BACK：控制层可见 → 隐藏（Activity dispatcher 语义，等价 closeControls）。
        assertTrue(ui.controlsVisible)
        ui.closeControls()
        assertFalse(ui.controlsVisible)
        assertFalse(ui.drawerOpen)
        assertFalse(ui.panelContentFocused)
        // ↓ #3：隐藏态必须消费并唤出控制条（探针 false 也不留死状态）。
        val consumed = routeTvKey(
            down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls(),
            focusProbe = { false },
        )
        assertTrue("隐藏态 ↓ 必须消费唤出进度控制条", consumed)
        assertTrue(ui.controlsVisible)
        assertFalse(ui.focusBarRequested)
    }

    /**
     * 多季抽屉态同样序列：↓ 唤出 → 选集标签 → ↓ 进剧集行 → ↑ 回季胶囊行 →
     * BACK 隐藏 → 再按 ↓ 唤出。逐层焦点标志（panelOnSeasonsRequest 等）
     * 随 closeControls 全清，隐藏态 ↓ 无死状态。
     */
    @Test
    fun `多季抽屉序列 BACK 后再按 DOWN 无死状态`() {
        val ui = TvPlaybackUi().apply { episodesAvailable = true }
        // ↓ #1 唤出 → 焦点落选集标签（抽屉展开）。
        routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls())
        ui.focusBarRequested = false
        ui.focusTag(TvPlaybackTab.EPISODES)
        // ↓ #2 进剧集行。
        routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls())
        assertTrue(ui.panelContentFocused)
        // ↑ 回季胶囊行（多季语义：请求标记置位）。
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, FakeControls()))
        assertTrue(ui.panelOnSeasonsRequest)
        // BACK 隐藏：全清。
        ui.closeControls()
        assertFalse(ui.controlsVisible)
        assertFalse(ui.panelOnSeasonsRequest)
        // 再按 ↓（探针 false）：唤出，无死状态。
        assertTrue(
            routeTvKey(
                down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls(),
                focusProbe = { false },
            ),
        )
        assertTrue(ui.controlsVisible)
        assertFalse(ui.focusBarRequested)
    }

    /**
     * 残留场景（防御）：控制栏隐藏但焦点标志残留（隐藏过渡窗口没清干净）。
     * 探针 false（焦点已不在任何可见 view）：不透传，清残留并按隐藏态语义
     * 唤出控制条——这是「隐藏后 ↓ 无法唤起」死状态的堵法。
     */
    @Test
    fun `隐藏态残留标志 探针焦点不存在时清残留并唤出`() {
        val ui = TvPlaybackUi().apply {
            drawerOpen = true
            panelOpen = true
            panelFocused = true
            panelContentFocused = true
        }
        assertFalse(ui.controlsVisible)
        val controls = FakeControls()
        val consumed = routeTvKey(
            down, KeyEvent.KEYCODE_DPAD_DOWN, ui, controls,
            focusProbe = { false },
        )
        assertTrue("守卫触发后 ↓ 消费并唤出进度控制条", consumed)
        assertTrue(ui.controlsVisible)
        assertFalse(ui.focusBarRequested)
        assertFalse("残留抽屉标志应清掉", ui.drawerOpen)
        assertFalse("残留面板标志应清掉", ui.panelOpen)
        assertFalse(ui.panelContentFocused)
        assertTrue("唤出这一步不该碰会话", controls.calls.isEmpty())
    }

    /**
     * 残留场景：探针说焦点确实存在（如退场动画窗口内节点仍持焦点）或无探针
     * （旧口径）：透传分支照常放行进焦点系统，不清标志、不唤出。
     */
    @Test
    fun `隐藏态残留标志 探针焦点存在或无探针时照常透传`() {
        val ui = TvPlaybackUi().apply { drawerOpen = true }
        assertFalse(
            routeTvKey(
                down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls(),
                focusProbe = { true },
            ),
        )
        assertTrue(ui.drawerOpen)
        assertFalse(ui.controlsVisible)
        // 无探针（旧口径 / 单测默认）：照常透传。
        assertFalse(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls()))
        assertTrue(ui.drawerOpen)
    }

    /**
     * OK 与 ←→ 的同类守卫：隐藏态残留标志 + 探针焦点不存在时，OK 不透传
     * （按隐藏态：暂停 / 重试），←→ 不透传（按隐藏态：seek）；探针存在 /
     * 无探针时照常透传。
     */
    @Test
    fun `OK 与左右键隐藏态残留标志按隐藏态语义处理`() {
        // OK：残留抽屉标志 + 探针 false → 暂停（有会话无错）。
        val okUi = TvPlaybackUi().apply { drawerOpen = true }
        val controls = FakeControls()
        assertTrue(
            routeTvKey(
                down, KeyEvent.KEYCODE_DPAD_CENTER, okUi, controls,
                focusProbe = { false },
            ),
        )
        assertEquals(listOf("togglePause"), controls.calls)
        assertFalse("残留标志应清掉", okUi.drawerOpen)

        // ←→：残留标签行焦点 + 探针 false → 累计 seek（松开进窗口后得到 60s 目标）。
        val seekUi = TvPlaybackUi().apply { barFocused = true }
        val seekControls = FakeControls(positionMs = 50_000)
        val seek = TvSeekAccumulator(10_000L, 500L)
        assertTrue(
            routeDpadSeek(
                down, KeyEvent.KEYCODE_DPAD_RIGHT, seekUi, seekControls, seek, 0,
                focusProbe = { false },
            ),
        )
        assertTrue(seekControls.calls.isEmpty())
        assertEquals(60_000L, seek.targetMs)
        assertFalse(seekUi.barFocused)

        // 探针 true / 无探针：照常透传（旧口径不变）。
        val passUi = TvPlaybackUi().apply { drawerOpen = true }
        assertFalse(
            routeTvKey(
                down, KeyEvent.KEYCODE_DPAD_CENTER, passUi, FakeControls(),
                focusProbe = { true },
            ),
        )
        assertFalse(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_LEFT, passUi, FakeControls(), seek, 10))
    }

    /**
     * 守卫只在隐藏态介入：控制条可见时残留标志 + 探针 false 不透传也不清
     * （可见态过渡帧有待落的焦点请求，误介入会抢焦点；可见态的死状态由
     * ↑ 回标签行等既有语义兜底，不在本守卫范围）。
     */
    @Test
    fun `控制条可见时守卫不介入`() {
        val ui = TvPlaybackUi().apply {
            controlsVisible = true
            drawerOpen = true
            panelContentFocused = true
        }
        // ↓：透传（焦点系统处理），不清标志。
        assertFalse(
            routeTvKey(
                down, KeyEvent.KEYCODE_DPAD_DOWN, ui, FakeControls(),
                focusProbe = { false },
            ),
        )
        assertTrue(ui.drawerOpen)
        assertTrue(ui.panelContentFocused)
        // OK：透传。
        assertFalse(
            routeTvKey(
                down, KeyEvent.KEYCODE_DPAD_CENTER, ui, FakeControls(),
                focusProbe = { false },
            ),
        )
    }

    // ------------------------------------------------------------ 盘内菜单转发

    @Test
    fun `菜单显示且控制层隐藏时方向键与 OK 转发 discnav`() {
        val ui = TvPlaybackUi().apply { discMenuActive = true }
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, controls))
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, controls))
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_LEFT, ui, controls))
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_RIGHT, ui, controls))
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, controls))
        assertEquals(
            listOf("discNav:up", "discNav:down", "discNav:left", "discNav:right", "discNav:select"),
            controls.calls,
        )
        // 菜单转发不碰 seek / 暂停，也不唤出控制层。
        assertFalse(ui.controlsVisible)
    }

    @Test
    fun `菜单显示但控制层可见时方向键归焦点系统`() {
        // 用户 MENU 唤出了控制层（标题面板是直达标题的出口）：按键不再转发菜单，
        // 按控制层的既有语义走（标签行聚焦时进内容第一项）。
        val ui = TvPlaybackUi().apply {
            discMenuActive = true
            controlsVisible = true
            barFocused = true
            tagRowFocused = true
        }
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_DOWN, ui, controls))
        // 进内容后 OK 键放行进焦点系统（选值），不转发菜单。
        assertFalse(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, controls))
        assertTrue(controls.calls.isEmpty())
    }

    @Test
    fun `菜单显示时 MENU 照常唤出控制层`() {
        val ui = TvPlaybackUi().apply { discMenuActive = true }
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MENU, ui, FakeControls()))
        assertTrue(ui.controlsVisible)
        assertTrue(ui.focusBarRequested)
    }

    @Test
    fun `菜单显示时媒体键保持原语义`() {
        val ui = TvPlaybackUi().apply { discMenuActive = true }
        val controls = FakeControls()
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, ui, controls))
        assertEquals(listOf("togglePause"), controls.calls)
        // 停止键 = 退出播放，不被菜单截获。
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_MEDIA_STOP, ui, controls))
        assertEquals(listOf("togglePause", "stop"), controls.calls)
    }

    @Test
    fun `菜单隐藏时方向键照常累计 seek 不转发 discNav`() {
        val ui = TvPlaybackUi()
        val controls = FakeControls(positionMs = 60_000)
        val seek = TvSeekAccumulator(10_000L, 500L)
        assertTrue(routeDpadSeek(down, KeyEvent.KEYCODE_DPAD_RIGHT, ui, controls, seek, 0))
        assertTrue(controls.calls.isEmpty())
        routeDpadSeek(up, KeyEvent.KEYCODE_DPAD_RIGHT, ui, controls, seek, 50)
        assertEquals(70_000L, seek.commitIfExpired(550))
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, controls))
        assertEquals(listOf("togglePause"), controls.calls)
    }

    @Test
    fun `菜单标志在但会话缺失时不转发菜单`() {
        // 防御：discMenuActive 只会由会话翻起来，会话缺失说明状态残留。
        // 方向键按隐藏态原语义消费（↑ 非控制态什么都不做），不转发 discnav。
        val ui = TvPlaybackUi().apply { discMenuActive = true }
        assertTrue(routeTvKey(down, KeyEvent.KEYCODE_DPAD_UP, ui, null))
        // OK 在没有会话也没有重试入口时放行。
        assertFalse(routeTvKey(down, KeyEvent.KEYCODE_DPAD_CENTER, ui, null))
    }
}
