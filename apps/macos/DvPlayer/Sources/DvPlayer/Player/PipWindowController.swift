import AppKit

/// 画中画悬浮窗：无边框置顶黑窗，承载从主播放窗重挂过来的视频画布
/// （`MpvVideoView`），外加一层透明浮层（置顶 / 恢复到大窗 / 关闭按钮
/// + 任意处拖动）。
///
/// 为什么是「搬画布」而不是复制一份视频：mpv 的 render API 只允许一个
/// 渲染上下文（0.42 的 `mp_set_main_render_context` 强制），画面没法同时
/// 出现在两个窗口；只能把整块画布移进悬浮窗、关闭时移回主窗。重挂的
/// 可行性单独实验过：GL 上下文随视图走，换窗后渲染照常。
///
/// 窗口的开关 / 画布重挂由 `PlayerWindowController` 统一调度（openPip /
/// closePip），这里只管悬浮窗自己的形态：层级（置顶开关）、按钮、拖动、
/// 键盘（Esc / P 恢复到大窗）。
@MainActor
final class PipWindowController: NSWindowController, NSWindowDelegate {
    /// 用户要恢复到大窗（恢复按钮 / Esc / P）：调用方负责把视频画布重挂回
    /// 主窗口、主窗回前台，然后再 `closeWindow()`。先重挂再关窗，画布的
    /// close 观察者才会绑回主窗，不会被悬浮窗的 willClose 误触发
    /// shutdownRenderContext。
    var onRequestRestore: (() -> Void)?

    /// 用户要真正停止播放（关闭按钮）：调用方走主窗关闭同一会话
    /// （停播 + 进度回写），悬浮窗随会话收尾一起关，不留悬空窗。
    var onRequestStop: (() -> Void)?

    /// 置顶开关。每次打开默认置顶，不持久化。
    private(set) var isPinned = true

    /// 进度数据源 / 跳转出口：`PlayerWindowController` 开悬浮窗时接到 session。
    var progressProvider: (() -> (position: Double, duration: Double))?
    var onSeekRatio: ((Double) -> Void)?
    /// 暂停态 / 剧集态 / 标题数据源：进度推送同一节奏同步给浮层
    /// （字形、切集钮可见性、左上角标题）。
    var stateProvider: (() -> (paused: Bool, episodes: Bool, title: String))?
    /// 悬停控件行出口转发（浮层私有，外面经控制器接线）：
    /// 切集 / 播放暂停 / 快进快退。
    var onPrevEpisode: (() -> Void)? {
        get { overlay.onPrevEpisode }
        set { overlay.onPrevEpisode = newValue }
    }
    var onNextEpisode: (() -> Void)? {
        get { overlay.onNextEpisode }
        set { overlay.onNextEpisode = newValue }
    }
    var onTogglePause: (() -> Void)? {
        get { overlay.onTogglePause }
        set { overlay.onTogglePause = newValue }
    }
    var onSeekDelta: ((Double) -> Void)? {
        get { overlay.onSeekDelta }
        set { overlay.onSeekDelta = newValue }
    }

    /// 悬浮窗可见期间按半秒节奏把进度推给浮层（关窗时销毁）。
    private var progressTimer: Timer?

    private var keyMonitor: Any?
    private let overlay = PipOverlayView()

