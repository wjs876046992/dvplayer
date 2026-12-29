package com.dvplayer.data.download

import android.content.Context
import com.dvplayer.core.PlaySource
import com.dvplayer.data.DvRepository
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 下载副本的持久索引：条目 id（`sourceId:rawId`）→ 本地文件路径。
 *
 * 内存里的下载任务表随进程消失，而「原源点播放优先用本地副本」要在重启后、
 * 甚至断网时依然成立，所以完成落盘的路径要单独持久化一份。下载完成种一条
 * （[record]），删除已完成任务时摘一条（[remove]）；文件被用户在文件管理器
 * 里直接删掉不摘记录——裁决时实查文件存在性，缺失自动回退网络直链。
 *
 * 裁决拆成纯函数（[resolveLocalEntry]）与实查入口（[localEntryFor]）两层：
 * 单测只碰纯函数（有副本 / 缺文件 / 无记录三态），不碰文件系统与单例。
 *
 * 另承载「下载」源条目点开的跳转裁决（[resolveOriginalJumpTarget] /
 * [originalJumpTargetFor]）：条目对应的原源当前可连就跳回原源详情，
 * 不可连（含源已删）或无记录留在本地详情，见各函数注释。
 */
object DownloadIndex {

    private val json = Json { ignoreUnknownKeys = true }
    private val gate = Any()
    private var indexFile: File? = null
    private var entries: MutableMap<String, Entry> = mutableMapOf()

    /**
     * 一条副本记录：落盘路径 + 标题（断网构造 PlaySource 时兜底）+ 下载文件名
     * 主干 + 落地时间。[fileTitle] 是「下载源条目点开跳回原源详情」的标题匹配键：
     * 本地库按文件名收条目，条目 id 由核心编码，点击点拿不到；文件名主干才是
     * 两侧都同步可得的字段。旧记录没有该字段（反序列化走默认空串），装索引时
     * 从路径现推补齐。
     */
    @Serializable
    data class Entry(
        val path: String,
        val title: String = "",
        val fileTitle: String = "",
        val downloadedAt: Long = 0L,
    )

    /** 装索引文件：PhoneApp 启动时经 [MediaDownloadManager.install] 调一次。 */
    internal fun install(context: Context) {
        synchronized(gate) {
            if (indexFile != null) return
            val f = File(context.applicationContext.filesDir, DOWNLOAD_INDEX_FILE)
            indexFile = f
            entries = runCatching {
                if (f.exists()) {
                    json.decodeFromString(
                        MapSerializer(String.serializer(), Entry.serializer()),
                        f.readText(),
                    ).toMutableMap()
                } else {
                    mutableMapOf()
                }
            }.getOrDefault(mutableMapOf())
            // 旧记录（fileTitle 上线前落的）从路径现推补齐，存量副本也能参与
            // 「点开跳回原源详情」的裁决；只改内存，下次 record/remove 落盘时
            // 自然带上。
            entries = entries.mapValues { (_, entry) ->
                if (entry.fileTitle.isBlank()) {
                    entry.copy(fileTitle = File(entry.path).nameWithoutExtension)
                } else {
                    entry
                }
            }.toMutableMap()
        }
    }

    /** 下载完成落盘后种一条。 */
    internal fun record(itemId: String, path: String, title: String) {
        synchronized(gate) {
            entries[itemId] = Entry(
                path = path,
                title = title,
                fileTitle = File(path).nameWithoutExtension,
                downloadedAt = System.currentTimeMillis(),
            )
            persistLocked()
        }
    }

    /** 删除已完成任务的文件时摘一条。 */
    internal fun remove(itemId: String) {
        synchronized(gate) {
            entries.remove(itemId)
            persistLocked()
        }
    }

    private fun persistLocked() {
        val f = indexFile ?: return
        runCatching {
            f.writeText(
                json.encodeToString(
                    MapSerializer(String.serializer(), Entry.serializer()),
                    entries,
                )
            )
        }.onFailure {
            android.util.Log.w(TAG, "下载索引写盘失败：${f.absolutePath} ${it.message}")
        }
    }

