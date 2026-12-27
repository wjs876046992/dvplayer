package com.dvplayer.app.tv

import android.view.KeyEvent
import com.dvplayer.ui.tv.TvEpisode
import com.dvplayer.ui.tv.TvPlaybackTab
import com.dvplayer.ui.tv.TvPlaybackUi

/**
 * 播放页键路由需要的会话操作。[TvPlaybackSession] 实现它；单测用假实现
 * 替换会话，钉住 [routeTvKey] 的判定（键语义变化必须先过这里的测试）。
 */
interface TvPlaybackControls {
    /** 当前错误文案；null = 没有错误。有错时 OK 键走重试。 */
    val errorText: String?

    /** 当前播放位置（毫秒），←→ 键 seek 用。 */
    val positionMs: Long

    fun togglePause()

    fun retry()

    fun seekTo(positionMs: Long)

    /** 物理停止键：停止并退出播放。会话释放内核；页面退出由 Activity 收尾。 */
    fun stop()

    /**
     * 盘内菜单导航：菜单显示且控制层隐藏时，方向键 / OK 由 [routeTvKey] 转发
     * 到这里（mpv `discnav`，HDMV 按钮导航）；非盘片源忽略不报错。
     */
    fun discNav(action: String)
}

/**
 * 播放页物理键路由的纯函数（自 [TvPlaybackActivity.handleTvKey] 提出，
 * 判定顺序保持一致）。返回 true = 该键被消费、不进默认分发链；false =
 * 放行进默认链（View 树 / Compose 焦点系统 / OnBackPressedDispatcher）。
 *
 * 键位语义（2026-12 改：标签行聚焦即展开；内容在标签行下方展开）：
 * - 初始控制层隐藏；按上不唤出、任意键也不唤出（controlsVisible 只由 ↓ / MENU 置真）；
 * - ↓：控制层没开时唤出底部标签行并把焦点送进第一颗标签（焦点回调自动展开对应
 *   内容）；焦点在标签行时再按 ↓ 进入面板内容第一项（选集抽屉 = 剧集行，
 *   [focusPanelContent]）；
 * - MENU：同 ↓（唤出标签行；标签行聚焦时进内容，内容区聚焦时重新落第一项）；
 * - OK：标签行聚焦时进当前标签内容第一项（与 ↓ 同向）；面板 / 抽屉里交给焦点
 *   系统（选值 / 换集）；非控制态播放 / 暂停（有错重试）；媒体库加载失败时触发
 *   重新 load；
 * - ↑：不唤出控制条、不隐藏控制条。面板内容里逐项上移（放行给焦点系统），
 *   焦点在第一项（[TvPlaybackUi.panelFirstItemFocused]）时才回标签行（内容保持
 *   展开）；多季抽屉剧集行 ↑ 先回季胶囊行（[focusDrawerSeasons]）、胶囊行回
 *   标签行；标签行聚焦时无操作（控制条继续显示）；
 *   标签行聚焦时无操作（控制条继续显示）；非控制态消费但不做任何事；
 * - BACK：不在这里消费（放行进默认链的 OnBackPressedDispatcher）；Activity 在
 *   控制条可见时先隐藏控制条，隐藏时双击 BACK 退出（第一下提示「再按一次退出」，
 *   窗口内第二下才停播退出，见 [com.dvplayer.ui.tv.TvBackExitGate]）；
 * - ←→：控制层焦点里交给焦点系统（标签行里移焦切标签、内容随之切换）；
 *   非控制态 seek ±10s，长按阶梯加速（[seekStepMs]）；直播直链禁用；
 *   暂停时仅自动唤出的进度条（焦点未进标签/面板/抽屉）也直接 seek，不送焦点展开菜单；
 * - 物理媒体键始终有效（不让位 UI 状态）：播放 / 暂停、停止（= 退出播放）、
 *   下一集 / 上一集（无选集忽略不报错）。快进 / 快退不在这里：它们要吃
 *   DOWN / repeat / UP 三类事件（所有 UP 进合并窗口、期满单次合并提交），
 *   单独走 [routeMediaSeekKey]；
 * - 原盘盘内菜单（[TvPlaybackUi.discMenuActive] 且控制层隐藏）：方向四向 + OK
 *   转发给 mpv 的 `discnav`（HDMV 按钮导航）；MENU 照常唤出控制层（标题面板
 *   是直达标题的出口），BACK / 媒体键保持原语义。
 *
 * 死状态防御守卫（[focusProbe]）：控制层隐藏但焦点标志残留（隐藏过渡窗口没清
 * 干净）时，OK / ↓ / ←→ 的「交给焦点系统」透传分支会把按键吞掉——焦点已不在
 * 任何可见节点上时按了等于没按，控制栏再也唤不出来。透传前用 [focusProbe] 校验
 * 焦点确实存在于可见 view：不存在则清掉残留标志，按对应键的隐藏态语义处理
 * （↓ 唤出控制条、OK 播放/暂停、←→ seek）。控制条可见时守卫不介入（过渡帧有
 * 待落的焦点请求，误介入会抢焦点）。
 *
 * [action] / [keyCode] 取 [KeyEvent] 的 ACTION_DOWN / KEYCODE_* 值；
 * [ui] 是键位分发和 Compose 共用的 UI 状态（[TvPlaybackUi]）。
 * [ui.live]（直播直链模式）时 ←→ 与快进 / 快退 seek 键禁用（直播无时长语义）。
 *
 * [holdMs] 是 ←/→ 本次按下的已持续时长（毫秒），阶梯步长的判定依据；
 * 0 = 单击。由调用方（Activity）用 KeyEvent.eventTime 计时。
 * [seekAllowed] 是本次事件是否允许触发 seek：长按重复事件由调用方节流
 * （见 [TvPlaybackActivity] 的重复间隔），单击恒为 true。
 * [focusProbe] 是透传守卫的焦点探针（见上「死状态防御守卫」）：返回焦点是否
 * 确实存在于可见 view；null = 无探针（旧口径，透传分支不守卫）。守卫只在
 * 「控制栏隐藏但焦点标志残留」时介入。
 * [paused] 是当前是否暂停：暂停时自动唤出的进度条在焦点未进菜单时按 ←→ 直接 seek，
 * 而不是补送标签行焦点（否则会弹出「原画」等标签面板）。
 */
