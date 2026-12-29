package com.dvplayer.data.privacy

import android.content.Context
import android.content.SharedPreferences
import com.dvplayer.core.privacy.PrivacySourceRecord

/** 隐私存储整表读取结果：区分单条损坏（保留键的受保护记录）与底层存储整体读取失败。 */
sealed interface PrivacyLoadResult {
    data class Loaded(val records: Map<String, PrivacySourceRecord>) : PrivacyLoadResult
    data object Failed : PrivacyLoadResult
}

/**
 * 本地隐私记录存储（SharedPreferences `dv_private_sources`，键 = 源 id，值 = 记录 JSON）。
 *
 * 与源配置存储 `dv_sources` 完全分离，不进 WebDAV 同步，不落明文密码。
 * 所有写操作使用同步 `.commit()` 并返回真实成败；不提供全表清空接口，
 * 删除只按明确指定的源 id 执行。
 */
open class PrivacySourceStore(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE),
    )

    /**
     * 读取整表隐私记录。单条 value 非字符串或 JSON 损坏时为该 key 生成受保护损坏记录且不丢键；
     * 底层 SharedPreferences 读取本身抛异常时返回 [PrivacyLoadResult.Failed]，绝不返回空表冒充成功。
     */
    open fun loadAll(): PrivacyLoadResult {
        val entries: Map<String, *> = try {
            prefs.all ?: emptyMap()
        } catch (_: Exception) {
            return PrivacyLoadResult.Failed
        }
        val out = LinkedHashMap<String, PrivacySourceRecord>()
        for ((key, value) in entries) {
            out[key] = when (value) {
                is String -> PrivacySourceRecord.parseOrCorrupted(value)
                else -> PrivacySourceRecord.corrupted()
            }
        }
        return PrivacyLoadResult.Loaded(out)
    }

    /**
     * 每次直接从 SharedPreferences 读取某源最新记录（供密码提交时避免用旧快照校验）。
     * 底层读取异常返回受保护损坏哨兵（校验恒 false）；键不存在返回 null。
     */
    open fun get(sourceId: String): PrivacySourceRecord? {
        if (sourceId.isEmpty()) return null
        return try {
            val raw = prefs.getString(sourceId, null) ?: return null
            PrivacySourceRecord.parseOrCorrupted(raw)
        } catch (_: Exception) {
            PrivacySourceRecord.corrupted()
        }
    }

    /** 保存单源记录；`.commit()` 失败或抛异常返回 false。 */
    open fun save(sourceId: String, record: PrivacySourceRecord): Boolean {
        if (sourceId.isEmpty()) return false
        return try {
            prefs.edit().putString(sourceId, PrivacySourceRecord.toJson(record)).commit()
        } catch (_: Exception) {
            false
        }
    }

    open fun remove(sourceId: String): Boolean = remove(listOf(sourceId))

    /** 一次事务删除指定源 id 集合对应的隐私记录。 */
    open fun remove(sourceIds: Collection<String>): Boolean {
        if (sourceIds.isEmpty()) return true
        return try {
            val editor = prefs.edit()
            sourceIds.filter { it.isNotEmpty() }.forEach { editor.remove(it) }
            editor.commit()
        } catch (_: Exception) {
            false
        }
    }

    /** 回滚到写前快照：值为 null 的键删除，非 null 写回原记录；单次 `.commit()` 生效。 */
    open fun restore(previous: Map<String, PrivacySourceRecord?>): Boolean {
        if (previous.isEmpty()) return true
        return try {
            val editor = prefs.edit()
            for ((id, record) in previous) {
                if (id.isEmpty()) continue
                if (record == null) editor.remove(id) else editor.putString(id, PrivacySourceRecord.toJson(record))
            }
            editor.commit()
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val PREF_NAME: String = "dv_private_sources"
    }
}