    init(visible: NSRect, videoAspect: Double) {
        let size = PipGeometry.size(visible: visible, videoAspect: videoAspect)
        let origin = PipGeometry.origin(visible: visible, size: size)
        let window = PipPanel(contentRect: NSRect(origin: origin, size: size),
                              styleMask: [.borderless],
                              backing: .buffered, defer: false)
        // 不透明方角：视频是 GL 画布，圆角要靠 layer mask 裁，GL 内容会绕过
        // mask 漏出直角，干脆方角（阴影还是有的）。
        window.isOpaque = true
        window.backgroundColor = .black
        window.hasShadow = true
        window.level = .floating
        window.isReleasedWhenClosed = false
        // 多屏 / Space 切换时悬浮窗跟着走，别留在别的桌面上。
        window.collectionBehavior = [.canJoinAllSpaces]
        super.init(window: window)
        window.delegate = self

        let content = NSView(frame: NSRect(origin: .zero, size: size))
        content.wantsLayer = true
        content.layer?.backgroundColor = NSColor.black.cgColor
        window.contentView = content

        // 浮层盖满全窗：按钮在右上角，其余地方按下即拖动窗口。
        // 视频画布之后用 `insertVideo(_:)` 插在浮层**下面**（index 0）。
        overlay.autoresizingMask = [.width, .height]
        overlay.frame = content.bounds
        overlay.onTogglePin = { [weak self] in self?.togglePin() }
        overlay.onRestore = { [weak self] in self?.onRequestRestore?() }
        overlay.onClose = { [weak self] in self?.onRequestStop?() }
        overlay.onSeekRatio = { [weak self] ratio in self?.onSeekRatio?(ratio) }
        content.addSubview(overlay)

        overlay.updateProgress(position: 0, duration: 0)
        progressTimer = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) {
            [weak self] _ in
            Task { @MainActor in self?.progressTick() }
        }

        installKeyMonitor()
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    /// 把视频画布挂进来（浮层之下）。调用方已负责 `removeFromSuperview()`。
    func insertVideo(_ video: NSView) {
        guard let content = window?.contentView else { return }
        video.frame = content.bounds
        video.autoresizingMask = [.width, .height]
        content.addSubview(video, positioned: .below, relativeTo: overlay)
    }

    /// 置顶开关：`.floating` 盖在所有普通窗口上；取消置顶落回普通层级。
    func togglePin() {
        guard let window else { return }
        isPinned.toggle()
        window.level = isPinned ? .floating : .normal
        if isPinned {
            window.orderFront(nil)
        }
        overlay.setPinned(isPinned)
        NSLog("[Play] pip pinned=\(isPinned) level=\(window.level.rawValue)")
    }

    /// 关窗。画布该先移回主窗还是跟着走，由调用方决定（见 onRequestRestore）。
    func closeWindow() {
        window?.close()
    }

    /// 悬停控件行按钮中心（屏幕坐标）：自检合成点击用。
    func overlayControlCenters() -> [String: NSPoint]? {
        guard let window else { return nil }
        return overlay.controlButtonScreenCenters(in: window)
    }

    /// 自检缝 / 兜底入口：转发浮层（合成输入不可达时进程内验按钮通道，
    /// 和 Windows 的 TapForShot 同一思路）。
    func tapButtonForShot(_ which: String) {
        overlay.tapForShot(which)
    }

    /// 自检兜底入口：直接走 mouseEntered 同一路显示悬停态（没有合成
    /// 输入权限的机器上 mouseMoved 进不来，悬停不触发）。
    func showHoverForShot() {
        overlay.showHoverForShot()
    }

    /// 浮层图钉 / 恢复 / 关闭按钮中心换算到屏幕坐标（左下原点）：自检合成点击用。
    /// 浮层铺满 contentView，无边框窗 contentView 与 frame 同原点。
    func overlayButtonScreenCenters() -> (pin: NSPoint, restore: NSPoint, close: NSPoint)? {
        guard let window else { return nil }
        func screen(_ center: NSPoint) -> NSPoint {
            NSPoint(x: window.frame.minX + center.x,
                    y: window.frame.minY + center.y)
        }
        return (screen(overlay.pinButtonCenterInWindow),
                screen(overlay.restoreButtonCenterInWindow),
                screen(overlay.closeButtonCenterInWindow))
    }

    private func installKeyMonitor() {
        keyMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            guard let self, event.window === self.window else { return event }
            switch event.keyCode {
                case 53: // esc：恢复到大窗（画布回主窗继续播）
                    self.onRequestRestore?()
                    return nil
                case 35: // p：和主窗同一键，再按一次收掉画中画
                    self.onRequestRestore?()
                    return nil
                default:
                    return event
            }
        }
    }

    /// 悬浮窗可见期间把进度推给浮层；窗口关了（isVisible = false）就停。
    private func progressTick() {
        guard let window, window.isVisible, let provider = progressProvider else { return }
        let (position, duration) = provider()
        overlay.updateProgress(position: position, duration: duration)
        if let state = stateProvider?() {
            overlay.setPaused(state.paused)
            overlay.setEpisodeControls(available: state.episodes)
            overlay.setTitle(state.title)
        }
    }

    // MARK: NSWindowDelegate

    func windowWillClose(_ notification: Notification) {
        progressTimer?.invalidate()
        progressTimer = nil
        if let keyMonitor {
            NSEvent.removeMonitor(keyMonitor)
            self.keyMonitor = nil
        }
    }
}

