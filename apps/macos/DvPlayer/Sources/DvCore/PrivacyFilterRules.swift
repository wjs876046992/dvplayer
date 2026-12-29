import Foundation

/// 常规搜索 / 发现调用计划：当且仅当 `localEmpty` 为 false 才允许调用核心 discover。
public struct NormalDiscoverPlan: Equatable, Sendable {
    public let sources: [String]
    public let libraries: [String]
    /// 本地短路空结果（绝不带着 `([], [])` 去调 discover，否则核心会搜全 hub 含已挂载隐私源）。
    public let localEmpty: Bool

    public init(sources: [String], libraries: [String], localEmpty: Bool) {
        self.sources = sources
        self.libraries = libraries
        self.localEmpty = localEmpty
    }
}

/// 隐私源过滤、范围收敛、版本过滤与重排合并的纯函数规则（不依赖界面与核心句柄）。
public enum PrivacyFilterRules {
    /// 源是否按隐私处理：有隐私记录即为隐私（含受保护损坏记录）；
    /// `storeHealthy == false` 时常规面保守地把所有源视为不可见。
    public static func isPrivateSource(_ sourceId: String,
                                       records: [String: PrivacySourceRecord],
                                       storeHealthy: Bool = true) -> Bool {
        if !storeHealthy { return true }
        return records[sourceId] != nil
    }

    /// 常规源列表：剔除隐私记录源；存储冷启动读取失败时返回空列表保守隐藏全部。
    public static func normalConfigs(_ configs: [SourceConfig],
                                     records: [String: PrivacySourceRecord],
                                     storeHealthy: Bool = true) -> [SourceConfig] {
        guard storeHealthy else { return [] }
        return configs.filter { records[$0.id] == nil }
    }

    /// 存活隐藏源：隐私键与当前配置取交集，保持配置顺序（孤儿隐私记录不显示）。
    public static func liveHiddenConfigs(_ configs: [SourceConfig],
                                         records: [String: PrivacySourceRecord]) -> [SourceConfig] {
        configs.filter { records[$0.id] != nil }
    }

    /// 非隐私连接列表。
    public static func normalConnections(_ connections: [SourceConnection],
                                         privateSourceIds: Set<String>) -> [SourceConnection] {
        connections.filter { !privateSourceIds.contains($0.id) }
    }

    /// 非隐私库列表。
    public static func filterLibraries(_ libraries: [MediaLibrary],
                                       privateSourceIds: Set<String>) -> [MediaLibrary] {
        libraries.filter { !privateSourceIds.contains($0.sourceId) }
    }

    public static func filterRecords(_ records: [PlayRecord],
                                     privateSourceIds: Set<String>) -> [PlayRecord] {
        records.filter { !privateSourceIds.contains($0.sourceId) }
    }

    public static func filterFavorites(_ items: [MediaItem],
                                       privateSourceIds: Set<String>) -> [MediaItem] {
        filterItems(items, privateSourceIds: privateSourceIds)
    }

    /// 条目级过滤：去掉隐私源条目，同时剥掉其它条目携带的隐私多来源版本行。
    public static func filterItems(_ items: [MediaItem],
                                   privateSourceIds: Set<String>) -> [MediaItem] {
        items.filter { !privateSourceIds.contains($0.sourceId) }.map { item in
            var copy = item
            if !item.sources.isEmpty {
                copy.sources = item.sources.filter { !privateSourceIds.contains($0.sourceId) }
            }
            return copy
        }
    }

    /// 从 `<sourceId>:<rawId>` 形式的复合条目 id 取源前缀；无冒号时返回整串。
    public static func sourceIdPrefix(of itemId: String) -> String {
        guard let colon = itemId.firstIndex(of: ":") else { return itemId }
        return String(itemId[..<colon])
    }

    /// 详情版本 / 资源来源过滤：默认排除全部隐私来源版本行；仅当显式传入存活的
    /// 内存隐私会话源 id，且所查详情条目自身的源前缀等于该会话源 id 时，
    /// 保留该隐私源自己的版本行（其它隐私源仍排除）。
    public static func filterVersionRows(_ rows: [ItemSource],
                                         privateSourceIds: Set<String>,
                                         allowedPrivateSourceId: String? = nil,
                                         detailItemId: String) -> [ItemSource] {
        let detailOwner = sourceIdPrefix(of: detailItemId)
        let permitted = allowedPrivateSourceId.flatMap { $0 == detailOwner ? $0 : nil }
        return rows.filter { row in
            if !privateSourceIds.contains(row.sourceId) { return true }
            return permitted != nil && row.sourceId == permitted
        }
    }

    /// 增量挂载 / 全量重建挂载候选：非隐私配置 ∪ 仍处于隐私状态的已解锁 id。
    public static func mountCandidates(allConfigs: [SourceConfig],
                                       unlockedPrivateIds: Set<String>,
                                       records: [String: PrivacySourceRecord]) -> [SourceConfig] {
        allConfigs.filter { records[$0.id] == nil || unlockedPrivateIds.contains($0.id) }
    }

