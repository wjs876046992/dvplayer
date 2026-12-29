import AppKit
import SwiftUI

/// 整窗弹层（隐私 / 服务器表单 / 类型选择 / 自定义源 / 确认 / 更新提示）改挂
/// **独立无框子窗口**呈现，一个活动弹层一个窗口。
///
/// 为什么不再用主窗口 `.overlay`：macOS 26 上整窗弹层从主窗口 hosting 树移除后，
/// NSHostingView 的 hit-test / 事件路由层级不重置，后续真鼠标点击会被「幻影弹层」
/// 吞掉，直到窗口 key 状态变化才恢复（AskKey#299 同一类问题：其实测数据显示独立
/// sheet / 窗口的关闭反而会把主窗口 hit-test 重置回正常）。独立窗口下主窗口树
/// 根本不经历弹层的加入 / 移除；关闭即销毁子窗口并把 key 交回主窗口，路由随之
/// 重置。架构也与 Windows 端「对话框是独立窗口」一致。
struct OverlayWindowHost: View {
    /// ShellView 直接把 HeroAmbientState 实例传进来：`.overlay` 挂载点上
    /// 读 @EnvironmentObject 拿不到它（环境里缺这个对象会直接 trap），
    /// 传实例则绕开环境查找。
    let hero: HeroAmbientState
    @EnvironmentObject private var state: AppState
    @State private var manager = OverlayWindowManager()

    var body: some View {
        // 环境对象只能在 body 求值期读取：onChange / onAppear / 转场闭包里
        // 再读 @EnvironmentObject 会因脱离 body 上下文而 trap。这里在 body 里
        // 把引用取成本地变量供闭包捕获。
        let st = state
        let hb = hero
        let m = manager
        return WindowConfigurator { window in
            m.bind(state: st, hero: hb)
            m.attach(main: window)
        }
        .frame(width: 0, height: 0)
        .onAppear {
            m.bind(state: st, hero: hb)
            m.sync()
        }
        .onChange(of: state.privateOverlay) { _ in m.sync() }
        .onChange(of: state.serverForm?.id) { _ in m.sync() }
        .onChange(of: state.addPickerOpen) { _ in m.sync() }
        .onChange(of: state.customSheet?.id) { _ in m.sync() }
        .onChange(of: state.confirm?.id) { _ in m.sync() }
        .onChange(of: state.updatePrompt?.version) { _ in m.sync() }
    }
}

/// 抓住所在 NSWindow（零尺寸视图，不占布局）。
private struct WindowConfigurator: NSViewRepresentable {
    let configure: (NSWindow) -> Void

    func makeNSView(context: Context) -> NSView {
        let view = NSView()
        DispatchQueue.main.async {
            if let window = view.window { configure(window) }
        }
        return view
    }

    func updateNSView(_ nsView: NSView, context: Context) {}
}

/// 无框弹层子窗口：默认 borderless 窗口 `canBecomeKey == false`，
/// `makeKey` 无效 → 叠放顺序与 key 归属都不稳（弹层会被主窗口盖住、
/// 密码框收不到键盘）。子类放开 key / main，保证弹层是真正的活动窗口。
private final class OverlayKeyWindow: NSWindow {
    override var canBecomeKey: Bool { true }
    override var canBecomeMain: Bool { true }
}

/// 管理弹层子窗口的生命周期：按活动状态建 / 销窗口、跟随主窗口移动缩放、
/// 维持叠放顺序、关闭后把 key 交回主窗口。
///
/// 隐含契约（改动前必读）：**一窗一形态，切换必经 nil**——每个 key 同时
/// 最多一个窗口；content(for:) 只认「活动/不活动」，形态间切换（如
/// 添加弹框→隐私列表）不复用窗口、不换皮，必经「旧 content 变 nil →
/// windows[key] 销毁 → 新 content 非 nil → makeWindow 新建」全程。
/// 因此 sync 只需按有/无两态对账 windows 字典，销毁路径唯一
/// （`windows[key] = nil; existing.close()`），不存在同 key 双窗口并存、
/// 旧窗口残留或误清新窗的中间态。
@MainActor
final class OverlayWindowManager {
    /// 叠放顺序与原先 ShellView 里 `.overlay` 的挂载顺序一致，越靠后越在上。
    private static let order = ["customSheet", "serverForm", "private",
                                "confirm", "addPicker", "updatePrompt"]

    private weak var main: NSWindow?
    private weak var state: AppState?
    private weak var hero: HeroAmbientState?
    private var windows: [String: NSWindow] = [:]
    private var tokens: [NSObjectProtocol] = []

    func bind(state: AppState, hero: HeroAmbientState) {
        self.state = state
        self.hero = hero
    }