/// 无边框窗口默认不能成为 key；这里放开，用户点过悬浮窗之后
/// Esc / P 才能被它的键盘监视器接到（键盘焦点跟着点击走）。
private final class PipPanel: NSWindow {
    override var canBecomeKey: Bool { true }
    override var canBecomeMain: Bool { true }
}

/// 悬浮窗的透明浮层：盖满全窗接鼠标。
///
/// - 任意处 mouseDown → `performDrag`：和系统标题栏拖动同一条路径，
///   鼠标多快都不掉队。
/// - 右上角三个小按钮（置顶 / 恢复到大窗 / 关闭）自己吃掉鼠标事件，
///   和拖动不冲突。
/// - 按钮平时不显示：悬停淡入、移开淡出——悬浮窗常态是纯画面，按钮
///   只在需要时出现（功能一个不减：取消置顶 / 恢复 / 关闭 / 拖动都保留）。
final class PipOverlayView: NSView {
    var onTogglePin: (() -> Void)?
    /// 恢复到大窗：画布回主窗、主窗回前台，播放继续。
    var onRestore: (() -> Void)?
    /// 关闭：真正停止播放（会话级关闭，和主窗关闭同语义）。
    var onClose: (() -> Void)?
    /// 进度条跳转出口（ratio 0...1）：控制器接到 session.seek。
    var onSeekRatio: ((Double) -> Void)?
    /// 悬停控件行出口：切集 / 播放暂停 / 快进快退（±10 秒，主窗同口径）。
    var onPrevEpisode: (() -> Void)?
    var onNextEpisode: (() -> Void)?
    var onTogglePause: (() -> Void)?
    var onSeekDelta: ((Double) -> Void)?

    private let pinButton = NSButton()
    /// 恢复到大窗：Lucide 风格自绘钮（和悬停控件行同一套字形体系）。
    private let restoreButton = PipControlButton()
    private let closeButton = NSButton()

    /// 底部进度条（iina 口径）：跟按钮组一起悬停淡入，点 / 拖可跳转。
    private let progressStrip = PipProgressStrip()

    /// 左上角标题徽标：当前集标题（信息类、常显，无标题隐藏；不进悬停组）。
    private let titleBadge = NSView()
    private let titleLabel = NSTextField(labelWithString: "")

    /// 悬停控件行：左右切集（剧集态才显）+ 中央快进 / 暂停 / 快退。
    private let prevButton = PipControlButton()
    private let rewindButton = PipControlButton()
    private let playButton = PipControlButton()
    private let forwardButton = PipControlButton()
    private let nextButton = PipControlButton()
    /// 剧集态（playlist > 1）才有左右切集钮；电影 / 单片隐藏。
    private var episodeControlsAvailable = false

    /// 按钮组当前是否显示（悬停淡入 / 移开淡出的状态位）。
    private var buttonsShown = false

    /// 按钮尺寸与距右上角的边距。
    private static let buttonSize: CGFloat = 22
    private static let edgePadding: CGFloat = 6
    private static let buttonSpacing: CGFloat = 6
    /// 控件行按钮尺寸 / 间距：比角标钮大一档（主传输），中央三钮紧排。
    private static let controlSize: CGFloat = 26
    private static let controlSpacing: CGFloat = 8
    /// 淡入淡出时长：悬停 affordance，要快得跟手。
    private static let fadeDuration: TimeInterval = 0.16