internal fun routeTvKey(
    action: Int,
    keyCode: Int,
    ui: TvPlaybackUi,
    controls: TvPlaybackControls?,
    holdMs: Long = 0,
    seekAllowed: Boolean = true,
    focusProbe: (() -> Boolean)? = null,
    paused: Boolean = false,
): Boolean {
    if (action != KeyEvent.ACTION_DOWN) return false
    // 任何按键只重置已可见控制层的 4.5s 淡出计时，不再唤出控制层。
    ui.controlsTick++
    // 盘内菜单接管画面：菜单显示且控制层隐藏时，方向四向 + OK 转发给 mpv 的
    // discnav（HDMV 按钮导航），不进 seek / 暂停语义。MENU 照常唤出控制层
    // （标题面板是直达标题的出口）；BACK / 媒体键保持原语义；控制层可见时
    // 按键归焦点系统（菜单里的面板操作）。
    if (ui.discMenuActive && !ui.controlsVisible && controls != null) {
        val nav = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            KeyEvent.KEYCODE_DPAD_CENTER -> "select"
            else -> null
        }
        if (nav != null) {
            controls.discNav(nav)
            return true
        }
    }
    when (keyCode) {
        KeyEvent.KEYCODE_MENU -> {
            // MENU = 唤出底部标签行（同 ↓）；已可见且标签行聚焦 / 内容聚焦时进内容。
            if (!ui.controlsVisible) {
                ui.controlsVisible = true
                ui.focusBarRequested = true
                return true
            }
            if (ui.barFocused) {
                if (!ui.infoOpen) ui.focusPanelContent()
                return true
            }
            if (ui.panelFocused || ui.panelContentFocused) {
                ui.focusPanelContent()
                return true
            }
            ui.focusBarRequested = true
            return true
        }

        KeyEvent.KEYCODE_DPAD_CENTER -> {
            // 透传守卫（防死状态，同 ↓）：控制栏隐藏但焦点标志残留、且焦点已
            // 不确实存在时，不进内容也不透传——按隐藏态语义处理（暂停 / 重试）。
            if (!ui.controlsVisible &&
                (ui.barFocused || ui.drawerOpen || ui.panelOpen ||
                    ui.panelFocused || ui.panelContentFocused) &&
                focusProbe?.invoke() == false
            ) {
                ui.closeControls()
            }
            // 标签行聚焦：OK 进当前标签内容第一项（与 ↓ 同向，内容就在标签行下方）；
            // 信息标签没有内容，放行给焦点系统（点击 = 重聚焦空操作）。
            if (ui.barFocused && !ui.infoOpen) {
                ui.focusPanelContent()
                return true
            }
            // 控制层 / 面板 / 抽屉开着时 OK 交给焦点系统（选值 / 换集）。
            if (ui.drawerOpen || ui.panelOpen || ui.barFocused) {
                return false
            }
            if (controls == null) {
                // 媒体库加载失败时还没有会话：OK 触发重新 load（错误层文案
                // 写的是「按 OK 重试」）。没有重试入口就放行（旧行为）。
                val retry = ui.retryLoad ?: return false
                retry()
                return true
            }
            if (controls.errorText != null) controls.retry() else controls.togglePause()
            return true
        }

        KeyEvent.KEYCODE_DPAD_DOWN -> {
            // 透传守卫（防死状态）：控制栏隐藏但焦点标志残留（隐藏过渡窗口没清
            // 干净）时，下面的分支会把按键透传给焦点系统——焦点已不确实存在时
            // 透传 = 按键被吞、控制栏永远唤不出来。探针校验焦点确实存在于可见
            // view；不存在则清掉残留标志，落到隐藏态语义（唤出控制条）。控制条
            // 可见时不介入：过渡帧有待落的焦点请求，误介入会抢焦点。
            if (!ui.controlsVisible &&
                (ui.barFocused || ui.drawerOpen || ui.panelOpen ||
                    ui.panelFocused || ui.panelContentFocused) &&
                focusProbe?.invoke() == false
            ) {
                ui.closeControls()
            }
            // 标签行聚焦：↓ 进入当前标签的内容第一项（信息标签没有内容，吃掉不动）。
            if (ui.barFocused) {
                if (!ui.infoOpen) ui.focusPanelContent()
                return true
            }
            // 面板内容 / 抽屉里 ↓ 交给焦点系统（选项行 / 季胶囊 → 剧集行移焦）。
            if (ui.drawerOpen || ui.panelFocused || ui.panelContentFocused) return false
            if (ui.panelOpen) {
                // 面板可见但焦点不在任何处（过渡帧）：补送进当前标签内容。
                if (ui.activeTab == TvPlaybackTab.EPISODES && !ui.infoOpen) {
                    ui.focusPanelContent()
                    return true
                }
                return false
            }
            if (!ui.controlsVisible) {
                // 第一次 ↓：唤出底部标签行并聚焦第一颗标签（焦点回调自动展开内容）。
                ui.controlsVisible = true
                ui.focusBarRequested = true
                return true
            }
            // 控制条可见但焦点不在标签行：补一次送焦点。
            ui.focusBarRequested = true
            return true
        }

        KeyEvent.KEYCODE_DPAD_UP -> {
            // ↑ 不唤出控制条（非控制态什么都不做）；控制层开着时逐层收：
            // 多季抽屉剧集行 → 季胶囊行 → 标签行；普通面板内容逐项上移，
            // 首项再 ↑ 才回标签行（内容保持展开）。标签行上按 ↑ 无操作（不隐藏）。
            if (!ui.controlsVisible) return true
            if (ui.drawerOpen && ui.panelContentFocused && !ui.drawerOnSeasons) {
                ui.focusDrawerSeasons()
                return true
            }
            // 面板内容非首项：放行进焦点系统，让它把焦点移到上一项（与 ↓ 对称）。
            if (ui.drawerOpen.not() && ui.panelContentFocused && ui.panelFocused &&
                !ui.panelFirstItemFocused
            ) {
                return false
            }
            if (ui.panelFocused || ui.panelContentFocused || (ui.panelOpen && !ui.barFocused)) {
                ui.focusTabRow()
            }
            // 标签行自身上按 ↑：不隐藏、不改变焦点。
            return true
        }

        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
            // 控制层 / 面板 / 抽屉开着且焦点在里面：交给焦点系统移焦 / 切标签。
            if (ui.drawerOpen || ui.panelOpen || ui.barFocused) {
                // 透传守卫（防死状态，同 ↓）：控制栏隐藏但标志残留、且焦点已不
                // 确实存在时不透传——按隐藏态语义处理（seek）。
                if (!ui.controlsVisible && focusProbe?.invoke() == false) {
                    ui.closeControls()
                } else {
                    return false
                }
            }
            // 控制条可见但焦点不在任何处（刚唤出 / 回控制条的过渡帧）：非暂停态补送焦点，别当 seek；
            // 暂停态由暂停自动唤出的进度条，←→ 应直接快退/快进，不送焦点去展开标签菜单。
            if (ui.controlsVisible && !paused) {
                ui.focusBarRequested = true
                return true
            }
            if (controls == null) return false
            // 直播直链没有时长语义：seek 键吃掉不做任何事。
            if (ui.live) return true
            // 长按重复的节流窗内：消费但不 seek（阶梯时长照 holdMs 算）。
            if (!seekAllowed) return true
            val step = seekStepMs(holdMs)
            val delta = if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -step else step
            val target = (controls.positionMs + delta).coerceAtLeast(0)
            controls.seekTo(target)
            ui.showSeekHint(if (delta < 0) "快退 ${step / 1000}s" else "快进 ${step / 1000}s")
            return true
        }

        // ---- 物理媒体键：始终有效（主流承诺），不让位抽屉 / 面板 / 条焦点 ----

        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
            // 与 OK 同义：有错重试，否则切暂停。会话缺失（还在加载 / 加载失败）
            // 时有加载重试入口就走重试，否则只消费。
            if (controls != null) {
                if (controls.errorText != null) controls.retry() else controls.togglePause()
            } else {
                ui.retryLoad?.invoke()
            }
            return true
        }

        KeyEvent.KEYCODE_MEDIA_STOP -> {
            // 停止 = 退出播放（同 BACK 语义）：会话释放内核；页面退出由
            // Activity 在消费后收尾（纯函数够不到 finish）。
            controls?.stop()
            return true
        }

        KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
            // 下一集 / 上一集：有选集时生效（换邻集），无则忽略不报错。
            // 入口由 Compose 层注册（读最新选集列表 / 当前集 / 播放回调），
            // null = 当前条目没有选集。
            val delta = if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) 1 else -1
            ui.playNeighborEpisode?.invoke(delta)
            return true
        }
    }
    return false
}

