package com.dvplayer.data.trakt

/**
 * Trakt 应用凭据（Client ID / Secret）的解析入口。
 *
 * 与弹幕凭据同一套注入方式：打包时由各 app 模块的 `build.gradle.kts` 从
 * 本地密钥文件（默认 `~/.config/dvplayer/trakt.env`）读出，写进 BuildConfig；
 * app 启动时调 [initBuiltIn] 交给数据层。仓库和 APK 源码里都不出现默认值，
 * 用户也不用申请：设备码流程里 client id 只标明「哪个应用在请求」，
 * token 是用户自己的。
 *
 * 取值顺序（与桌面端一致）：设置页里填的值优先，其次打包注入的内置值。
 * 都没有 = 这个构建不带 Trakt，设置页显示自建应用的输入框。
 */
object TraktAccess {

    @Volatile
    private var builtInId = ""

    @Volatile
    private var builtInSecret = ""

    /** app 启动时调一次（MainActivity.onCreate）；空串 = 这个构建没带凭据。 */
    fun initBuiltIn(clientId: String, clientSecret: String) {
        builtInId = clientId.trim()
        builtInSecret = clientSecret.trim()
    }

    /** 打包有没有注入内置凭据。 */
    fun hasBuiltIn(): Boolean = builtInId.isNotEmpty()

    /** 内置 Client ID（设置页凭据输入框的占位提示用，不给 Secret）。 */
    fun builtInClientId(): String = builtInId

    /**
     * 最终生效的凭据：[overrideId] / [overrideSecret]（设置页填的）优先，
     * 空则退回内置值。返回 null = 没有凭据。
     */
    fun resolve(overrideId: String?, overrideSecret: String?): TraktCredentials? {
        val id = overrideId?.trim()?.ifEmpty { null } ?: builtInId.ifEmpty { null }
        if (id == null) return null
        val secret = overrideSecret?.trim()?.ifEmpty { null } ?: builtInSecret
        return TraktCredentials(clientId = id, clientSecret = secret)
    }
}

/** 生效中的应用凭据。PKCE 应用没有 secret（空串）。 */
data class TraktCredentials(val clientId: String, val clientSecret: String)