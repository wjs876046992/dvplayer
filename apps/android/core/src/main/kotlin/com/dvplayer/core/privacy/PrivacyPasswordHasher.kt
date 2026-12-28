package com.dvplayer.core.privacy

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 隐私密码的纯 JVM 盐哈希与常量时间校验。
 *
 * 只依赖 JDK（`MessageDigest` / `SecureRandom`），不触碰 Android 或 Compose，
 * 便于在 minSdk 23 与 JVM 单测里直接运行。算法为迭代 SHA-256：首轮对
 * `salt || password` 求摘要，之后每轮对上一轮 32 字节摘要继续求 SHA-256，
 * 共 [iterations] 轮。哈希比较走 [MessageDigest.isEqual]。
 */
object PrivacyPasswordHasher {
    const val DEFAULT_ITERATIONS: Int = 100_000
    const val SALT_BYTES: Int = 16
    const val HASH_BYTES: Int = 32

    private val secureRandom = SecureRandom()
    private val hexDigits = "0123456789abcdef".toCharArray()

    /** 生成 16 字节随机盐的 32 位小写 hex。 */
    fun generateSalt(): String {
        val bytes = ByteArray(SALT_BYTES)
        secureRandom.nextBytes(bytes)
        return toHex(bytes)
    }

    /**
     * 计算 [password] 在 [saltHex] 下迭代 [iterations] 轮的 SHA-256 hex。
     * [iterations] 至少为 1；记录层负责约束其业务合法区间。
     */
    fun hash(password: String, saltHex: String, iterations: Int = DEFAULT_ITERATIONS): String =
        toHex(digest(password, saltHex, iterations))

    /** 常量时间校验；盐/哈希格式非法或轮数非法一律返回 false。 */
    fun verify(password: String, saltHex: String, iterations: Int, expectedHashHex: String): Boolean {
        if (iterations < 1) return false
        val expected = fromHex(expectedHashHex) ?: return false
        if (expected.size != HASH_BYTES) return false
        return try {
            MessageDigest.isEqual(digest(password, saltHex, iterations), expected)
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private fun digest(password: String, saltHex: String, iterations: Int): ByteArray {
        require(iterations >= 1) { "iterations must be positive" }
        val salt = fromHex(saltHex) ?: throw IllegalArgumentException("salt is not hex")
        require(salt.size == SALT_BYTES) { "salt must be 16 bytes" }
        val md = MessageDigest.getInstance("SHA-256")
        var out = md.digest(salt + password.toByteArray(Charsets.UTF_8))
        repeat(iterations - 1) { out = md.digest(out) }
        return out
    }

    fun toHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xff
            chars[i * 2] = hexDigits[v ushr 4]
            chars[i * 2 + 1] = hexDigits[v and 0x0f]
        }
        return String(chars)
    }

    /** 严格 hex 解码：长度必须为偶数且只含 0-9/a-f/A-F，否则返回 null。 */
    fun fromHex(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = hexCharValue(hex[i * 2]) ?: return null
            val lo = hexCharValue(hex[i * 2 + 1]) ?: return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun hexCharValue(c: Char): Int? = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> null
    }
}