/**
 * 快进 / 快退键的按住累计状态机（一个播放页一份，[TvPlaybackActivity] 持有）。
 *
 * 遥控器媒体键的口径是「所有 UP 进合并窗口、期满单次合并提交」：
 * - 首次按下（DOWN，repeatCount=0）记基准位并计一步，只出提示不 seek；
 * - 系统重复（DOWN，repeatCount>0）每事件累计 ±一步；
 * - 松开（UP）不立即 seek——进入合并窗口（[mergeWindowMs]），窗口期满合并
 *   执行一次 seek；窗口内新按下取消待提交、在未落地目标上继续累计。单击与
 *   连续点按 / 拆对按住因此统一为「按键动作期间不 seek、停按后单次跳转」，
 *   单击也付出窗口延迟（产品定案：优先保证按键动作期间不出现缓冲）；
 * - 待提交窗口内又收到 repeat：视为按住仍在继续（漏发 UP / 拆对），恢复累计
 *   并取消本次待提交——真实按住期间的假 UP 不会造成中途 seek。
 *
 * 合并窗口取 [mergeWindowMs]（默认 1000ms）要同时覆盖两类真实间隔：盒子把
 * 长按拆成多对 DOWN/UP 的对间隔、人手连续点按的按间隔。窗口不能比簇内最大
 * 间隔短——否则簇内会期满提交，缓冲又出现在按键动作中间；间隔超过它视为
 * 停按，下一次按下起全新累计。
 *
 * 基准位取 max(当前播放位置, 上次提交目标)：上一次 seek 还在路上（引擎位置没
 * 更新）时再按，以未落地的目标做 floor，不会跳回旧位置倒走。[reset] 在换会话
 * （[TvPlaybackActivity] 的 onSession）与其它 seek 入口（onSeek，将来接进度
 * 条等控件时用）调用，清掉按下态、待提交窗口与 floor。←/→ 键的 seek 不经本
 * 状态机：媒体键提交后留下的 floor 若未清，下次媒体键按下的基准仍取两者较
 * 大值——已知小边界（只在媒体键 seek 后紧接着 ←/→ seek 再按媒体键时出现，影响
 * 是跳转基准略靠前一步）。
 *
 * 漏 UP 防御：按下态期间又收到 repeatCount=0 的 DOWN（真遥控器漏 UP / 焦点切
 * 换等），同方向不重置步数、在未落地目标上继续累计；换方向的 DOWN 视为意图
 * 改变，丢弃旧未落地目标、从基准重新起算。
 *
 * 纯状态机：不碰会话 / UI，seek 与提示由调用方（[routeMediaSeekKey] 与 Activity
 * 的窗口期满回调）执行；时间由调用方以单调时钟传入，单测可以钉住窗口语义。
 */
