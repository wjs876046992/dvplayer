package com.dvplayer.core.privacy

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 单台服务器的本地隐私记录（只按源 id 存进独立隐私存储，不进源配置或云同步）。
 *
 * 所有字段均无默认值：缺字段的 JSON 直接解码失败并落入受保护损坏记录，
 * 杜绝 `{}` 因默认 `hasPassword=false` 被误判成免密。
 */
@Serializable
data class PrivacySourceRecord(
    val v: Int,
    val hasPassword: Boolean,
    val salt: String,
    val iterations: Int,
    val hash: String,
) {
    /**
     * 记录字段是否完整合法：版本必须为 [VERSION]；有密码时盐须为 16 字节 hex、
     * 哈希须为 32 字节 hex、迭代次数须在 [MIN_ITERATIONS]..[MAX_ITERATIONS]。
     */
    val isWellFormed: Boolean
        get() {
            if (v != VERSION) return false
            if (!hasPassword) return true
            if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) return false
            val saltBytes = PrivacyPasswordHasher.fromHex(salt) ?: return false
            val hashBytes = PrivacyPasswordHasher.fromHex(hash) ?: return false
            return saltBytes.size == PrivacyPasswordHasher.SALT_BYTES &&
                hashBytes.size == PrivacyPasswordHasher.HASH_BYTES
        }

    /**
     * 免密直进只允许版本与结构都合法的免密记录：不受支持版本 / 损坏记录即使
     * `hasPassword=false` 也不能跳过密码框。
     */
    val canEnterWithoutPassword: Boolean
        get() = isWellFormed && !hasPassword

    /**
     * 校验隐私密码：只有版本合法且显式 `hasPassword=false` 的记录免密直进；
     * 有密码但字段损坏、密码超长或密码不匹配一律 false。
     */
    fun verify(password: String): Boolean {
        if (!isWellFormed) return false
        if (!hasPassword) return true
        if (password.length > MAX_PASSWORD_LENGTH) return false
        return PrivacyPasswordHasher.verify(password, salt, iterations, hash)
    }

    companion object {
        const val VERSION: Int = 1
        const val MIN_ITERATIONS: Int = 1_000
        const val MAX_ITERATIONS: Int = 1_000_000
        const val MAX_PASSWORD_LENGTH: Int = 256

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

        /** 显式免密记录（选中直接进，不弹密码框）。 */
        fun passwordless(): PrivacySourceRecord = PrivacySourceRecord(
            v = VERSION,
            hasPassword = false,
            salt = "",
            iterations = PrivacyPasswordHasher.DEFAULT_ITERATIONS,
            hash = "",
        )

        /** 非空密码生成带随机盐的哈希记录。 */
        fun passwordProtected(
            password: String,
            iterations: Int = PrivacyPasswordHasher.DEFAULT_ITERATIONS,
        ): PrivacySourceRecord {
            require(password.isNotEmpty()) { "privacy password must be non-empty; use passwordless() for empty" }
            require(password.length <= MAX_PASSWORD_LENGTH) { "privacy password exceeds max length" }
            require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "iterations out of range" }
            val salt = PrivacyPasswordHasher.generateSalt()
            return PrivacySourceRecord(
                v = VERSION,
                hasPassword = true,
                salt = salt,
                iterations = iterations,
                hash = PrivacyPasswordHasher.hash(password, salt, iterations),
            )
        }

        /** 受保护损坏哨兵：保留隐私隐藏效果，但任何密码校验都失败。 */
        fun corrupted(): PrivacySourceRecord = PrivacySourceRecord(
            v = VERSION,
            hasPassword = true,
            salt = "",
            iterations = 0,
            hash = "",
        )

        fun toJson(record: PrivacySourceRecord): String =
            json.encodeToString(serializer(), record)

        /** 严格解码：语法错误或缺必填字段返回 null；字段值非法的记录原样返回以便识别为受保护损坏。 */
        fun fromJson(raw: String): PrivacySourceRecord? =
            runCatching { json.decodeFromString(serializer(), raw) }.getOrNull()

        /** 解码单条存储值：任何解析失败都转成受保护损坏记录，绝不返回免密。 */
        fun parseOrCorrupted(raw: String): PrivacySourceRecord =
            fromJson(raw) ?: corrupted()
    }
}