    // ---------------------------------------------------------------- 裁决

    /**
     * 三态裁决（纯函数）：有记录且文件实存 → 记录；有记录但文件缺失（被用户
     * 删了）→ null（回退网络直链）；无记录 → null。路径空串也按缺失处理。
     */
    internal fun resolveLocalEntry(
        itemId: String,
        lookup: (String) -> Entry?,
        fileExists: (String) -> Boolean,
    ): Entry? {
        val entry = lookup(itemId) ?: return null
        return if (entry.path.isNotBlank() && fileExists(entry.path)) entry else null
    }

    /** 实查入口：索引里这条目的副本还在不在。 */
    fun localEntryFor(itemId: String): Entry? = synchronized(gate) {
        resolveLocalEntry(itemId, { entries[it] }) { File(it).isFile }
    }

    /** 副本是否还在（裁决结果的布尔面）。 */
    fun localCopyFor(itemId: String): Boolean = localEntryFor(itemId) != null

    /**
     * 替换：有副本就把播放地址换成本地路径（本地文件不需要鉴权头、天然直读）；
     * 没有副本原样返回。其余字段（续播点 / 时长 / 元信息）保留原解析结果。
     */
    fun preferLocal(source: PlaySource): PlaySource {
        val entry = localEntryFor(source.itemId) ?: return source
        return source.copy(url = entry.path, headers = emptyList(), isDirect = true)
    }

    /**
     * 由本地副本构造播放地址：[base] 是网络解析结果（在线时拿来续播点与元信息），
     * 断网解析失败时为 null——用索引里的标题兜底构造最小 PlaySource。
     */
    fun asLocalPlaySource(base: PlaySource?, entry: Entry, itemId: String): PlaySource {
        val skeleton = base ?: PlaySource(
            itemId = itemId,
            title = entry.title,
            url = entry.path,
        )
        return skeleton.copy(url = entry.path, headers = emptyList(), isDirect = true)
    }

    // ------------------------------------------------------------ 点开跳回原源

    /**
     * 「下载」源条目点开跳回原源详情的三态裁决（纯函数）：
     * ① 索引有该文件标题的条目且对应源当前可连 → 返回原条目 id（索引键就是
     *    原 `sourceId:rawId`，可直接进原源详情）；
     * ② 有条目但源不可连——含源已删（不在源列表）→ null；
     * ③ 无条目（孤儿文件 / 手改目录）→ null。
     * null 一律表示「留在本地详情」。可连判定由调用方喂既有源连接状态，
     * 这里不发起任何探测。同名冲突（多条同标题条目）时取第一条源可连的。
     */
    internal fun resolveOriginalJumpTarget(
        fileTitle: String,
        lookupByFileTitle: (String) -> List<String>,
        sourceExists: (String) -> Boolean,
        sourceConnected: (String) -> Boolean,
    ): String? {
        if (fileTitle.isBlank()) return null
        return lookupByFileTitle(fileTitle).firstOrNull { itemId ->
            val sourceId = itemId.substringBefore(':')
            sourceId.isNotBlank() && sourceExists(sourceId) && sourceConnected(sourceId)
        }
    }

    /**
     * 实查入口：「下载」源条目（标题 = 下载时的文件名主干）对应的原源仍在源
     * 列表里且当前连接正常时，返回原条目 id；否则 null（留在本地详情）。
     * 源被删 = 不在 [DvRepository.configs] 里，按不可连走三态的 ②。
     */
    fun originalJumpTargetFor(fileTitle: String, repo: DvRepository): String? = synchronized(gate) {
        resolveOriginalJumpTarget(
            fileTitle = fileTitle,
            lookupByFileTitle = { title ->
                entries.entries.filter { it.value.fileTitle == title }.map { it.key }
            },
            sourceExists = { sid -> repo.configs.any { it.id == sid } },
            sourceConnected = { sid -> repo.connections[sid]?.ok == true },
        )
    }

    private const val TAG = "DvDownloadIndex"
    private const val DOWNLOAD_INDEX_FILE = "download-index.json"
}