internal class TvSeekAccumulator(val stepMs: Long, val mergeWindowMs: Long) {
    /** 是否正在按住（收到首次 DOWN、还没 UP）。 */
    var pressing: Boolean = false
        private set

    /** 当前按住方向：+1 快进 / -1 快退；0 = 没在按。 */
    var direction: Int = 0
        private set

    /** 本次累计的步数（含首次按下的那一步）；没有累计时为 0。 */
    var steps: Int = 0
        private set

    /** 累计到的目标位置（ms）；没有累计时为 -1。窗口期内保留供继续累计。 */
    var targetMs: Long = -1L
        private set

    /** 松开后窗口内待提交的目标（ms）；-1 = 没有待提交。 */
    var pendingTargetMs: Long = -1L
        private set

    /** 待提交目标的窗口期满时刻（ms）；-1 = 没有窗口。 */
    var pendingDeadlineMs: Long = -1L
        private set

    /** 上次提交的 seek 目标（ms）；-1 = 没有。下次按下的 floor（见类注释）。 */
    private var lastCommittedMs: Long = -1L

    /**
     * 按下：计一步并返回累计目标，调用方只展示提示、不 seek。
     * - 同方向且已有未落地累计（按住中漏 UP 又收到 DOWN / 窗口内新点按）：
     *   在未落地目标上继续累计，不重置步数；
     * - 其余（没有累计 / 换方向）：基准 = max(播放位置, 上次提交目标) 计一步，
     *   换方向时旧的未落地目标作废。
     */
    fun press(direction: Int, positionMs: Long): Long {
        val hadPending = pendingTargetMs >= 0
        pendingTargetMs = -1L
        pendingDeadlineMs = -1L
        if ((pressing || hadPending) && direction == this.direction) {
            steps += 1
            targetMs = (targetMs + direction * stepMs).coerceAtLeast(0)
            pressing = true
            return targetMs
        }
        this.direction = direction
        pressing = true
        steps = 1
        val base = maxOf(positionMs, lastCommittedMs)
        targetMs = (base + direction * stepMs).coerceAtLeast(0)
        return targetMs
    }