    init() {
        super.init(frame: .zero)
        wantsLayer = true
        layer?.backgroundColor = .clear

        configure(pinButton, symbol: "pin.fill", tooltip: "取消置顶")
        pinButton.target = self
        pinButton.action = #selector(pinClicked)

        configure(closeButton, symbol: "xmark", tooltip: "关闭播放")
        closeButton.target = self
        closeButton.action = #selector(closeClicked)

        // 恢复到大窗字形：和 Windows 浮层共享同一组 Lucide 24 网格数据
        // （大窗描边 + 右下实心小窗 + 左上箭头），双端观感一致。
        restoreButton.setGlyph(stroke: [PipGlyphs.restoreFrame, PipGlyphs.restoreArrow],
                               fill: [PipGlyphs.restoreMini])
        restoreButton.onTap = { [weak self] in self?.onRestore?() }

        // 控件行字形：和手机播放页同一套 Lucide path（快退 / 快进环形箭头 + 10，
        // 主传输实心，切集竖条 + 三角；上一集水平镜像复用下一集字形）。
        prevButton.setGlyph(stroke: [], fill: [PipGlyphs.skipTri, roundRectPath(PipGlyphs.skipBarRoundRect)], mirrored: true)
        nextButton.setGlyph(stroke: [], fill: [PipGlyphs.skipTri, roundRectPath(PipGlyphs.skipBarRoundRect)])
        rewindButton.setGlyph(stroke: [PipGlyphs.rewindArc, PipGlyphs.rewindHead],
                              fill: [PipGlyphs.tenOne, PipGlyphs.tenZero])
        forwardButton.setGlyph(stroke: [PipGlyphs.forwardArc, PipGlyphs.forwardHead],
                               fill: [PipGlyphs.tenOne, PipGlyphs.tenZero])
        playButton.setPaused(false)
        prevButton.onTap = { [weak self] in self?.onPrevEpisode?() }
        nextButton.onTap = { [weak self] in self?.onNextEpisode?() }
        playButton.onTap = { [weak self] in self?.onTogglePause?() }
        rewindButton.onTap = { [weak self] in self?.onSeekDelta?(-10) }
        forwardButton.onTap = { [weak self] in self?.onSeekDelta?(10) }

        // 左上角标题徽标：当前集标题，信息类常显（不进悬停淡入组）。
        titleBadge.wantsLayer = true
        titleBadge.layer?.backgroundColor = NSColor.black.withAlphaComponent(0.45).cgColor
        titleBadge.layer?.cornerRadius = 6
        titleLabel.font = .systemFont(ofSize: 11, weight: .medium)
        titleLabel.textColor = .white
        titleLabel.lineBreakMode = .byTruncatingTail
        titleLabel.maximumNumberOfLines = 1
        titleBadge.addSubview(titleLabel)
        titleBadge.isHidden = true

        // 初始隐藏：悬停才淡入。alpha 0 的按钮仍会吃点击，所以隐藏
        // 用 isHidden（命中也一起关掉），淡入前先恢复。
        for view in [pinButton, restoreButton, closeButton, progressStrip,
                     prevButton, rewindButton, playButton, forwardButton, nextButton] {
            view.alphaValue = 0
            view.isHidden = true
        }

        addSubview(pinButton)
        addSubview(restoreButton)
        addSubview(closeButton)
        addSubview(progressStrip)
        addSubview(titleBadge)
        for view in [prevButton, rewindButton, playButton, forwardButton, nextButton] {
            addSubview(view)
        }
        progressStrip.onSeek = { [weak self] ratio in self?.onSeekRatio?(ratio) }
        positionButtons()
    }

    /// 24 网格圆角矩形转 path 串（切集竖条用；r=1 小圆角直接矩形近似）。
    private func roundRectPath(_ r: (x: CGFloat, y: CGFloat, w: CGFloat, h: CGFloat, r: CGFloat)) -> String {
        "M\(r.x) \(r.y)h\(r.w)v\(r.h)h\(-r.w)z"
    }

    required init?(coder: NSCoder) { fatalError("not used") }

