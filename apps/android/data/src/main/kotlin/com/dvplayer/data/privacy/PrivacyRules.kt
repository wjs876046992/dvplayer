package com.dvplayer.data.privacy

import com.dvplayer.core.ItemSource
import com.dvplayer.core.MediaItem
import com.dvplayer.core.PlayRecord
import com.dvplayer.core.SourceConfig
import com.dvplayer.data.SearchScopePlan

/**
 * 常规聚合/列表/search scope 收敛结论：调用方据此直接调 `discover` 或在本地返回空页，
 * 绝不把 `sources` 与 `libraries` 同时为空交给核心。
 */
data class NormalDiscoverPlan(
    val localEmpty: Boolean,
    val sources: List<String>,
    val libraries: List<String>,
)

/**
 * 隐私过滤与参数收敛纯函数集（不含 Android / Compose / JNI 依赖）。
 * [privateIds] 均指“当前对常规面不可见的源 id 集合”（自定义脚本源不在其中）。
 */
object PrivacyRules {

    fun supportsPrivacyKind(kind: String): Boolean =
        kind.trim().lowercase() != "custom"

    fun normalConfigs(configs: List<SourceConfig>, privateIds: Set<String>): List<SourceConfig> =
        configs.filter { it.id !in privateIds }

    /** 隐私记录与真实源配置的交集，按源配置顺序排列；孤儿记录键与自定义源不进入。 */
    fun liveHiddenConfigs(configs: List<SourceConfig>, privateIds: Set<String>): List<SourceConfig> =
        configs.filter { it.id in privateIds && supportsPrivacyKind(it.kind) }

    fun normalMountedSourceIds(mountedSourceIds: Collection<String>, privateIds: Set<String>): List<String> =
        mountedSourceIds.filter { it !in privateIds }.distinct()

    fun filterRecords(records: List<PlayRecord>, privateIds: Set<String>): List<PlayRecord> =
        records.filter { it.sourceId !in privateIds }

    fun filterFavorites(items: List<MediaItem>, privateIds: Set<String>): List<MediaItem> =
        items.filter { it.sourceId !in privateIds }

    fun filterMediaItems(items: List<MediaItem>, privateIds: Set<String>): List<MediaItem> =
        items.filter { it.sourceId !in privateIds }

    /**
     * 版本行过滤：默认全部剔除隐私源；仅当 [privateSessionSourceId] 非空且所查条目
     * [itemId] 的前缀源 id 与之相同时，额外放行该私有会话源自己的版本行。
     */
    fun filterItemSources(
        rows: List<ItemSource>,
        privateIds: Set<String>,
        itemId: String? = null,
        privateSessionSourceId: String? = null,
    ): List<ItemSource> {
        val sessionAllowed = sessionSourceAllowed(itemId, privateSessionSourceId)
        return rows.filter { row ->
            row.sourceId !in privateIds || (sessionAllowed && row.sourceId == privateSessionSourceId)
        }
    }

    fun sessionSourceAllowed(itemId: String?, privateSessionSourceId: String?): Boolean =
        privateSessionSourceId != null && itemId != null && itemId.substringBefore(':') == privateSessionSourceId

    fun effectivePreferredSourceId(preferredSourceId: String?, privateIds: Set<String>): String? =
        preferredSourceId?.takeIf { it !in privateIds }

    /** 全量 hub 重建的挂载集合：非隐私源 ∪ 当前仍处于隐私状态且已解锁过的内存源 id。 */
    fun hubMountConfigs(
        configs: List<SourceConfig>,
        privateIds: Set<String>,
        unlockedPrivateIds: Set<String>,
    ): List<SourceConfig> =
        configs.filter { it.id !in privateIds || it.id in unlockedPrivateIds }

    /**
     * 把可见源的新顺序填回完整列表的非隐私槽位，隐私源原下标不动。
     * 例如 `[A(隐), B, C(隐), D]` 与可见新序 `[D, B]` 合并为 `[A, D, C, B]`。
     */
    fun mergeVisibleOrder(
        configs: List<SourceConfig>,
        privateIds: Set<String>,
        visibleOrderIds: List<String>,
    ): List<SourceConfig> {
        val byId = configs.associateBy { it.id }
        val nonPrivateConfigs = configs.filter { it.id !in privateIds }
        val queue = ArrayList<String>(nonPrivateConfigs.size)
        val seen = HashSet<String>()
        for (id in visibleOrderIds) {
            if (byId[id] != null && id !in privateIds && seen.add(id)) queue.add(id)
        }
        for (cfg in nonPrivateConfigs) {
            if (seen.add(cfg.id)) queue.add(cfg.id)
        }
        var cursor = 0
        return configs.map { cfg ->
            if (cfg.id in privateIds) cfg else byId.getValue(queue[cursor++])
        }
    }

    /**
     * 常规 `discover` 调用前的参数收敛：
     * - 全局 All：传显式非隐私已挂载源 id（绝不为空列表 `([], [])`）；无可用非隐私已挂载源则本地空结果。
     * - 窄范围/自定义聚合：`sources` 只保留非隐私且已挂载的源，`libraries` 剔除属于隐私源的库 id；
     *   过滤后两者皆空则返回本地空结果，不调用核心。
     */
    fun buildNormalDiscoverPlan(
        scope: SearchScopePlan,
        privateIds: Set<String>,
        mountedSourceIds: Collection<String>,
        libraryOwners: Map<String, String> = emptyMap(),
    ): NormalDiscoverPlan {
        val mounted = mountedSourceIds.toSet()
        val normalMounted = normalMountedSourceIds(mountedSourceIds, privateIds)
        val isGlobalAll = scope.crossSource && scope.sources.isEmpty() && scope.libraries.isEmpty() && !scope.empty
        if (isGlobalAll) {
            return if (normalMounted.isEmpty()) {
                NormalDiscoverPlan(localEmpty = true, sources = emptyList(), libraries = emptyList())
            } else {
                NormalDiscoverPlan(localEmpty = false, sources = normalMounted, libraries = emptyList())
            }
        }
        val sources = scope.sources.filter { it !in privateIds && it in mounted }.distinct()
        val libraries = scope.libraries.filter { libId ->
            val owner = libraryOwners[libId]
            owner == null || owner !in privateIds
        }.distinct()
        return if (sources.isEmpty() && libraries.isEmpty()) {
            NormalDiscoverPlan(localEmpty = true, sources = emptyList(), libraries = emptyList())
        } else {
            NormalDiscoverPlan(localEmpty = false, sources = sources, libraries = libraries)
        }
    }
}