    /**
     * 系统重复：再累计一步；返回新目标。没在按时：若待提交窗口还在，视为
     * 按住仍在继续（漏发 UP / 拆对），恢复累计并取消待提交；彻底没有按下态
     * 才原样返回（不累计）。
     */
    fun repeat(): Long {
        if (pressing) {
            steps += 1
            targetMs = (targetMs + direction * stepMs).coerceAtLeast(0)
            return targetMs
        }
        if (pendingTargetMs >= 0) {
            // 漏 UP 防御（窗口期变体）：UP 之后还有 repeat = 键其实没松开。
            pendingTargetMs = -1L
            pendingDeadlineMs = -1L
            pressing = true
        }
        return targetMs
    }

    /**
     * 松开：进入待提交窗口（目标 = 当前累计目标，期满时刻 = nowMs +
     * [mergeWindowMs]），返回 true；没在按时返回 false（调用方放行）。
     * 所有 UP 一律进窗口（单击也付出窗口延迟，产品定案：优先保证按键动作
     * 期间不出现缓冲）。不清方向 / 步数 / 目标：窗口内新按下在它们之上
     * 继续累计。
     */
    fun release(nowMs: Long): Boolean {
        if (!pressing) return false
        pressing = false
        pendingTargetMs = targetMs
        pendingDeadlineMs = nowMs + mergeWindowMs
        return true
    }