    private func configure(_ button: NSButton, symbol: String, tooltip: String) {
        button.isBordered = false
        button.bezelStyle = .regularSquare
        button.imagePosition = .imageOnly
        button.image = NSImage(systemSymbolName: symbol, accessibilityDescription: tooltip)
        button.contentTintColor = .white
        button.wantsLayer = true
        button.layer?.backgroundColor = NSColor.black.withAlphaComponent(0.45).cgColor
        button.layer?.cornerRadius = Self.buttonSize / 2
        button.toolTip = tooltip
        // 钉在右上角：窗口缩放时左边距 / 下边距吸收变化。
        button.autoresizingMask = [.minXMargin, .minYMargin]
    }

    private func positionButtons() {
        let s = Self.buttonSize
        let p = Self.edgePadding
        let x = bounds.width - p - s
        let y = bounds.height - p - s
        closeButton.frame = NSRect(x: x, y: y, width: s, height: s)
        restoreButton.frame = NSRect(x: x - Self.buttonSpacing - s, y: y, width: s, height: s)
        pinButton.frame = NSRect(x: x - 2 * (Self.buttonSpacing + s), y: y, width: s, height: s)

        // 进度条钉底边：左右留边给时间标签，条身吃掉中间。
        let inset: CGFloat = 10
        progressStrip.frame = NSRect(x: inset, y: inset,
                                     width: max(1, bounds.width - inset * 2),
                                     height: 22)

        // 控件行：垂直居中（不挨进度条，别挡画面主体）；左右切集钮钉两端
        // （和进度条同边距），中央快进 / 暂停 / 快退三钮整组居中；
        // 电影态（无切集）只显中央。
        let cs = Self.controlSize
        let inner = Self.controlSpacing
        let rowY = (bounds.height - cs) / 2

        let middle = [rewindButton, playButton, forwardButton]
        let total = CGFloat(middle.count) * cs + CGFloat(middle.count - 1) * inner
        var cx = (bounds.width - total) / 2
        for view in middle {
            view.frame = NSRect(x: cx, y: rowY, width: cs, height: cs)
            cx += cs + inner
        }
        prevButton.frame = NSRect(x: inset, y: rowY, width: cs, height: cs)
        nextButton.frame = NSRect(x: bounds.width - inset - cs, y: rowY,
                                  width: cs, height: cs)

        // 左上角标题徽标：和角标钮同顶边；宽度随文本、不超窗宽 60%。
        let badgeH: CGFloat = 18
        let textW = min(titleLabel.frame.width + 12, bounds.width * 0.6)
        titleLabel.frame = NSRect(x: 6,
                                  y: (badgeH - titleLabel.frame.height) / 2,
                                  width: textW - 12,
                                  height: titleLabel.frame.height)
        titleBadge.frame = NSRect(x: Self.edgePadding,
                                  y: bounds.height - Self.edgePadding - badgeH,
                                  width: textW, height: badgeH)
    }

    /// 左上角标题：当前集标题（空 = 隐藏）。信息类常显，不随悬停淡入。
    func setTitle(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        titleBadge.isHidden = trimmed.isEmpty
        guard !trimmed.isEmpty, trimmed != titleLabel.stringValue else { return }
        titleLabel.stringValue = trimmed
        titleLabel.sizeToFit()
        positionButtons()
    }

    /// 剧集态开关：playlist > 1 才显左右切集钮（控制器开窗 / 进度推送时同步）。
    func setEpisodeControls(available: Bool) {
        guard available != episodeControlsAvailable else { return }
        episodeControlsAvailable = available
        positionButtons()
        refreshHoverVisibility()
    }

    /// 播放 / 暂停字形随状态切换（和主窗 PlayPauseGlyph 同语义）。
    func setPaused(_ paused: Bool) {
        playButton.setPaused(paused)
    }

    /// 控件行按钮中心（浮层坐标）：自检合成点击用。
    func controlButtonScreenCenters(in window: NSWindow) -> [String: NSPoint]? {
        guard window.contentView != nil else { return nil }
        func screen(_ center: NSPoint) -> NSPoint {
            NSPoint(x: window.frame.minX + center.x, y: window.frame.minY + center.y)
        }
        return [
            "prev": screen(NSPoint(x: prevButton.frame.midX, y: prevButton.frame.midY)),
            "rewind": screen(NSPoint(x: rewindButton.frame.midX, y: rewindButton.frame.midY)),
            "play": screen(NSPoint(x: playButton.frame.midX, y: playButton.frame.midY)),
            "forward": screen(NSPoint(x: forwardButton.frame.midX, y: forwardButton.frame.midY)),
            "next": screen(NSPoint(x: nextButton.frame.midX, y: nextButton.frame.midY)),
        ]
    }

