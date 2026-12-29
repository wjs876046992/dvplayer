import SwiftUI
import DvCore

/// 隐私入口的三张整窗卡片（隐藏列表 / 密码输入 / 隐私管理）。
/// 由 `ShellView` 在窗口根渲染，确认框 `state.confirm` 排在它之后以盖在管理确认之上。
struct PrivateSourceOverlays: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        Group {
            switch state.privateOverlay {
            case .none:
                EmptyView()
            case .list:
                PrivateHiddenListCard()
                    .environmentObject(state)
            case .password(let sourceId, let forManage):
                PrivatePasswordCard(sourceId: sourceId, forManage: forManage)
                    .environmentObject(state)
                    .id("privacy-password-\(sourceId)-\(forManage)")
            case .manage(let sourceId):
                PrivateManageCard(sourceId: sourceId)
                    .environmentObject(state)
                    .id("privacy-manage-\(sourceId)")
            }
        }
        // 取消隐藏最后一台或同步删除最后一台隐藏源时自动收起空列表。
        .onChange(of: state.liveHiddenSources.isEmpty) { empty in
            if empty, state.privateOverlay != nil {
                state.closePrivateOverlays()
            }
        }
    }
}

private struct PrivateHiddenListCard: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        ZStack {
            Color.black.opacity(0.38)
                .ignoresSafeArea()
                .contentShape(Rectangle())
                .onTapGesture {
                    if state.unlockingPrivateSourceId == nil {
                        state.closePrivateOverlays()
                    }
                }

            // 列表区高度随窗口自适应：GeometryReader 拿窗口尺寸，窗口高减
            // 200（标题加按钮区留得比 Windows 弹窗少），矮窗口保底 240、
            // 封顶 560，超过封顶进滚动；常数各按本端布局取，思路一致。
            GeometryReader { proxy in
                let rowCap = max(240, min(560, proxy.size.height - 200))
                // 行高约 48 + 间距 8；保守按 52 算容量，平铺不溢出封顶。
                let capacity = max(3, Int((rowCap - 40) / 52))

                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Text("隐私服务器")
                            .font(.system(size: Tokens.card, weight: .semibold))
                            .foregroundStyle(Theme.text)
                        Spacer()
                        Button("关闭") { state.closePrivateOverlays() }
                            .buttonStyle(SecondaryButtonStyle())
                            .keyboardShortcut(.cancelAction)
                            .disabled(state.unlockingPrivateSourceId != nil)
                    }

                    // 行数少时直接铺平（卡片贴合内容），超过容量才进滚动容器
                    // 封顶——之前 ScrollView 恒 greedy，单条源也撑出一大截
                    // 空白卡片，很丑。
                    if state.liveHiddenSources.count <= capacity {
                        VStack(alignment: .leading, spacing: 8) {
                            ForEach(state.liveHiddenSources) { source in
                                row(for: source)
                            }
                        }
                    } else {
                        ScrollView {
                            VStack(alignment: .leading, spacing: 8) {
                                ForEach(state.liveHiddenSources) { source in
                                    row(for: source)
                                }
                            }
                        }
                        .frame(maxHeight: rowCap)
                    }

                    if let error = state.privateOverlayError {
                        Text(error)
                            .font(.system(size: 12))
                            .foregroundStyle(Theme.danger)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(20)
                .frame(width: 440)
                .background(Theme.surface, in: RoundedRectangle(cornerRadius: 14))
                .overlay(
                    RoundedRectangle(cornerRadius: 14).stroke(Theme.line, lineWidth: 1)
                )
                .shadow(color: Theme.cardShadow, radius: 24, x: 0, y: 8)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
    }

