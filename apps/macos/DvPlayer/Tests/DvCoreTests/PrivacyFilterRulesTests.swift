import XCTest
import DvCore

/// 隐私过滤纯规则：常规源列表、存活隐藏源、discover 参数收敛、版本过滤与可见重排。
final class PrivacyFilterRulesTests: XCTestCase {
    private func config(_ id: String, kind: String = "emby") -> SourceConfig {
        SourceConfig(id: id, name: "Name-\(id)", kind: kind, base: "http://127.0.0.1:1")
    }

    private func library(_ id: String, sourceId: String) -> MediaLibrary {
        MediaLibrary(id: id, title: "Lib-\(id)", sourceId: sourceId, category: "movie")
    }

    private func connection(_ id: String, ok: Bool, offline: Bool = false) -> SourceConnection {
        SourceConnection(id: id, name: "C-\(id)", kind: "emby",
                         ok: ok, error: ok ? nil : "offline", offlineIndex: offline)
    }

    private func decodeRecord(itemId: String, sourceId: String) -> PlayRecord {
        let json = "{\"itemId\":\"\(itemId)\",\"title\":\"T\",\"sourceId\":\"\(sourceId)\",\"positionSeconds\":10,\"durationSeconds\":100}"
        return try! JSONDecoder().decode(PlayRecord.self, from: Data(json.utf8))
    }

    private func decodeItem(id: String, sourceId: String, sourcesJSON: String = "[]") -> MediaItem {
        let json = """
        {"id":"\(id)","title":"M","kind":"movie","sourceId":"\(sourceId)",\
        "progress":0,"isFavorite":false,"sources":\(sourcesJSON)}
        """
        return try! JSONDecoder().decode(MediaItem.self, from: Data(json.utf8))
    }

    func testNormalConfigsAndLiveHiddenIntersection() {
        let configs = [config("H1"), config("N1"), config("H2"), config("N2"), config("C1", kind: "custom")]
        let records: [String: PrivacySourceRecord] = [
            "H1": .passwordless(), "H2": .passwordless(),
            "orphan": .passwordless(), // 孤儿记录不在配置交集里
        ]
        XCTAssertEqual(PrivacyFilterRules.normalConfigs(configs, records: records).map(\.id),
                       ["N1", "N2", "C1"])
        XCTAssertEqual(PrivacyFilterRules.liveHiddenConfigs(configs, records: records).map(\.id),
                       ["H1", "H2"])

        // 自定义源无隐私记录时照常显示且不被误过滤。
        XCTAssertTrue(PrivacyFilterRules.normalConfigs(configs, records: records)
            .contains { $0.id == "C1" })
        // 防御纵深：即使人为存在隐私记录，也按隐私处理不进常规面。
        let withCustomRecord = records.merging(["C1": .passwordless()]) { _, new in new }
        XCTAssertFalse(PrivacyFilterRules.normalConfigs(configs, records: withCustomRecord)
            .contains { $0.id == "C1" })

        // 存储不健康时故障关闭：常规面保守隐藏全部。
        XCTAssertTrue(PrivacyFilterRules.normalConfigs(configs, records: records,
                                                       storeHealthy: false).isEmpty)
        XCTAssertTrue(PrivacyFilterRules.isPrivateSource("N1", records: records,
                                                         storeHealthy: false))
    }

    func testNormalMountedConnectionsAndLibrariesRecordsFavoritesFiltering() {
        let connections = [connection("H1", ok: true), connection("N1", ok: true)]
        XCTAssertEqual(PrivacyFilterRules.normalConnections(connections,
                                                            privateSourceIds: ["H1"]).map(\.id),
                       ["N1"])

        let libs = [library("l1", sourceId: "H1"), library("l2", sourceId: "N1")]
        XCTAssertEqual(PrivacyFilterRules.filterLibraries(libs, privateSourceIds: ["H1"]).map(\.id),
                       ["l2"])

        let recs = [decodeRecord(itemId: "H1:a", sourceId: "H1"),
                    decodeRecord(itemId: "N1:b", sourceId: "N1")]
        XCTAssertEqual(PrivacyFilterRules.filterRecords(recs, privateSourceIds: ["H1"]).map(\.id),
                       ["N1:b"])

        let versionJSON = """
        [{"itemId":"H1:a","sourceId":"H1","sourceName":"Hidden"},
         {"itemId":"N1:b","sourceId":"N1","sourceName":"Normal"}]
        """
        let items = [decodeItem(id: "H1:a", sourceId: "H1", sourcesJSON: versionJSON),
                     decodeItem(id: "N1:b", sourceId: "N1", sourcesJSON: versionJSON)]
        let filtered = PrivacyFilterRules.filterFavorites(items, privateSourceIds: ["H1"])
        XCTAssertEqual(filtered.map(\.id), ["N1:b"])
        XCTAssertEqual(filtered.first?.sources.map(\.sourceId), ["N1"])
    }