    /**
     * 窗口期满提交：有待提交且窗口已期满时返回提交目标并清掉窗口（floor 落为
     * 该目标）；否则返回 null（没有待提交 / 窗口还没满）。由调用方的窗口定时
     * 回调调用。
     */
    fun commitIfExpired(nowMs: Long): Long? {
        val pending = pendingTargetMs
        if (pending < 0 || nowMs < pendingDeadlineMs) return null
        pendingTargetMs = -1L
        pendingDeadlineMs = -1L
        pressing = false
        direction = 0
        steps = 0
        targetMs = -1L
        lastCommittedMs = pending
        return pending
    }

    /** 重置：换会话 / 其它 seek 入口调用，按下态、待提交窗口与 floor 一起清。 */
    fun reset() {
        pressing = false
        direction = 0
        steps = 0
        targetMs = -1L
        pendingTargetMs = -1L
        pendingDeadlineMs = -1L
        lastCommittedMs = -1L
    }
}

/**
 * 物理快进 / 快退键的路由（[routeTvKey] 之外单独一条路：这两个键要吃
 * ACTION_DOWN / repeat / ACTION_UP 三类事件，而 [routeTvKey] 只管 ACTION_DOWN）。
 * 返回 true = 消费；false = 不是这两个键，放给 [routeTvKey] / 默认链。
 *
 * 键位语义（2026-12-27 改：所有 UP 进合并窗口、期满单次合并提交——单击也
 * 付出窗口延迟，产品定案优先保证按键动作期间不出现缓冲；再旧一版是单击
 * 立即提交分派，更旧一版窗口 500ms 覆盖不了拆对 / 慢速点按的真实间隔）：
 * - 首次 DOWN：基准 = max(播放位置, 上次提交目标)，计一步，提示累计预览，
 *   不 seek（[TvSeekAccumulator.press]）；
 * - 重复 DOWN：每事件累计 ±一步，刷提示，不 seek；提交后的迟到 repeat
 *   （无按下态也无待提交）空操作、不刷提示；
 * - UP：进入合并窗口，不立即 seek——窗口期满由调用方排定的定时回调单次合并
 *   seek（[TvSeekAccumulator.commitIfExpired] + seek）；窗口内新按下取消待
 *   提交、继续累计（连续点按 / 拆对合并成停按后单次 seek）。无按下的 UP
 *   放行（没东西可做）；
 * - 待提交窗口内的 repeat：按住仍在继续（漏发 UP / 拆对），恢复累计并取消
 *   待提交（[TvSeekAccumulator.repeat]）；
 * - 直播直链：无时长语义，三类事件都吃掉、不累计不 seek（同旧口径）；
 * - 无会话（还在加载 / 加载失败）：吃掉不累计（没有可 seek 的会话）。
 *
 * [nowMs] 是本次事件的单调时钟时刻（ms），窗口起点 / 期满判定都用它；调用方
 * （[TvPlaybackActivity]）与窗口定时回调用同一个时钟。
 *
 * 与 ←/→ 阶梯 seek 的分工：←/→ 是「按住加速」语义（每次放行都立刻 seek，
 * 阶梯 10/30/60s），留在 [routeTvKey]；媒体键是「所有 UP 进合并窗口、期满
 * 单次合并提交」语义，走这里。两个入口共用 [TvPlaybackControls.seekTo]；
 * 换会话与 onSeek 入口 Activity 会 [TvSeekAccumulator.reset]，避免累计残留
 * （←/→ 的边界见 [TvSeekAccumulator] 类注释）。
 */