    /// 可进入条件：`ok == true`，或（`offlineIndex == true` 且该源有可用库）。
    public static func canEnterAfterMount(connection: SourceConnection,
                                          librariesForSource: [MediaLibrary]) -> Bool {
        if connection.ok { return true }
        return connection.offlineIndex && !librariesForSource.isEmpty
    }

    /// 普通搜索 discover 参数收敛：
    /// - 全局 All：sources 取非隐私且已在主 hub 挂载的源 id，libraries 附带非隐私 `catalog:` 库引用；
    /// - 窄范围（单源 / 单库 / 聚合）：sources 只保留非隐私且已挂载的 id，libraries 剔除隐私源拥有的库；
    /// - 只要结果 `sources` 与 `libraries` 同时为空，一律 `localEmpty = true` 本地短路。
    public static func buildNormalDiscoverPlan(
        plan: SearchScopePlan,
        isGlobalAll: Bool,
        nonPrivateSourceIds: Set<String>,
        mountedSourceIds: [String],
        privateSourceIds: Set<String>,
        libraryOwners: [String: String]
    ) -> NormalDiscoverPlan {
        let mountedSet = Set(mountedSourceIds)
        var uniqueSources: [String] = []
        var seenSource = Set<String>()
        func appendSource(_ id: String) {
            guard !id.isEmpty, seenSource.insert(id).inserted else { return }
            uniqueSources.append(id)
        }

        if isGlobalAll {
            for id in mountedSourceIds
            where nonPrivateSourceIds.contains(id) && !privateSourceIds.contains(id) {
                appendSource(id)
            }
            let cloudLibraryIds = libraryOwners.keys.sorted().filter { libraryId in
                guard libraryId.hasPrefix("catalog:"),
                      let owner = libraryOwners[libraryId] else { return false }
                return nonPrivateSourceIds.contains(owner) && !privateSourceIds.contains(owner)
            }
            let libraries = Array(Set(cloudLibraryIds)).sorted()
            if uniqueSources.isEmpty && libraries.isEmpty {
                return NormalDiscoverPlan(sources: [], libraries: [], localEmpty: true)
            }
            return NormalDiscoverPlan(sources: uniqueSources, libraries: libraries,
                                      localEmpty: false)
        }

        for id in plan.sources
        where nonPrivateSourceIds.contains(id) && !privateSourceIds.contains(id)
            && mountedSet.contains(id) {
            appendSource(id)
        }
        var seenLibrary = Set<String>()
        var libraries: [String] = []
        for libraryId in plan.libraries {
            if let owner = libraryOwners[libraryId],
               !nonPrivateSourceIds.contains(owner) || privateSourceIds.contains(owner) {
                continue
            }
            guard seenLibrary.insert(libraryId).inserted else { continue }
            libraries.append(libraryId)
        }
        if uniqueSources.isEmpty && libraries.isEmpty {
            return NormalDiscoverPlan(sources: [], libraries: [], localEmpty: true)
        }
        return NormalDiscoverPlan(sources: uniqueSources, libraries: libraries, localEmpty: false)
    }

    /// 普通拖拽提交可见源顺序时的持久化合并：可见顺序依次填回非隐私槽位，
    /// 隐私源保持原下标不动。`orderedVisibleIds` 只含非隐私源 id。
    public static func mergeVisibleOrder(fullConfigs: [SourceConfig],
                                         orderedVisibleIds: [String],
                                         records: [String: PrivacySourceRecord]) -> [SourceConfig] {
        let visibleSlots = fullConfigs.indices.filter { records[fullConfigs[$0].id] == nil }
        let byId = Dictionary(fullConfigs.map { ($0.id, $0) },
                              uniquingKeysWith: { first, _ in first })
        var seen = Set<String>()
        let orderedConfigs = orderedVisibleIds.compactMap { id -> SourceConfig? in
            guard records[id] == nil, seen.insert(id).inserted else { return nil }
            return byId[id]
        }
        var result = fullConfigs
        for (offset, slot) in visibleSlots.enumerated() {
            if offset < orderedConfigs.count {
                result[slot] = orderedConfigs[offset]
            }
        }
        return result
    }

    /// 侧栏右键上移 / 下移的相邻可见兄弟 id：在可见兄弟序列里找前后邻居，
    /// 返回目标邻居在完整列表里移动时可用的目标 id（nil = 已在边界）。
    public static func adjacentVisibleTarget(visibleIds: [String], currentId: String,
                                             delta: Int) -> String? {
        guard delta != 0, let index = visibleIds.firstIndex(of: currentId) else { return nil }
        let target = index + (delta < 0 ? -1 : 1)
        guard visibleIds.indices.contains(target) else { return nil }
        return visibleIds[target]
    }
}