    func testDiscoverPlanGlobalAllExplicitNonPrivateMountedAndCloudLibraries() {
        let scopePlan = SearchScopePlan(sources: [], libraries: [], title: "全部",
                                        crossSource: true, empty: false)
        let plan = PrivacyFilterRules.buildNormalDiscoverPlan(
            plan: scopePlan, isGlobalAll: true,
            nonPrivateSourceIds: ["N1", "N2"],
            mountedSourceIds: ["H1", "N1"], // H1 已解锁挂载但属隐私，N2 配置但未挂载
            privateSourceIds: ["H1"],
            libraryOwners: ["catalog:1": "N1", "catalog:2": "H1", "server-lib": "N1"])
        XCTAssertFalse(plan.localEmpty)
        XCTAssertEqual(plan.sources, ["N1"])
        XCTAssertEqual(plan.libraries, ["catalog:1"])
        XCTAssertFalse(plan.sources.isEmpty && plan.libraries.isEmpty)

        // 非隐私云源未挂载但有可用非隐私 catalog 库时，libraries 非空仍可安全调用。
        let cloudOnly = PrivacyFilterRules.buildNormalDiscoverPlan(
            plan: scopePlan, isGlobalAll: true,
            nonPrivateSourceIds: ["N1"], mountedSourceIds: [],
            privateSourceIds: ["H1"], libraryOwners: ["catalog:1": "N1"])
        XCTAssertFalse(cloudOnly.localEmpty)
        XCTAssertEqual(cloudOnly.libraries, ["catalog:1"])

        // 一个非隐私已挂载源/库都没有：本地短路，绝不产空 `([], [])` 调用计划。
        let empty = PrivacyFilterRules.buildNormalDiscoverPlan(
            plan: scopePlan, isGlobalAll: true,
            nonPrivateSourceIds: ["N2"], mountedSourceIds: ["H1"],
            privateSourceIds: ["H1"], libraryOwners: [:])
        XCTAssertTrue(empty.localEmpty)
        XCTAssertTrue(empty.sources.isEmpty && empty.libraries.isEmpty)
    }

    func testDiscoverPlanNarrowScopeStripsPrivateLibrariesAndNeverPassesEmptyBoth() {
        let libraryScope = SearchScopePlan(sources: [], libraries: ["libH"], title: "库",
                                          crossSource: false, empty: false)
        let collapsed = PrivacyFilterRules.buildNormalDiscoverPlan(
            plan: libraryScope, isGlobalAll: false,
            nonPrivateSourceIds: ["N1"], mountedSourceIds: ["N1", "H1"],
            privateSourceIds: ["H1"], libraryOwners: ["libH": "H1"])
        XCTAssertTrue(collapsed.localEmpty)
        XCTAssertTrue(collapsed.sources.isEmpty && collapsed.libraries.isEmpty)

        // 聚合计划剔除隐私源 sources 与隐私源 libraries，保留非隐私部分。
        let aggregate = SearchScopePlan(sources: ["H1", "N1"], libraries: ["libH", "libN"],
                                        title: "聚合", crossSource: true, empty: false)
        let cleaned = PrivacyFilterRules.buildNormalDiscoverPlan(
            plan: aggregate, isGlobalAll: false,
            nonPrivateSourceIds: ["N1"], mountedSourceIds: ["N1", "H1"],
            privateSourceIds: ["H1"], libraryOwners: ["libH": "H1", "libN": "N1"])
        XCTAssertFalse(cleaned.localEmpty)
        XCTAssertEqual(cleaned.sources, ["N1"])
        XCTAssertEqual(cleaned.libraries, ["libN"])

        // 窄范围源未挂载：不把未挂载 id 交给 discover，本地短路而非全 hub 搜。
        let unmountedSource = SearchScopePlan(sources: ["N1"], libraries: [],
                                              title: "单源", crossSource: false, empty: false)
        let skipped = PrivacyFilterRules.buildNormalDiscoverPlan(
            plan: unmountedSource, isGlobalAll: false,
            nonPrivateSourceIds: ["N1"], mountedSourceIds: ["H1"],
            privateSourceIds: ["H1"], libraryOwners: [:])
        XCTAssertTrue(skipped.localEmpty)
    }

