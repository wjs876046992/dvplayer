package com.dvplayer.data.trakt

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dvplayer.core.credential.CredentialStore
import kotlinx.serialization.json.Json

/**
 * Trakt 的本地偏好：设置页填的应用凭据覆盖 + 匹配缓存。
 *
 * Client Secret 与 token 一样按凭据口径走 Keystore（[CredentialStore]，
 * 网盘凭据同一套）；Client ID 只是应用标识，普通 SharedPreferences 存。
 * 匹配缓存落盘 `trakt-matches.json`（与桌面端同名同语义）：搜索结果按
 * 「id / 片名+年份」记下来，重启后不用重搜。
 */
class TraktPrefs(context: Context) {

    companion object {
        private const val FILE = "dv_trakt"
        private const val KEY_CLIENT_ID = "client_id"
        private const val KEY_SCROBBLE = "scrobble_enabled"
        private const val SECRET_CLIENT = "trakt://client_secret"
        private const val MATCHES_FILE = "trakt-matches.json"
    }

    private val appContext = context.applicationContext
    private val sp = appContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val credentials = CredentialStore(appContext)

    /** 设置页里填的 Client ID；空 = 用打包注入的内置值。 */
    var clientIdOverride by mutableStateOf(sp.getString(KEY_CLIENT_ID, "").orEmpty())
        private set

    /** 设置页里填的 Client Secret；空 = 用打包注入的内置值。 */
    var clientSecretOverride by mutableStateOf(loadSecret())
        private set

    /** 最终生效的凭据：覆盖值优先，其次内置值；null = 这个构建 / 设置都没有。 */
    val credentialsOrNull: TraktCredentials?
        get() = TraktAccess.resolve(clientIdOverride, clientSecretOverride)

    val isConfigured: Boolean get() = credentialsOrNull != null

    /**
     * 播放中自动 scrobble 的总开关（默认开，与桌面端 `traktEnabled ?? true`
     * 同口径）。关掉后播放会话不再向 Trakt 上报观看记录。
     * 播放会话在创建时读一次（同桌面端：播放中改动不热切换）。
     */
    var scrobbleEnabled by mutableStateOf(sp.getBoolean(KEY_SCROBBLE, true))
        private set

    /** 设置页切换总开关；落盘并同步到本页实例（设置页与播放页共用单例 prefs）。
     * 命名走 [PlaybackPrefs.chooseAutoNext] 一族的 choose* 惯例——属性
     * `scrobbleEnabled` 的 setter 已占掉 `setScrobbleEnabled` 的 JVM 签名。 */
    fun chooseScrobbleEnabled(on: Boolean) {
        sp.edit().putBoolean(KEY_SCROBBLE, on).apply()
        scrobbleEnabled = on
    }

    /** 设置页保存凭据输入；空串 = 清除覆盖、回内置值。Secret 写安全存储。 */
    fun saveCredentials(clientId: String, clientSecret: String): Boolean {
        val cleanId = clientId.trim()
        val cleanSecret = clientSecret.trim()
        val secretWritten = if (cleanSecret.isEmpty()) {
            runCatching { credentials.removeSecret(SECRET_CLIENT) }.isSuccess
        } else {
            runCatching { credentials.saveSecret(SECRET_CLIENT, cleanSecret) }.getOrDefault(false)
        }
        if (cleanSecret.isNotEmpty() && !secretWritten) return false
        sp.edit().putString(KEY_CLIENT_ID, cleanId).apply()
        clientIdOverride = cleanId
        clientSecretOverride = cleanSecret
        return true
    }

    private fun loadSecret(): String =
        runCatching { credentials.loadSecret(SECRET_CLIENT) }.getOrNull().orEmpty()

    // —— 匹配缓存 ——

    private val matchesFile = java.io.File(appContext.filesDir, MATCHES_FILE)

    private val json = Json { ignoreUnknownKeys = true }

    /** 读匹配缓存；文件缺失 / 损坏回空表（缓存丢了重搜就是，不报错）。 */
    fun loadMatches(): MutableMap<String, TraktMatch> {
        val text = runCatching { matchesFile.readText() }.getOrNull() ?: return mutableMapOf()
        return runCatching { json.decodeFromString<Map<String, TraktMatch>>(text).toMutableMap() }
            .getOrNull() ?: mutableMapOf()
    }

    /** 写匹配缓存；写失败只丢缓存，不影响功能。 */
    fun saveMatches(matches: Map<String, TraktMatch>) {
        runCatching { matchesFile.writeText(json.encodeToString(matches)) }
    }
}