    func setPinned(_ pinned: Bool) {
        pinButton.image = NSImage(systemSymbolName: pinned ? "pin.fill" : "pin",
                                  accessibilityDescription: "置顶")
        pinButton.toolTip = pinned ? "取消置顶" : "置顶"
    }

    /// 图钉按钮中心（浮层坐标，左下原点）：自检合成点击用，正常交互走
    /// NSButton 自己的命中。
    var pinButtonCenterInWindow: NSPoint {
        NSPoint(x: pinButton.frame.midX, y: pinButton.frame.midY)
    }

    /// 恢复到大窗按钮中心（浮层坐标，左下原点）：同上。
    var restoreButtonCenterInWindow: NSPoint {
        NSPoint(x: restoreButton.frame.midX, y: restoreButton.frame.midY)
    }

    /// 关闭按钮中心（浮层坐标，左下原点）：同上。
    var closeButtonCenterInWindow: NSPoint {
        NSPoint(x: closeButton.frame.midX, y: closeButton.frame.midY)
    }

    /// 自检缝：合成输入到不了按钮时（机器没给合成输入权限，CGEvent 静默
    /// 丢弃），直接走按钮同一入口验通道接线（和 Windows TapForShot 同一
    /// 思路）：控件行五个 + 角标三个。
    func tapForShot(_ which: String) {
        switch which {
            case "prev": prevButton.onTap?()
            case "rewind": rewindButton.onTap?()
            case "play": playButton.onTap?()
            case "forward": forwardButton.onTap?()
            case "next": nextButton.onTap?()
            case "pin": pinButton.performClick(nil)
            case "restore": restoreButton.onTap?()
            case "close": closeButton.performClick(nil)
            default: break
        }
    }

    /// 自检兜底入口：直接走 mouseEntered 同一路显示悬停态。
    func showHoverForShot() {
        setButtonsShown(true)
    }

    // MARK: 悬停淡入 / 淡出

    /// tracking area 的 rect 建时固定，不随视图伸缩；尺寸变了重算。
    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        for area in trackingAreas {
            removeTrackingArea(area)
        }
        // .activeAlways：App 不在前台也上报进出——悬浮窗通常不是 key，
        // 但按钮仍要对悬停有反应。
        addTrackingArea(NSTrackingArea(rect: bounds,
                                       options: [.mouseEnteredAndExited, .activeAlways],
                                       owner: self, userInfo: nil))
    }

    override func mouseEntered(with event: NSEvent) {
        setButtonsShown(true)
    }

    override func mouseExited(with event: NSEvent) {
        setButtonsShown(false)
    }

    private var hoverGroup: [NSView] {
        [pinButton, restoreButton, closeButton, progressStrip,
         prevButton, rewindButton, playButton, forwardButton, nextButton]
    }

    /// isHidden 统一重算：悬停显隐 × 剧集态可见性两个开关相与。
    private func refreshHoverVisibility() {
        for view in hoverGroup {
            let episodeOnly = view == prevButton || view == nextButton
            view.isHidden = !buttonsShown || (episodeOnly && !episodeControlsAvailable)
        }
    }

    private func setButtonsShown(_ shown: Bool) {
        guard shown != buttonsShown else { return }
        buttonsShown = shown
        if shown {
            refreshHoverVisibility()
        }
        NSAnimationContext.runAnimationGroup({ context in
            context.duration = Self.fadeDuration
            context.timingFunction = CAMediaTimingFunction(name: .easeInEaseOut)
            for view in self.hoverGroup {
                view.animator().alphaValue = shown ? 1 : 0
            }
        }, completionHandler: { [weak self] in
            // 淡出完才真隐藏：淡出途中还看得见、也还该能点。
            guard let self, !self.buttonsShown else { return }
            self.refreshHoverVisibility()
        })
    }

    /// 悬浮窗可见期间由控制器按半秒节奏推进度（iina 口径：已播 / 剩余）。
    func updateProgress(position: Double, duration: Double) {
        progressStrip.update(position: position, duration: duration)
    }

    override func mouseDown(with event: NSEvent) {
        window?.performDrag(with: event)
    }

    /// 窗口缩放 / 首次给尺寸时按钮重新钉回右上角（init 时 bounds 还是零，
    /// autoresizing 从负坐标起算不可靠，这里统一按当前 bounds 摆）。
    override func resizeSubviews(withOldSize oldSize: NSSize) {
        super.resizeSubviews(withOldSize: oldSize)
        positionButtons()
        updateTrackingAreas()
    }

    @objc private func pinClicked() {
        onTogglePin?()
    }

    @objc private func closeClicked() {
        onClose?()
    }
}