    func testVersionFilteringOnlyAllowsMatchingPrivateSessionForOwnDetail() {
        let rows = [
            ItemSource(itemId: "H1:m", sourceId: "H1", sourceName: "Hidden1"),
            ItemSource(itemId: "H2:m", sourceId: "H2", sourceName: "Hidden2"),
            ItemSource(itemId: "N1:m", sourceId: "N1", sourceName: "Normal"),
        ]
        let privateIds: Set<String> = ["H1", "H2"]
        // 默认全部排除隐私来源版本。
        XCTAssertEqual(PrivacyFilterRules.filterVersionRows(
            rows, privateSourceIds: privateIds, detailItemId: "H1:m").map(\.sourceId), ["N1"])

        // 会话源与详情自身源前缀一致：只保留该隐私源自己的版本行。
        XCTAssertEqual(PrivacyFilterRules.filterVersionRows(
            rows, privateSourceIds: privateIds, allowedPrivateSourceId: "H1",
            detailItemId: "H1:m").map(\.sourceId), ["H1", "N1"])

        // 会话源与所查详情源前缀不一致：不允许放行该隐私源。
        XCTAssertEqual(PrivacyFilterRules.filterVersionRows(
            rows, privateSourceIds: privateIds, allowedPrivateSourceId: "H1",
            detailItemId: "N1:m").map(\.sourceId), ["N1"])
    }

    func testCanEnterAfterMountAndRebuildMountCandidates() {
        let okConn = connection("H1", ok: true)
        XCTAssertTrue(PrivacyFilterRules.canEnterAfterMount(connection: okConn,
                                                           librariesForSource: []))

        let offline = connection("H1", ok: false, offline: true)
        XCTAssertTrue(PrivacyFilterRules.canEnterAfterMount(
            connection: offline, librariesForSource: [library("l1", sourceId: "H1")]))
        XCTAssertFalse(PrivacyFilterRules.canEnterAfterMount(connection: offline,
                                                            librariesForSource: []))

        let failed = connection("H1", ok: false, offline: false)
        XCTAssertFalse(PrivacyFilterRules.canEnterAfterMount(
            connection: failed, librariesForSource: [library("l1", sourceId: "H1")]))

        let all = [config("N1"), config("H1"), config("H2")]
        let records: [String: PrivacySourceRecord] = ["H1": .passwordless(), "H2": .passwordless()]
        let candidates = PrivacyFilterRules.mountCandidates(
            allConfigs: all, unlockedPrivateIds: ["H1"], records: records)
        XCTAssertEqual(candidates.map(\.id), ["N1", "H1"])
    }

    func testReorderMergeAndVisibleNeighborSkipHiddenSources() {
        // 完整序列 [H1(隐私), N1, H2(隐私), N2]：N2 上移的可见邻居是 N1 而非 H2。
        let full = [config("H1"), config("N1"), config("H2"), config("N2")]
        let records: [String: PrivacySourceRecord] = ["H1": .passwordless(), "H2": .passwordless()]
        let visibleIds = ["N1", "N2"]
        XCTAssertEqual(PrivacyFilterRules.adjacentVisibleTarget(visibleIds: visibleIds,
                                                                 currentId: "N2", delta: -1), "N1")
        XCTAssertEqual(PrivacyFilterRules.adjacentVisibleTarget(visibleIds: visibleIds,
                                                                 currentId: "N1", delta: 1), "N2")
        XCTAssertNil(PrivacyFilterRules.adjacentVisibleTarget(visibleIds: visibleIds,
                                                              currentId: "N1", delta: -1))
        XCTAssertNil(PrivacyFilterRules.adjacentVisibleTarget(visibleIds: visibleIds,
                                                              currentId: "N2", delta: 1))

        // 可见顺序合并：隐私源槽位不动，可见顺序依次填回非隐私槽位。
        let merged = PrivacyFilterRules.mergeVisibleOrder(
            fullConfigs: full, orderedVisibleIds: ["N2", "N1"], records: records)
        XCTAssertEqual(merged.map(\.id), ["H1", "N2", "H2", "N1"])
    }

    func testSearchScopesResolveWithAllowedSourceIdsSkipsPrivateFallback() {
        var settings = AppSettings()
        settings.sources = [config("H1"), config("N1")]
        settings.lastSourceId = "H1"
        settings.disableCrossSource = true
        settings.searchScope = SearchScopeSelection(kind: SearchScopeKinds.all)

        let plan = SearchScopes.resolve(settings, allowedSourceIds: ["N1"])
        XCTAssertEqual(plan.sources, ["N1"])
        XCTAssertFalse(plan.empty)

        // 选中隐私源 scope 在非隐私集合里视为失效，绝不返回隐私源 id。
        settings.searchScope = SearchScopeSelection(kind: SearchScopeKinds.source,
                                                    sourceId: "H1")
        let sourcePlan = SearchScopes.resolve(settings, allowedSourceIds: ["N1"])
        XCTAssertFalse(sourcePlan.sources.contains("H1"))
        XCTAssertEqual(sourcePlan.sources, ["N1"])
    }
}
