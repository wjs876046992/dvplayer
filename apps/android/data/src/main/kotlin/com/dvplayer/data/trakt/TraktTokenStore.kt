package com.dvplayer.data.trakt

import android.content.Context
import com.dvplayer.core.credential.CredentialStore
import kotlinx.serialization.json.Json

/**
 * Trakt token 的本地存储。
 *
 * token 等价于账号密码，不能明文进 SharedPreferences（`adb backup`、root、
 * 云备份都会把它捞出去）：走 [CredentialStore] 的 Keystore AES-256-GCM
 * 加密存储，与网盘 / 同步凭据同一套口径。解密失败（系统换了密钥、备份恢复
 * 到新机）[CredentialStore] 会自己清掉那条记录，这里当作未登录处理。
 */
class TraktTokenStore(context: Context) {

    companion object {
        /** Keystore 作用域：与网盘 / 同步凭据的 scope 前缀互不覆盖。 */
        const val SCOPE = "trakt://token"
    }

    private val credentials = CredentialStore(context.applicationContext)
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): TraktToken? {
        val stored = runCatching { credentials.loadSecret(SCOPE) }.getOrNull() ?: return null
        return runCatching { json.decodeFromString<TraktToken>(stored) }.getOrNull()
    }

    fun save(token: TraktToken): Boolean = runCatching {
        credentials.saveSecret(SCOPE, json.encodeToString(token))
    }.getOrDefault(false)

    fun clear() {
        runCatching { credentials.removeSecret(SCOPE) }
    }
}