/// 悬浮窗底部的进度条：已播 / 条身 / 剩余（iina 口径），点或拖条身跳转。
/// 跟按钮组一起悬停淡入淡出（isHidden / alpha 由浮层统一管），不显示时
/// 不参与命中。自绘（一条圆角轨道 + 填充 + 两个等宽数字标签），不引控件。
final class PipProgressStrip: NSView {
    /// 点 / 拖条身跳转：ratio 0...1。
    var onSeek: ((Double) -> Void)?

    private var ratio: Double = 0
    private var timeText = ""
    private var remainingText = ""

    /// 翻过来摆：跟 Windows 浮层同一套左上原点口径。
    override var isFlipped: Bool { true }

    func update(position: Double, duration: Double) {
        guard duration > 0 else { return }
        ratio = min(max(position / duration, 0), 1)
        timeText = Self.clock(position)
        remainingText = "-" + Self.clock(max(duration - position, 0))
        needsDisplay = true
    }

    private static func clock(_ seconds: Double) -> String {
        let total = Int(seconds.rounded())
        return String(format: "%d:%02d", total / 60, total % 60)
    }

    /// 条身矩形：左右留 40 给时间标签。
    private var barRect: NSRect {
        let label = CGFloat(40)
        return NSRect(x: label, y: (bounds.height - 4) / 2,
                      width: max(1, bounds.width - label * 2), height: 4)
    }

    override func draw(_ dirtyRect: NSRect) {
        // 淡黑底：亮画面上白条要有点托底才看得清（和按钮的圆底同透明度）。
        NSColor.black.withAlphaComponent(0.35).setFill()
        NSBezierPath(roundedRect: bounds, xRadius: 8, yRadius: 8).fill()

        let bar = barRect.insetBy(dx: 0, dy: 0)
        NSColor.white.withAlphaComponent(0.25).setFill()
        NSBezierPath(roundedRect: bar, xRadius: 2, yRadius: 2).fill()
        let filled = NSRect(x: bar.minX, y: bar.minY,
                            width: bar.width * CGFloat(ratio), height: bar.height)
        if filled.width > 0 {
            NSColor.white.setFill()
            NSBezierPath(roundedRect: filled, xRadius: 2, yRadius: 2).fill()
        }

        let attrs: [NSAttributedString.Key: Any] = [
            .font: NSFont.monospacedDigitSystemFont(ofSize: 10, weight: .medium),
            .foregroundColor: NSColor.white.withAlphaComponent(0.9),
        ]
        let textY = (bounds.height - 12) / 2
        (timeText as NSString).draw(at: NSPoint(x: 10, y: textY), withAttributes: attrs)
        let remaining = remainingText as NSString
        let size = remaining.size(withAttributes: attrs)
        remaining.draw(at: NSPoint(x: bounds.maxX - size.width - 10, y: textY),
                       withAttributes: attrs)
    }

    override func mouseDown(with event: NSEvent) {
        seek(with: event)
    }

    override func mouseDragged(with event: NSEvent) {
        seek(with: event)
    }

    private func seek(with event: NSEvent) {
        let x = convert(event.locationInWindow, from: nil).x
        let bar = barRect
        let ratio = min(max((x - bar.minX) / bar.width, 0), 1)
        onSeek?(ratio)
    }
}
