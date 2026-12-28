package com.dvplayer.data.trakt

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Trakt v2 的模型与纯解析 / 匹配规则。
 *
 * 语义与 macOS `Trakt.swift` / Windows `TraktClient.cs` 同一份口径；
 * 解析与裁决都不碰网络与 Android，方便单测（见 TraktModelsTest）。
 */

/** 登录换到的 token。refresh token 是单次的，刷新必须串行（见 [TraktClient]）。 */
@Serializable
data class TraktToken(
    val accessToken: String,
    val refreshToken: String,
    /** 过期时刻（Unix 秒）。 */
    val expiresAt: Long,
    val username: String? = null,
)

/** 设备码：给用户看的 8 位码 + 轮询用的 device_code。 */
data class TraktDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresIn: Long,
    /** 轮询间隔秒数；Trakt 给的最小值是 5，这里兜底到 2（与桌面同）。 */
    val interval: Long,
)

/** Trakt 上匹配到的一条片子 / 一部剧。落盘缓存键见 [TraktPrefs]。 */
@Serializable
data class TraktMatch(
    /** `movie` / `show` */
    val kind: String,
    val traktId: Int,
    val slug: String? = null,
    val title: String,
    val year: Int? = null,
) {
    /** Trakt 网页详情页（与 macOS `webURL` 同口径：movies / shows 路径段）。 */
    val webUrl: String?
        get() = slug?.takeIf { it.isNotBlank() }
            ?.let { "https://trakt.tv/${if (kind == "movie") "movies" else "shows"}/$it" }
}

/** Trakt 接口错误。文案与桌面端逐条对齐。 */
sealed class TraktError(message: String) : Exception(message) {
    data object NotConfigured : TraktError("没有 Trakt 应用凭据（设置 → Trakt 里填 Client ID / Secret）")
    data object NotLoggedIn : TraktError("还没连接 Trakt 账号")

    /** 用户还没在网页上确认：轮询方隔 interval 秒再来一次。 */
    data object DevicePending : TraktError("等待在网页上确认…")

    data object DeviceExpired : TraktError("设备码过期了，重新连接一次")
    data object DeviceDenied : TraktError("在网页上拒绝了授权")

    data class Http(val status: Int, val detail: String) : TraktError(
        if (detail.isEmpty()) "Trakt 返回 $status" else "Trakt 返回 $status：$detail",
    )
}

/** `/sync/playback` 里的一条。Trakt 只存百分比，没有绝对秒数。 */
data class TraktPlaybackEntry(
    val id: Int,
    /** 0–100 的百分比。 */
    val progress: Double,
    val kind: String,
    val traktId: Int,
    val season: Int? = null,
    val episode: Int? = null,
)

/** 搜索 / id 查询结果里裁决用得到的一条（解析后的最小投影）。 */
data class TraktSearchItem(
    val traktId: Int,
    val slug: String?,
    val title: String,
    val year: Int?,
)

/**
 * 搜索结果 → 条目的裁决（纯函数，与 macOS `TraktClient.match` / Windows
 * `MatchAsync` 同语义）：宁可没有也不挂错。
 *
 * - 片名去掉空白标点后完全一致：年份都有时最多差 1 年（首映年 vs 文件年份）
 *   才认；本地没年份也认。
 * - 标题对不上（中文片名在 Trakt 上显示成原名）：只按年份认第一条，且必须
 *   两边都有年份——没有年份的多结果无从判断，宁可不挂。
 * - 本地没有年份、搜索结果又只有一条：采用它（常见于刚上映的片子）。
 */
object TraktMatchRules {

    /** 片名比对：去掉空白和标点，全半角 / 大小写差异不影响（与桌面 normalized 同）。 */
    fun normalized(title: String): String =
        title.lowercase().filter { it.isLetterOrDigit() }

    /**
     * @param items 搜索接口给的前 N 条（已按相关度排序）
     * @param year 本地年份；null = 没有
     * @param normalizedTitle 本地片名的 [normalized] 结果
     * @return 裁决出的条目；null = 不挂
     */
    fun decide(items: List<TraktSearchItem>, year: Int?, normalizedTitle: String): TraktSearchItem? {
        // 第一轮：标题完全一致的优先（同名但年份对不上的跳过，后面的同名条目
        // 仍有机会，与桌面逐条循环的 continue 同语义）。
        for (item in items) {
            if (normalized(item.title) == normalizedTitle && yearWithinTolerance(item.year, year)) {
                return item
            }
        }
        // 第二轮：标题对不上（中文片名在 Trakt 上显示成原名）：只按年份认
        // 第一条，而且必须两边都有年份——没有年份的多结果无从判断，宁可不挂。
        if (year != null) {
            items.firstOrNull { it.year != null && kotlin.math.abs(it.year - year) <= 1 }
                ?.let { return it }
        }
        // 本地没有年份、搜索结果又只有一条：采用它（常见于刚上映的片子）。
        if (year == null && items.size == 1) return items[0]
        return null
    }

    /** 年份都有时最多差 1 年（首映年 vs 文件年份）；有一边没有算「不确定」。 */
    private fun yearWithinTolerance(itemYear: Int?, localYear: Int?): Boolean {
        if (itemYear == null || localYear == null) return true
        return kotlin.math.abs(itemYear - localYear) <= 1
    }
}

// ---------------------------------------------------------------- 纯解析

private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