    func attach(main: NSWindow) {
        guard self.main !== main else { return }
        self.main = main
        let nc = NotificationCenter.default
        for name in [NSWindow.didMoveNotification, NSWindow.didResizeNotification,
                     NSWindow.didEnterFullScreenNotification,
                     NSWindow.didExitFullScreenNotification] {
            tokens.append(nc.addObserver(forName: name, object: main, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.resyncFrames() }
            })
        }
        // 窗口就绪时可能已有活动弹层（如启动即开添加弹框），补一次同步。
        sync()
    }

    func sync() {
        guard let main, let state, let hero else { return }

        for key in Self.order {
            let content = content(for: key, state: state, hero: hero)
            if let content {
                if let existing = windows[key] {
                    // 已在显示：主窗口尺寸变化时由 resyncFrames 跟进，这里只保证在上。
                    existing.orderFront(nil)
                } else {
                    windows[key] = makeWindow(content: content, main: main)
                }
            } else if let existing = windows[key] {
                windows[key] = nil
                existing.orderOut(nil)
                existing.close()
            }
        }

        // 叠放顺序：按 order 依次 orderFront，靠后的自然在上。
        for key in Self.order {
            windows[key]?.orderFront(nil)
        }

        // key 归属：还有弹层就把 key 交给最上面的弹层（orderFrontRegardless
        // 保证即便刚被主窗口盖住也立刻回到最前）；全关了交回主窗口
        // （顺带重置主窗口的 hit-test / 事件路由）。
        if let topKey = Self.order.reversed().first(where: { windows[$0] != nil }),
           let top = windows[topKey] {
            top.orderFrontRegardless()
            top.makeKey()
            // 弹层开着时主窗口整体忽略鼠标：子窗口虽然能消费点击，但
            // 透明窗口压不住下层的 tracking area，背景卡片的 hover 态
            // 仍会触发（Owner 实测隐私弹层开着时背景源卡亮编辑/删除钮）。
            // ignoresMouseEvents 让 hover / 点击全部只走弹层，背景锁死。
            main.ignoresMouseEvents = true
        } else {
            main.ignoresMouseEvents = false
            main.makeKeyAndOrderFront(nil)
        }
    }

    private func resyncFrames() {
        guard let main else { return }
        for window in windows.values {
            window.setFrame(main.frame, display: true)
        }
    }

    private func makeWindow(content: AnyView, main: NSWindow) -> NSWindow {
        let window = OverlayKeyWindow(contentRect: main.frame, styleMask: [.borderless],
                                      backing: .buffered, defer: false)
        window.isOpaque = false
        window.backgroundColor = .clear
        window.hasShadow = false
        window.level = main.level
        window.isReleasedWhenClosed = false
        let host = NSHostingView(rootView: content)
        host.alphaValue = 0
        // 主窗口四角是系统圆角（实测 ≈10pt），遮罩是直角方窗会探出圆角外
        // 一圈脏角。把弹层内容裁成同半径圆角，轮廓与主窗口对齐。
        host.wantsLayer = true
        host.layer?.cornerRadius = 10
        host.layer?.masksToBounds = true
        window.contentView = host
        // 父子窗口关系：窗口服务器保证子窗口恒在主窗口之上，且主窗口隐藏 /
        // 最小化时子窗口跟随。不依赖 orderFront 竞态——长按抬起补全主窗口
        // 点击序列时 AppKit 会把主窗口提回最前，纯 orderFront 会输掉这个竞态。
        main.addChildWindow(window, ordered: .above)
        window.makeKeyAndOrderFront(nil)
        normalizeScrollers(in: host)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { [weak self, weak host] in
            if let host { self?.normalizeScrollers(in: host) }
        }
        NSAnimationContext.runAnimationGroup { context in
            context.duration = 0.16
            host.animator().alphaValue = 1
        }
        return window
    }

    /// 弹层子窗口里的 ScrollView 会被 AppKit 画成旧式粗滚动条（带轨道），
    /// 和主窗口的细浮层滚动条不一致。统一强制 overlay 样式。
    private func normalizeScrollers(in view: NSView) {
        if let scrollView = view as? NSScrollView {
            scrollView.scrollerStyle = .overlay
        }
        for sub in view.subviews {
            normalizeScrollers(in: sub)
        }
    }

    /// 与 ShellView 原 `.overlay` 块一一对应的弹层内容；非活动返回 nil。
    private func content(for key: String, state: AppState,
                         hero: HeroAmbientState) -> AnyView? {
        switch key {
        case "customSheet":
            guard let request = state.customSheet else { return nil }
            return AnyView(
                Group {
                    if let config = request.config {
                        CustomSourceManageSheet(config: config) {
                            state.customSheet = nil
                        }
                    } else {
                        CustomSourceImportSheet {
                            state.customSheet = nil
                        }
                    }
                }
                .environmentObject(state)
                .environmentObject(hero)
            )
        case "serverForm":
            guard let request = state.serverForm else { return nil }
            return AnyView(
                ServerFormSheet(request: request) { state.serverForm = nil }
                    .environmentObject(state)
                    .environmentObject(hero)
            )
        case "private":
            // 列表 / 密码 / 管理三卡共用一个弹层窗口，靠 state.privateOverlay 判活；
            // 不常挂透明窗口盖在主窗上吃点击。
            guard state.privateOverlay != nil else { return nil }
            return AnyView(
                PrivateSourceOverlays()
                    .environmentObject(state)
                    .environmentObject(hero)
            )
        case "confirm":
            guard let request = state.confirm else { return nil }
            return AnyView(
                ConfirmDialogView(request: request,
                                  onCancel: { state.confirm = nil },
                                  onConfirm: {
                                      state.confirm = nil
                                      request.action()
                                  })
                    .environmentObject(state)
                    .environmentObject(hero)
            )
        case "addPicker":
            guard state.addPickerOpen else { return nil }
            return AnyView(
                AddSourcePicker(groups: state.addPickerGroups,
                                onPick: { state.requestAdd(kind: $0) },
                                onCancel: { state.addPickerOpen = false })
                    .environmentObject(state)
                    .environmentObject(hero)
            )
        case "updatePrompt":
            guard let update = state.updatePrompt else { return nil }
            return AnyView(
                UpdatePromptView(update: update, onDismiss: { state.updatePrompt = nil })
                    .environmentObject(state)
                    .environmentObject(hero)
            )
        default:
            return nil
        }
    }
}