    private func row(for source: SourceConfig) -> some View {
        let hasPassword = state.privacySnapshot[source.id]?.hasPassword == true
        let busy = state.privateBusy || state.unlockingPrivateSourceId != nil
        return HStack(spacing: 10) {
            Button {
                state.selectPrivateSource(source.id)
            } label: {
                HStack(spacing: 10) {
                    SourceIcon(kind: source.kind, size: 24)
                    Text(source.name)
                        .font(.system(size: Tokens.control))
                        .foregroundStyle(Theme.text)
                        .lineLimit(1)
                    Spacer(minLength: 4)
                    if state.unlockingPrivateSourceId == source.id {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: hasPassword ? "lock.fill" : "lock.open")
                            .font(.system(size: 11.5))
                            .foregroundStyle(Theme.muted)
                            .help(hasPassword ? "需要隐私密码" : "免密直进")
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(busy)

            Button("管理") {
                state.beginManagePrivateSource(source.id)
            }
            .buttonStyle(SecondaryButtonStyle())
            .disabled(busy)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(Theme.rowFill,
                    in: RoundedRectangle(cornerRadius: Theme.radiusControl))
    }
}

private struct PrivatePasswordCard: View {
    @EnvironmentObject private var state: AppState
    let sourceId: String
    let forManage: Bool

    @State private var draft = ""

    var body: some View {
        ZStack {
            Color.black.opacity(0.38)
                .ignoresSafeArea()
                .contentShape(Rectangle())
                .onTapGesture {
                    state.backToPrivateList()
                }

            VStack(alignment: .leading, spacing: 12) {
                Text(forManage ? "验证隐私密码" : "输入隐私密码")
                    .font(.system(size: Tokens.card, weight: .semibold))
                    .foregroundStyle(Theme.text)

                SecretInputField(placeholder: "隐私密码", text: $draft)
                    .onSubmit { submit() }

                if let error = state.privateOverlayError {
                    Text(error)
                        .font(.system(size: 12))
                        .foregroundStyle(Theme.danger)
                        .fixedSize(horizontal: false, vertical: true)
                }

                HStack(spacing: 8) {
                    Button("返回") { state.backToPrivateList() }
                        .buttonStyle(SecondaryButtonStyle())
                        .keyboardShortcut(.cancelAction)
                        .disabled(state.unlockingPrivateSourceId != nil)

                    Spacer()

                    if state.unlockingPrivateSourceId != nil || state.privateBusy {
                        ProgressView().controlSize(.small)
                    }

                    Button(forManage ? "验证" : "进入") { submit() }
                        .buttonStyle(PrimaryButtonStyle())
                        .disabled(draft.isEmpty || state.privateBusy
                            || state.unlockingPrivateSourceId != nil)
                }
                .padding(.top, 4)
            }
            .padding(20)
            .frame(width: 380)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(
                RoundedRectangle(cornerRadius: 14).stroke(Theme.line, lineWidth: 1)
            )
            .shadow(color: Theme.cardShadow, radius: 24, x: 0, y: 8)
        }
        // 密码错误时保留卡片与内联提示，只清空草稿方便直接重输。
        .onChange(of: state.privateOverlayError) { error in
            if error == "密码错误" { draft = "" }
        }
    }

    private func submit() {
        guard !draft.isEmpty, !state.privateBusy,
              state.unlockingPrivateSourceId == nil else { return }
        state.submitPrivatePassword(draft)
    }
}

private struct PrivateManageCard: View {
    @EnvironmentObject private var state: AppState
    let sourceId: String

    @State private var newPassword = ""

    private var hasPassword: Bool {
        state.privacySnapshot[sourceId]?.hasPassword == true
    }

    var body: some View {
        ZStack {
            Color.black.opacity(0.38)
                .ignoresSafeArea()
                .contentShape(Rectangle())
                .onTapGesture {
                    state.backToPrivateList()
                }

            VStack(alignment: .leading, spacing: 12) {
                Text("隐私管理")
                    .font(.system(size: Tokens.card, weight: .semibold))
                    .foregroundStyle(Theme.text)

                Text(hasPassword ? "当前状态：已设置隐私密码" : "当前状态：无隐私密码")
                    .font(.system(size: Tokens.caption))
                    .foregroundStyle(Theme.muted)

                VStack(alignment: .leading, spacing: 6) {
                    FieldLabel(text: "新隐私密码")
                    SecretInputField(placeholder: "输入新隐私密码", text: $newPassword)
                        .onSubmit { saveNewPassword() }
                    Text("留空不会修改原密码；要免密进入请使用下方单独的「清除隐私密码」。")
                        .font(.system(size: 11.5))
                        .foregroundStyle(Theme.faint)
                        .fixedSize(horizontal: false, vertical: true)
                }

                if let error = state.privateOverlayError {
                    Text(error)
                        .font(.system(size: 12))
                        .foregroundStyle(Theme.danger)
                        .fixedSize(horizontal: false, vertical: true)
                }

                HStack(spacing: 8) {
                    Button("保存新密码") { saveNewPassword() }
                        .buttonStyle(PrimaryButtonStyle())
                        .disabled(newPassword.isEmpty || state.privateBusy
                            || state.unlockingPrivateSourceId != nil)

                    Spacer()

                    Button("返回") { state.backToPrivateList() }
                        .buttonStyle(SecondaryButtonStyle())
                        .keyboardShortcut(.cancelAction)
                        .disabled(state.unlockingPrivateSourceId != nil)
                }

                HStack(spacing: 8) {
                    Button("清除隐私密码") {
                        state.confirmClearPrivatePassword(for: sourceId)
                    }
                    .buttonStyle(SecondaryButtonStyle())
                    .disabled(!hasPassword || state.privateBusy
                        || state.unlockingPrivateSourceId != nil)

                    Button("取消隐藏") {
                        Task { _ = await state.unhidePrivateSource(sourceId) }
                    }
                    .buttonStyle(SecondaryButtonStyle())
                    .disabled(state.privateBusy || state.unlockingPrivateSourceId != nil)
                }
                .padding(.top, 2)
            }
            .padding(20)
            .frame(width: 420)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(
                RoundedRectangle(cornerRadius: 14).stroke(Theme.line, lineWidth: 1)
            )
            .shadow(color: Theme.cardShadow, radius: 24, x: 0, y: 8)
        }
    }

    private func saveNewPassword() {
        guard !newPassword.isEmpty, !state.privateBusy,
              state.unlockingPrivateSourceId == nil else { return }
        let candidate = newPassword
        Task {
            if await state.setPrivatePassword(candidate, for: sourceId) {
                newPassword = ""
                state.showToast("隐私密码已更新")
            }
        }
    }
}
