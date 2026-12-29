import XCTest
import DvCore

@testable import DvPlayer

/// `AppState` 隐私会话状态机、联合事务保存与存储失败故障关闭测试。
///
/// 全部用例新建独立的 `AppState`（不用 `AppState.shared` 单例，避免测试间互相污染），
/// 配置用内存 `AppSettings`，隐私存储指向临时目录或闭包后端，`settingsSave` 注入为
/// 不落盘的闭包，因此测试不读写真实 `settings.json` 与真实 Keychain。
final class PrivateScopeSessionTests: XCTestCase {
    private func makeTempDirectory() -> URL {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("PrivateSessionTests.\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private func config(_ id: String, kind: String = "emby") -> SourceConfig {
        SourceConfig(id: id, name: "Server-\(id)", kind: kind, base: "http://127.0.0.1:1")
    }

    @MainActor
    private func makeState(
        sources: [SourceConfig],
        records: [String: PrivacySourceRecord] = [:],
        lastSourceId: String? = nil,
        store: PrivacySourceStore? = nil
    ) -> (state: AppState, dir: URL) {
        let dir = makeTempDirectory()
        let useStore = store ?? PrivacySourceStore(fileDirectory: dir)
        if store == nil, !records.isEmpty {
            XCTAssertTrue(useStore.save(records))
        }
        var settings = AppSettings()
        settings.sources = sources
        settings.lastSourceId = lastSourceId
        settings.autoConnect = false
        let state = AppState(settings: settings, privacyStore: useStore,
                             settingsSave: { _ in true })
        return (state, dir)
    }

    @MainActor
    func testPrivateSessionScopeAndPageDidSetAndDetailPreservation() {
        let (state, dir) = makeState(sources: [config("N1"), config("H1")],
                                     records: ["H1": .passwordless()], lastSourceId: "N1")
        defer { try? FileManager.default.removeItem(at: dir) }

        state.privateScopeId = "H1"
        state.page = .home // didSet 只在 page != .home 时清会话
        XCTAssertEqual(state.privateScopeId, "H1")
        XCTAssertEqual(state.effectiveScope, "H1")
        XCTAssertFalse(state.isEffectiveAllScope)
        XCTAssertEqual(state.scope, "N1") // 普通 scope 未被改写
        XCTAssertEqual(state.settings.lastSourceId, "N1")
        XCTAssertEqual(state.scopeName, "隐私媒体库")

        // 详情 id 变化不退出隐私会话。
        state.detailItemId = "H1:item-1"
        state.homeDetailId = "H1:item-2"
        XCTAssertEqual(state.privateScopeId, "H1")
        XCTAssertEqual(state.effectiveScope, "H1")

        // 模拟顶栏直接跳搜索页：page.didSet 统一清掉会话。
        state.page = .search
        XCTAssertNil(state.privateScopeId)
        XCTAssertEqual(state.effectiveScope, "N1")
    }

    @MainActor
    func testSidebarHomeAndNormalOpenSourceExitOrGuardSession() {
        let (state, dir) = makeState(sources: [config("N1"), config("H1")],
                                     records: ["H1": .passwordless()], lastSourceId: "N1")
        defer { try? FileManager.default.removeItem(at: dir) }

        // 模拟侧栏「首页」闭包（当前 page 已是 .home）。
        state.beginPrivateSession(sourceId: "H1")
        XCTAssertEqual(state.page, .home)
        state.openHome()
        XCTAssertNil(state.privateScopeId)
        XCTAssertEqual(state.page, .home)
        XCTAssertEqual(state.effectiveScope, "N1")

        // 普通 openSource 遇隐私 id 拒绝并回落 scopeAll，不写 lastSourceId 为该 id。
        state.openSource("H1")
        XCTAssertNil(state.privateScopeId)
        XCTAssertEqual(state.scope, AppState.scopeAll)
        XCTAssertNotEqual(state.settings.lastSourceId, "H1")

        // 已在 scopeAll 时拒绝隐私 id 不触发多余 scope 写入。
        state.settings.lastSourceId = "all"
        state.openSource("H1")
        XCTAssertEqual(state.scope, AppState.scopeAll)
        XCTAssertEqual(state.settings.lastSourceId, "all")

        // 隐私会话中打开普通非隐私源会清会话并切到该普通源。
        state.beginPrivateSession(sourceId: "H1")
        state.openSource("N1")
        XCTAssertNil(state.privateScopeId)
        XCTAssertEqual(state.scope, "N1")
        XCTAssertEqual(state.page, .home)
    }

    @MainActor
    func testPersistedPrivateLastSourceIdIsResetToDefaultOnInit() {
        let (state, dir) = makeState(sources: [config("N1"), config("H1")],
                                     records: ["H1": .passwordless()], lastSourceId: "H1")
        defer { try? FileManager.default.removeItem(at: dir) }
        XCTAssertEqual(state.scope, AppState.scopeAll)
        XCTAssertEqual(state.settings.lastSourceId, AppState.scopeAll)
        XCTAssertNil(state.privateScopeId)
        XCTAssertEqual(state.normalSources.map(\.id), ["N1"])
        XCTAssertEqual(state.liveHiddenSources.map(\.id), ["H1"])
    }

    @MainActor
    func testSaveVisibleSourceAsPrivateResetsPointersAndPersistsOnlyPrivacyStore() async {
        let (state, dir) = makeState(sources: [config("H1"), config("N1")],
                                     records: [:], lastSourceId: "H1")
        defer { try? FileManager.default.removeItem(at: dir) }
        state.scope = "H1"
        let source = config("H1")

        let saved = await state.saveSourceWithPrivacy(source, makePrivate: true,
                                                      privacyPassword: "")
        XCTAssertTrue(saved)
        XCTAssertTrue(state.isPrivateSource("H1"))
        XCTAssertEqual(state.normalSources.map(\.id), ["N1"])
        XCTAssertEqual(state.liveHiddenSources.map(\.id), ["H1"])
        XCTAssertNotEqual(state.settings.lastSourceId, "H1")
        XCTAssertEqual(state.scope, AppState.scopeAll)
        XCTAssertNil(state.privateScopeId)

        // 隐私记录只写入独立隐私存储，SourceConfig / settings JSON 不含隐私字段。
        let stored = try? PrivacySourceStore(fileDirectory: dir).load()
        XCTAssertEqual(stored?["H1"]?.hasPassword, false)
        let configData = try? JSONEncoder().encode(source)
        let configText = configData.flatMap { String(data: $0, encoding: .utf8) } ?? ""
        XCTAssertFalse(configText.contains("hasPassword"))
        XCTAssertFalse(configText.contains("salt"))
        XCTAssertFalse(configText.contains("hash"))
    }

    @MainActor
    func testColdStartCorruptPrivacyStoreFailsClosedAndKeepsFile() throws {
        let dir = makeTempDirectory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let fileURL = dir.appendingPathComponent("privacy-sources.json")
        let badBytes = Data("{corrupt-top-level".utf8)
        try badBytes.write(to: fileURL)
        let store = PrivacySourceStore(fileDirectory: dir)

        var settings = AppSettings()
        settings.sources = [config("N1"), config("H1")]
        let state = AppState(settings: settings, privacyStore: store, settingsSave: { _ in true })

        XCTAssertFalse(state.privacyStoreHealthy)
        XCTAssertTrue(state.normalSources.isEmpty) // 冷启动读失败保守隐藏全部常规源
        XCTAssertTrue(state.liveHiddenSources.isEmpty)
        XCTAssertEqual(try Data(contentsOf: fileURL), badBytes) // 原文件未被空表覆盖

        // 普通 openSource 在存储不健康时也拒绝直接打开源。
        state.openSource("N1")
        XCTAssertEqual(state.scope, AppState.scopeAll)
    }

    @MainActor
    func testAlreadyUnlockedSourceStillRequiresPasswordAndWrongPasswordStaysInline() async {
        let record = PrivacySourceRecord.make(password: "right-password", iterations: 1_000)!
        let (state, dir) = makeState(sources: [config("H1")], records: ["H1": record])
        defer { try? FileManager.default.removeItem(at: dir) }

        // 即使源已在主 hub 挂载且 ok，选中仍弹密码框，不直接进库页。
        state.connections = [SourceConnection(id: "H1", name: "H1", kind: "emby",
                                              ok: true, error: nil)]
        state.unlockedPrivateIds.insert("H1")
        state.openPrivateList()
        XCTAssertEqual(state.privateOverlay, .list)

        await state.selectPrivateSourceFlow("H1")
        XCTAssertEqual(state.privateOverlay, .password(sourceId: "H1", forManage: false))
        XCTAssertNil(state.privateScopeId)

        // 错误密码内联提示，留在原弹窗且不设置会话。
        await state.submitPrivatePasswordFlow("wrong-password")
        XCTAssertEqual(state.privateOverlayError, "密码错误")
        XCTAssertEqual(state.privateOverlay, .password(sourceId: "H1", forManage: false))
        XCTAssertNil(state.privateScopeId)

        // 记录损坏时 hasPassword 为真同样弹密码框且永不通过。
        let corrupt = PrivacySourceRecord.corruptedSentinel()
        XCTAssertTrue(corrupt.hasPassword)
        XCTAssertFalse(corrupt.verify(password: "wrong-password"))

        // 空列表长按静默。
        state.closePrivateOverlays()
        let (emptyState, emptyDir) = makeState(sources: [config("N1")], records: [:])
        defer { try? FileManager.default.removeItem(at: emptyDir) }
        emptyState.openPrivateList()
        XCTAssertNil(emptyState.privateOverlay)
    }

    @MainActor
    func testPasswordAndManageWriteFailuresKeepOldSnapshotAndOldPassword() async {
        final class StorageBox: @unchecked Sendable {
            var raw: String?
            var failWrites = false
        }
        let box = StorageBox()
        let oldRecord = PrivacySourceRecord.make(password: "old-pass", iterations: 1_000)!
        let encoder = JSONEncoder()
        box.raw = String(data: try! encoder.encode(["H1": oldRecord]), encoding: .utf8)

        let store = PrivacySourceStore(
            loadRaw: { box.raw },
            writeRaw: { value in
                if box.failWrites { return false }
                box.raw = value
                return true
            })
        let (state, dir) = makeState(sources: [config("H1")], records: [:], store: store)
        defer { try? FileManager.default.removeItem(at: dir) }
        let beforeRaw = box.raw

        box.failWrites = true
        let changed = await state.setPrivatePassword("new-pass", for: "H1")
        XCTAssertFalse(changed)
        XCTAssertEqual(state.privacySnapshot["H1"], oldRecord)
        XCTAssertTrue(state.privacySnapshot["H1"]?.verify(password: "old-pass") == true)
        XCTAssertFalse(state.privacySnapshot["H1"]?.verify(password: "new-pass") == true)
        XCTAssertEqual(box.raw, beforeRaw)

        let cleared = await state.clearPrivatePassword(for: "H1")
        XCTAssertFalse(cleared)
        XCTAssertEqual(state.privacySnapshot["H1"]?.hasPassword, true)

        let unhidden = await state.unhidePrivateSource("H1")
        XCTAssertFalse(unhidden)
        XCTAssertTrue(state.isPrivateSource("H1")) // 写失败不取消隐藏
    }

    @MainActor
    func testPasswordlessManagementSetAndClearPasswordAndSyncDiffCleanup() async {
        let (state, dir) = makeState(sources: [config("H1"), config("N1")],
                                     records: ["H1": .passwordless()])
        defer { try? FileManager.default.removeItem(at: dir) }
        state.openPrivateList()

        // 免密隐藏源管理直接进管理卡，不弹密码验证。
        await state.beginManagePrivateSourceFlow("H1")
        XCTAssertEqual(state.privateOverlay, .manage(sourceId: "H1"))

        // 有密码验证先弹密码卡（保护性测试：错误密码进不了管理）。
        let setOk = await state.setPrivatePassword("abc", for: "H1")
        XCTAssertTrue(setOk)
        XCTAssertEqual(state.privacySnapshot["H1"]?.hasPassword, true)
        XCTAssertTrue(state.isPrivateSource("H1"))

        // 清除密码后仍隐藏但免密。
        let clearOk = await state.clearPrivatePassword(for: "H1")
        XCTAssertTrue(clearOk)
        XCTAssertEqual(state.privacySnapshot["H1"]?.hasPassword, false)
        XCTAssertTrue(state.isPrivateSource("H1"))
        XCTAssertTrue(state.privacySnapshot["H1"]?.canEnterWithoutPassword == true)

        // 纯排序 / 同 id 覆盖（removedIds 为空）绝不清理隐私记录。
        let h1 = config("H1"), n1 = config("N1")
        await state.cleanUpPrivacyAfterSyncRemoval(oldSourceIds: ["H1", "N1"],
                                                   nextSources: [n1, h1])
        XCTAssertTrue(state.isPrivateSource("H1"))

        // 同步确认应用后删除差集只清理被移除的 id，并清掉对应隐私会话。
        state.privateScopeId = "H1"
        state.page = .home
        await state.cleanUpPrivacyAfterSyncRemoval(oldSourceIds: ["H1", "N1"],
                                                   nextSources: [n1])
        XCTAssertFalse(state.isPrivateSource("H1"))
        XCTAssertNil(state.privateScopeId)
        XCTAssertEqual(try? PrivacySourceStore(fileDirectory: dir).load(), [:])
    }

    @MainActor
    func testExitPrivateSessionClearsScopeAndDoesNotPersistPrivateId() {
        let (state, dir) = makeState(sources: [config("N1"), config("H1")],
                                     records: ["H1": .passwordless()], lastSourceId: "N1")
        defer { try? FileManager.default.removeItem(at: dir) }
        state.beginPrivateSession(sourceId: "H1")
        XCTAssertEqual(state.effectiveScope, "H1")

        state.exitPrivateSession(toSources: true)
        XCTAssertNil(state.privateScopeId)
        XCTAssertEqual(state.page, .sources)
        XCTAssertEqual(state.effectiveScope, state.scope)
        XCTAssertNotEqual(state.settings.lastSourceId, "H1")
    }
}