/** 设备码响应（POST /oauth/device/code）。 */
fun parseDeviceCode(text: String): TraktDeviceCode {
    val root = json.parseToJsonElement(text).jsonObject
    val device = root["device_code"]?.jsonPrimitive?.content
    val user = root["user_code"]?.jsonPrimitive?.content
    val url = root["verification_url"]?.jsonPrimitive?.content
        ?: "https://trakt.tv/activate"
    if (device.isNullOrEmpty() || user.isNullOrEmpty()) {
        throw TraktError.Http(0, "设备码响应格式不对")
    }
    return TraktDeviceCode(
        deviceCode = device,
        userCode = user,
        verificationUrl = url,
        expiresIn = root["expires_in"]?.jsonPrimitive?.content?.toLongOrNull() ?: 600,
        interval = maxOf(2, root["interval"]?.jsonPrimitive?.content?.toLongOrNull() ?: 5),
    )
}

/**
 * token 响应（设备码换 token / 刷新）。[previousUsername] 是刷新前记下的
 * 用户名（token 响应里没有，刷新时要带过去）。
 */
fun parseTokenResponse(text: String, previousUsername: String? = null): TraktToken {
    val root = json.parseToJsonElement(text).jsonObject
    val access = root["access_token"]?.jsonPrimitive?.content
    val refresh = root["refresh_token"]?.jsonPrimitive?.content
    if (access.isNullOrEmpty() || refresh.isNullOrEmpty()) {
        throw TraktError.Http(0, "token 响应格式不对")
    }
    val expires = root["expires_in"]?.jsonPrimitive?.content?.toLongOrNull() ?: 7 * 24 * 3600
    val created = root["created_at"]?.jsonPrimitive?.content?.toLongOrNull()
        ?: (System.currentTimeMillis() / 1000)
    return TraktToken(
        accessToken = access,
        refreshToken = refresh,
        expiresAt = created + expires,
        username = previousUsername,
    )
}

/** `/users/settings` 里的用户名。 */
fun parseUsername(text: String): String? =
    json.parseToJsonElement(text).jsonObject["user"]?.jsonObject?.get("username")
        ?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }

/**
 * `/sync/playback` 响应 → 播放位置条目。解析不动的条目（缺 id / progress /
 * trakt id）直接跳过，与桌面 compactMap 同语义。
 */
fun parsePlaybackEntries(text: String): List<TraktPlaybackEntry> {
    // 响应不是 JSON / 结构不对：当作没有记录（与桌面 try? 同语义），
    // 续播合并拿不到 Trakt 进度就不合并，不报错打断详情页。
    val root = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
    val list = root as? JsonArray ?: return emptyList()
    return list.mapNotNull { element ->
        val row = element as? JsonObject ?: return@mapNotNull null
        val id = row["id"]?.jsonPrimitive?.content?.toIntOrNull() ?: return@mapNotNull null
        val progress = row["progress"]?.jsonPrimitive?.content?.toDoubleOrNull()
            ?: return@mapNotNull null
        val movie = row["movie"]?.jsonObject
        if (movie != null) {
            val trakt = movie["ids"]?.jsonObject?.get("trakt")?.jsonPrimitive?.content
                ?.toIntOrNull() ?: return@mapNotNull null
            return@mapNotNull TraktPlaybackEntry(id, progress, "movie", trakt)
        }
        val show = row["show"]?.jsonObject
        if (show != null) {
            val trakt = show["ids"]?.jsonObject?.get("trakt")?.jsonPrimitive?.content
                ?.toIntOrNull() ?: return@mapNotNull null
            val ep = row["episode"]?.jsonObject
            return@mapNotNull TraktPlaybackEntry(
                id = id,
                progress = progress,
                kind = "show",
                traktId = trakt,
                season = ep?.get("season")?.jsonPrimitive?.content?.toIntOrNull(),
                episode = ep?.get("number")?.jsonPrimitive?.content?.toIntOrNull(),
            )
        }
        null
    }
}

/**
 * 标题搜索 / id 查询响应 → 裁决用投影。搜索响应的每条是
 * `{"show"|"movie": {...}}` 包一层（id 查询带 type 参数时同构）；
 * 包层缺失时按平铺条目处理（与桌面 `entry[kind] as? ... ?? entry` 同）。
 */
fun parseSearchItems(text: String, kind: String): List<TraktSearchItem> {
    val root = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
    val list = root as? JsonArray ?: return emptyList()
    return list.mapNotNull { element ->
        val wrapper = element as? JsonObject ?: return@mapNotNull null
        val item = wrapper[kind]?.jsonObject ?: wrapper
        val ids = item["ids"]?.jsonObject ?: return@mapNotNull null
        val traktId = ids["trakt"]?.jsonPrimitive?.content?.toIntOrNull()
            ?: return@mapNotNull null
        val title = item["title"]?.jsonPrimitive?.content ?: return@mapNotNull null
        TraktSearchItem(
            traktId = traktId,
            slug = ids["slug"]?.jsonPrimitive?.content,
            title = title,
            year = item["year"]?.jsonPrimitive?.content?.toIntOrNull(),
        )
    }
}

/** 投影 → 缓存 / 业务用的 [TraktMatch]。 */
fun TraktSearchItem.toMatch(kind: String): TraktMatch =
    TraktMatch(kind = kind, traktId = traktId, slug = slug, title = title, year = year)

/**
 * 错误响应 → 交给 [TraktError.Http] 的详情文本：优先取 `error_description` /
 * `error` 字段，不是 JSON 就按原文；统一限长 200（与 Android 弹幕 / Windows
 * 同口径），服务器给的任意文本不原样进提示。body 为空返回空串，
 * [TraktError.Http] 会只报状态码。
 */
fun composeTraktErrorDetail(body: String): String {
    if (body.isBlank()) return ""
    var detail: String? = null
    runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        detail = root["error_description"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            ?: root["error"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
    }
    val cleaned = (detail ?: body).replace(Regex("[\r\n\t]+"), " ").trim()
    return if (cleaned.length > 200) cleaned.take(200) + "…" else cleaned
}