internal fun routeMediaSeekKey(
    action: Int,
    keyCode: Int,
    repeatCount: Int,
    ui: TvPlaybackUi,
    controls: TvPlaybackControls?,
    seek: TvSeekAccumulator,
    nowMs: Long,
): Boolean {
    val direction = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> 1
        KeyEvent.KEYCODE_MEDIA_REWIND -> -1
        else -> return false
    }
    // 与其它按键同口径：只刷新已可见控制层的淡出计时，不唤出控制层。
    if (action == KeyEvent.ACTION_DOWN) ui.controlsTick++
    // 直播直链没有时长语义：吃掉不累计不 seek。
    if (ui.live) return true
    // 无会话（还在加载 / 加载失败）：吃掉；按下态不该存在，顺手清干净。
    if (controls == null) {
        if (action == KeyEvent.ACTION_UP) seek.reset()
        return true
    }
    when (action) {
        KeyEvent.ACTION_DOWN -> {
            if (repeatCount == 0) {
                seek.press(direction, controls.positionMs)
                ui.showSeekHint(mediaSeekHint(direction, seek.steps, seek.stepMs))
            } else {
                // 重复事件：累计一步刷提示；没有按下态也没有待提交（提交后
                // 的迟到 repeat）时空操作，也不刷提示——避免「快进 0s」。
                val active = seek.pressing || seek.pendingTargetMs >= 0
                seek.repeat()
                if (active) ui.showSeekHint(mediaSeekHint(direction, seek.steps, seek.stepMs))
            }
        }

        KeyEvent.ACTION_UP -> {
            // 松开进合并窗口：窗口期满单次合并 seek、窗口内新按下继续累计
            // （连续点按 / 拆对合并成停按后单次 seek）。无按下的 UP（按下态
            // 被 reset 清掉 / 事件异常）：没东西可做，放行。
            if (!seek.release(nowMs)) return false
            ui.showSeekHint(mediaSeekHint(direction, seek.steps, seek.stepMs))
        }
    }
    return true
}

/** 快进 / 快退累计提示：「快进 30s」「快退 10s」（按住时随累计刷新）。 */
private fun mediaSeekHint(direction: Int, steps: Int, stepMs: Long): String {
    val label = if (direction >= 0) "快进" else "快退"
    return "$label ${steps * stepMs / 1000}s"
}

/**
 * ←/→ 长按阶梯步长：单击 / 短按 10s，中按（≥0.6s）30s，长按（≥1.5s）60s。
 * 持续时长按 KeyEvent.eventTime 由调用方计时；重复事件由调用方节流
 * （间隔 ≥ [TvPlaybackActivity] 的 SEEK_REPEAT_MIN_GAP_MS），阶梯不会被
 * 高频重复淹掉。松开后下一次按下从 10s 重新起算。
 */
internal fun seekStepMs(holdMs: Long): Long = when {
    holdMs < 600 -> 10_000L
    holdMs < 1_500 -> 30_000L
    else -> 60_000L
}

/**
 * 播完自动连播的下一集 id：当前集之后的邻集（当前季列表顺序）；最后一集 /
 * 当前集不在列表 / id 为空 = null（停住不切）。与物理下一集键同口径（[neighborEpisodeId]
 * 的 +1），但不跨季。
 */
internal fun autoNextEpisodeId(episodes: List<TvEpisode>): String? {
    val index = episodes.indexOfFirst { it.current }
    if (index < 0) return null
    return episodes.getOrNull(index + 1)?.id?.takeIf { it.isNotBlank() }
}

/**
 * 下一集 / 上一集键的邻集 id（delta = ±1）。没有选集 / 当前集不在列表里 /
 * 已到边界 = null（忽略不报错）。列表是当前已加载季的集列表（按集号排序），
 * 与选集抽屉同口径；不跨季换集。
 */
internal fun neighborEpisodeId(
    episodes: List<TvEpisode>,
    currentId: String,
    delta: Int,
): String? {
    if (episodes.isEmpty() || delta == 0) return null
    val index = episodes.indexOfFirst { it.id == currentId }
    if (index < 0) return null
    return episodes.getOrNull(index + delta)?.id
}
