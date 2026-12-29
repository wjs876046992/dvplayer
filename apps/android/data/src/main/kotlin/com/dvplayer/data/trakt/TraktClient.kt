package com.dvplayer.data.trakt

import android.content.Context
import android.util.Log
import com.dvplayer.data.runCatchingNoCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Trakt v2 客户端：设备码登录、token 刷新、搜索匹配、scrobble、
 * 评分 / 收藏 / 待看、跨设备续播（playback）读取。
 *
 * 语义与 macOS `TraktClient`（actor）/ Windows `TraktClient` 同一份口径：
 * - token 刷新是单次的（refresh token 只能用一次），设置页和详情页同时
 *   请求时不能各刷各的——刷新全程在 [refreshLock] 里串行；
 * - access token 过期 / 被吊销（401）强制刷新后重试一次；
 * - 匹配宁可没有也不挂错：id 优先（TMDB / IMDb），再片名 + 年份，
 *   裁决规则见 [TraktMatchRules]；匹配结果落盘，重启不重搜；
 * - playback 列表 5 分钟内复用一次（Trakt 没有「写 playback」接口，
 *   观看位置由 scrobble 维护，这里只负责读）。
 *
 * 播放上报（scrobble）的接线在播放会话层；本客户端先把接口语义备齐。
 */
class TraktClient private constructor(context: Context) {

    companion object {
        private const val TAG = "DvTrakt"
        private const val BASE = "https://api.trakt.tv"

        /** 全量缓存（评分 / 待看 / 收藏）与 playback 列表的复用窗口。 */
        private const val CACHE_TTL_MS = 300_000L

        @Volatile
        private var instance: TraktClient? = null

        /**
         * 进程级单例：token 刷新、匹配缓存、playback 缓存都要跨页面共享
         * 同一份状态（与 macOS `TraktClient.shared` 同构）。
         */
        fun shared(context: Context): TraktClient =
            instance ?: synchronized(this) {
                instance ?: TraktClient(context.applicationContext).also { instance = it }
            }
    }

    private val appContext = context.applicationContext

    /** 本地偏好（凭据覆盖 / 匹配缓存）；设置页读写走同一实例，改动即时生效。 */
    val prefs = TraktPrefs(appContext)
    private val tokens = TraktTokenStore(appContext)
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** token 刷新串行锁：refresh token 单次有效，并发刷新会把对方刷失效。 */
    private val refreshLock = Mutex()

    /** 匹配缓存：懒加载 + 变更落盘（键规则见 [match]）。 */
    private val matchGate = Any()
    private var matches: MutableMap<String, TraktMatch>? = null

    /** playback 列表缓存（5 分钟）。 */
    private val playbackGate = Any()
    private var playbackCache: Pair<Long, List<TraktPlaybackEntry>>? = null

    /** 全量缓存（评分 / 待看 / 收藏），键 `kind:traktId`；登出即清。 */
    private val listGate = Any()
    private var ratings: Map<String, Int> = emptyMap()
    private var ratingsAt = 0L
    private var watchlist: Set<String> = emptySet()
    private var watchlistAt = 0L
    private var collection: Set<String> = emptySet()
    private var collectionAt = 0L

    // —— 状态 ——

    /** 有没有存着 token（不管过没过期；过期会在使用时刷新）。 */
    fun isLoggedIn(): Boolean = runCatching { tokens.load() != null }.getOrDefault(false)

    /** 当前登录的用户名；没登录 / 还没补到名字为 null。 */
    fun currentUsername(): String? = runCatching { tokens.load()?.username }.getOrNull()

    /** 生效凭据；null = 没有（设置页要显示自建应用输入框）。 */
    fun credentials(): TraktCredentials? = prefs.credentialsOrNull

    fun isConfigured(): Boolean = prefs.isConfigured

    /** 换账号 / 改凭据后调一下：全量缓存是账号维度的，不能串。 */
    fun invalidateCaches() {
        synchronized(listGate) {
            ratings = emptyMap()
            ratingsAt = 0
            watchlist = emptySet()
            watchlistAt = 0
            collection = emptySet()
            collectionAt = 0
        }
    }

    // —— 设备码登录 ——

    suspend fun startDeviceLogin(): TraktDeviceCode = withContext(Dispatchers.IO) {
        val creds = requireCredentials()
        val text = send(
            method = "POST",
            path = "/oauth/device/code",
            body = buildJsonObject { put("client_id", creds.clientId) },
            authorized = false,
        )
        parseDeviceCode(text)
    }

    /**
     * 轮询一次：用户还没在网页上确认时抛 [TraktError.DevicePending]，
     * UI 隔 `interval` 秒再来；成功后 token 落盘。
     */
    suspend fun pollDeviceToken(device: TraktDeviceCode): TraktToken = withContext(Dispatchers.IO) {
        val creds = requireCredentials()
        val body = buildJsonObject {
            put("code", device.deviceCode)
            put("client_id", creds.clientId)
            if (creds.clientSecret.isNotEmpty()) put("client_secret", creds.clientSecret)
        }
        try {
            val text = send("POST", "/oauth/device/token", body, authorized = false)
            val fresh = parseTokenResponse(text)
            tokens.save(fresh)
            invalidateCaches()
            Log.i(TAG, "Trakt 已连接")
            fresh
        } catch (e: TraktError.Http) {
            throw when (e.status) {
                400 -> TraktError.DevicePending
                404, 410 -> TraktError.DeviceExpired
                418 -> TraktError.DeviceDenied
                else -> e
            }
        }
    }

    /** 登录成功后补一次用户名（设备码响应里没有）。 */
    suspend fun rememberUsername() {
        val current = tokens.load() ?: return
        if (!current.username.isNullOrBlank()) return
        val name = runCatchingNoCancellation {
            val text = send("GET", "/users/settings")
            parseUsername(text)
        }.getOrNull() ?: return
        tokens.save(current.copy(username = name))
    }

    /** 断开：先试着让服务端作废 token（网络不通也照样清本地），再清本地。 */
    suspend fun logOut() = withContext(Dispatchers.IO) {
        val current = runCatching { tokens.load() }.getOrNull()
        if (current != null) {
            val creds = runCatching { requireCredentials() }.getOrNull()
            runCatchingNoCancellation {
                send(
                    "POST",
                    "/oauth/revoke",
                    buildJsonObject {
                        put("token", current.accessToken)
                        if (creds != null) {
                            put("client_id", creds.clientId)
                            if (creds.clientSecret.isNotEmpty()) {
                                put("client_secret", creds.clientSecret)
                            }
                        }
                    },
                    authorized = false,
                )
            }
        }
        tokens.clear()
        invalidateCaches()
        Log.i(TAG, "Trakt 已断开")
        Unit
    }

    // —— 匹配 ——

    /**
     * 在 Trakt 里找条目：先用库里的 TMDB / IMDb id 精确查（刮削记下的 id
     * 不会和别的片子撞名），都没有（或查不到）再按片名 + 年份搜。
     * 裁决规则见 [TraktMatchRules.decide]；结果按 id / 片名落盘缓存。
     *
     * @param title 片名（先过 [cleanTraktTitle] 清洗再传）
     * @param year 年份；null = 本地没有
     * @param series 剧集（show）还是电影（movie）
     */
    suspend fun match(
        title: String,
        year: Int?,
        series: Boolean,
        tmdbId: String? = null,
        imdbId: String? = null,
    ): TraktMatch? = withContext(Dispatchers.IO) {
        val kind = if (series) "show" else "movie"
        val cache = matchesLocked()

        // id 优先：Emby / Jellyfin 刮削时记下的 id 不会和别的片子撞名。
        for ((type, raw) in listOf("tmdb" to tmdbId, "imdb" to imdbId)) {
            val value = raw?.trim().orEmpty()
            if (value.isEmpty()) continue
            val key = "$kind|$type|$value"
            synchronized(matchGate) { cache[key]?.let { return@withContext it } }
            val found = runCatchingNoCancellation { findById(kind, type, value) }.getOrNull()
            if (found != null) {
                synchronized(matchGate) {
                    cache[key] = found
                    prefs.saveMatches(cache)
                }
                return@withContext found
            }
        }

        val cleaned = cleanTraktTitle(title)
        val key = "$kind|${TraktMatchRules.normalized(cleaned)}|${year ?: 0}"
        synchronized(matchGate) { cache[key]?.let { return@withContext it } }

        // 不用 years 参数：Trakt 的年份有时和文件里的差一年，交给本地判断更稳。
        // 搜索是公开端点：没登录也能按标题找条目（scrobble 才需要 token）。
        val query = "?query=${java.net.URLEncoder.encode(cleaned, "UTF-8")}&limit=10"
        val path = if (series) "/search/show$query" else "/search/movie$query"
        val text = runCatchingNoCancellation { send("GET", path) }.getOrNull()
            ?: return@withContext null
        val items = parseSearchItems(text, kind)
        val decided = TraktMatchRules.decide(items, year, TraktMatchRules.normalized(cleaned))
            ?.toMatch(kind)
        if (decided != null) {
            synchronized(matchGate) {
                cache[key] = decided
                prefs.saveMatches(cache)
            }
        }
        decided
    }

    /** `/search/tmdb/{id}?type=show` 这类 id 查询：id 唯一，取第一条。 */
    private suspend fun findById(kind: String, type: String, value: String): TraktMatch? {
        val text = send("GET", "/search/$type/$value?type=$kind")
        return parseSearchItems(text, kind).firstOrNull()?.toMatch(kind)
    }

    private fun matchesLocked(): MutableMap<String, TraktMatch> =
        matches ?: synchronized(matchGate) {
            matches ?: prefs.loadMatches().also { matches = it }
        }

    // —— 评分 / 收藏 / 待看 ——

    suspend fun rating(kind: String, traktId: Int): Int? = ratingMap()["$kind:$traktId"]

    /** [value] 为 null = 清除评分。 */
    suspend fun setRating(value: Int?, kind: String, traktId: Int) = withContext(Dispatchers.IO) {
        val noun = if (kind == "movie") "movies" else "shows"
        val entry = buildJsonObject {
            put("ids", buildJsonObject { put("trakt", traktId) })
            if (value != null) put("rating", value)
        }
        val path = if (value == null) "/sync/ratings/remove" else "/sync/ratings"
        send("POST", path, buildJsonObject { putJsonArray(noun) { add(entry) } })
        synchronized(listGate) { ratingsAt = 0 }
        Unit
    }

    suspend fun isInWatchlist(kind: String, traktId: Int): Boolean =
        watchlistSet().contains("$kind:$traktId")

    suspend fun setWatchlist(on: Boolean, kind: String, traktId: Int) =
        setListEntry(on, "/sync/watchlist", "/sync/watchlist/remove", kind, traktId)

    suspend fun isInCollection(kind: String, traktId: Int): Boolean =
        collectionSet().contains("$kind:$traktId")

    suspend fun setCollection(on: Boolean, kind: String, traktId: Int) =
        setListEntry(on, "/sync/collection", "/sync/collection/remove", kind, traktId)

    private suspend fun setListEntry(
        on: Boolean,
        addPath: String,
        removePath: String,
        kind: String,
        traktId: Int,
    ) = withContext(Dispatchers.IO) {
        val noun = if (kind == "movie") "movies" else "shows"
        val entry = buildJsonObject {
            put("ids", buildJsonObject { put("trakt", traktId) })
        }
        // 待看 / 收藏的 body 是「名词 → 二维数组」（与桌面同构）。
        val body = buildJsonObject {
            putJsonArray(noun) { add(buildJsonArray { add(entry) }) }
        }
        send("POST", if (on) addPath else removePath, body)
        synchronized(listGate) {
            if (addPath == "/sync/watchlist") watchlistAt = 0 else collectionAt = 0
        }
        Unit
    }

    // —— scrobble（播放上报） ——

    /**
     * `action` = start / pause / stop；[progress] 是 0–100 的百分比
     * （夹到 0.1–100：0 会被 Trakt 当无效值）。剧集带 season / episode
     * （缺省按 1，与桌面同）。
     */
    suspend fun scrobble(
        action: String,
        match: TraktMatch,
        season: Int?,
        episode: Int?,
        progress: Double,
    ) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            val ids = buildJsonObject { put("ids", buildJsonObject { put("trakt", match.traktId) }) }
            if (match.kind == "movie") {
                put("movie", ids)
            } else {
                put("show", ids)
                put("episode", buildJsonObject {
                    put("season", season ?: 1)
                    put("number", episode ?: 1)
                })
            }
            put("progress", progress.coerceIn(0.1, 100.0))
        }
        send("POST", "/scrobble/$action", body)
        Unit
    }

    // —— playback（跨设备续播） ——

    /**
     * 同一条目在 Trakt 上的「看到哪」（0–1）；没有记录或 ≤0 返回 null。
     * 电影按 traktId 找；剧集还要季 / 集号对上。列表 5 分钟内复用一次。
     */
    suspend fun playbackProgress(
        match: TraktMatch,
        season: Int?,
        episode: Int?,
    ): Double? {
        val entries = playbackEntries()
        val entry = if (match.kind == "movie") {
            entries.firstOrNull { it.kind == "movie" && it.traktId == match.traktId }
        } else {
            entries.firstOrNull {
                it.kind == "show" && it.traktId == match.traktId &&
                    it.season == season && it.episode == episode
            }
        } ?: return null
        if (entry.progress <= 0.0) return null
        return minOf(1.0, entry.progress / 100.0)
    }

    private suspend fun playbackEntries(): List<TraktPlaybackEntry> {
        val cached = synchronized(playbackGate) {
            playbackCache?.takeIf { System.currentTimeMillis() - it.first < CACHE_TTL_MS }?.second
        }
        if (cached != null) return cached
        val text = runCatchingNoCancellation { send("GET", "/sync/playback") }.getOrNull()
        if (text == null) {
            Log.w(TAG, "playback 列表读取失败")
            return emptyList()
        }
        val entries = runCatching { parsePlaybackEntries(text) }.getOrElse {
            Log.w(TAG, "playback 列表解析失败：${it.message}")
            emptyList()
        }
        synchronized(playbackGate) {
            playbackCache = System.currentTimeMillis() to entries
        }
        return entries
    }

    // —— 全量缓存 ——

    private suspend fun ratingMap(): Map<String, Int> {
        val cached = synchronized(listGate) {
            if (System.currentTimeMillis() - ratingsAt < CACHE_TTL_MS) ratings else null
        }
        if (cached != null) return cached
        var map = emptyMap<String, Int>()
        for ((kind, path) in listOf(
            "movie" to "/sync/ratings/movies",
            "show" to "/sync/ratings/shows",
        )) {
            val text = runCatchingNoCancellation { send("GET", path) }.getOrNull() ?: continue
            val list = runCatching { json.parseToJsonElement(text) as? JsonArray }
                .getOrNull() ?: continue
            for (element in list) {
                val row = element as? JsonObject ?: continue
                val rating = (row["rating"] as? JsonPrimitive)?.content?.toIntOrNull() ?: continue
                val item = row[kind]?.jsonObjectOrNull() ?: continue
                val id = (item["ids"]?.jsonObjectOrNull()?.get("trakt") as? JsonPrimitive)
                    ?.content?.toIntOrNull() ?: continue
                map = map + ("$kind:$id" to rating)
            }
        }
        synchronized(listGate) {
            ratings = map
            ratingsAt = System.currentTimeMillis()
        }
        return map
    }

    private suspend fun watchlistSet(): Set<String> {
        val cached = synchronized(listGate) {
            if (System.currentTimeMillis() - watchlistAt < CACHE_TTL_MS) watchlist else null
        }
        if (cached != null) return cached
        val set = idSet(
            listOf(
                "movie" to "/sync/watchlist/movies",
                "show" to "/sync/watchlist/shows",
            ),
        )
        synchronized(listGate) {
            watchlist = set
            watchlistAt = System.currentTimeMillis()
        }
        return set
    }

    private suspend fun collectionSet(): Set<String> {
        val cached = synchronized(listGate) {
            if (System.currentTimeMillis() - collectionAt < CACHE_TTL_MS) collection else null
        }
        if (cached != null) return cached
        val set = idSet(
            listOf(
                "movie" to "/sync/collection/movies",
                "show" to "/sync/collection/shows",
            ),
        )
        synchronized(listGate) {
            collection = set
            collectionAt = System.currentTimeMillis()
        }
        return set
    }

    private suspend fun idSet(kindsAndPaths: List<Pair<String, String>>): Set<String> {
        var set = emptySet<String>()
        for ((kind, path) in kindsAndPaths) {
            val text = runCatchingNoCancellation { send("GET", path) }.getOrNull() ?: continue
            val list = runCatching { json.parseToJsonElement(text) as? JsonArray }
                .getOrNull() ?: continue
            for (element in list) {
                val row = element as? JsonObject ?: continue
                val item = row[kind]?.jsonObjectOrNull() ?: continue
                val id = (item["ids"]?.jsonObjectOrNull()?.get("trakt") as? JsonPrimitive)
                    ?.content?.toIntOrNull() ?: continue
                set = set + "$kind:$id"
            }
        }
        return set
    }

    // —— 请求 ——

    private fun requireCredentials(): TraktCredentials =
        prefs.credentialsOrNull ?: throw TraktError.NotConfigured

    /**
     * 统一请求：带上 Trakt 要求的头；[authorized] 时先取有效 token。
     * access token 过期 / 被吊销（401）强制刷新后重试一次。
     * OkHttp 的 execute 是阻塞的，整段放 IO 线程。
     */
    private suspend fun send(
        method: String,
        path: String,
        body: JsonObject? = null,
        authorized: Boolean = true,
        retryAuth: Boolean = true,
    ): String = withContext(Dispatchers.IO) {
        val creds = requireCredentials()
        val url = (BASE + path).toHttpUrl()
        val builder = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("trakt-api-version", "2")
            .header("trakt-api-key", creds.clientId)
            .header("User-Agent", "DVPlayer/1.0")
        if (body != null) {
            builder.header("Content-Type", "application/json")
                .method(method, body.toString().toRequestBody("application/json".toMediaType()))
        }
        if (authorized) {
            builder.header("Authorization", "Bearer ${validToken().accessToken}")
        }

        http.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            // access token 过期 / 被吊销：强制刷新后重试一次。
            if (response.code == 401 && authorized && retryAuth) {
                validToken(force = true)
                return@withContext send(method, path, body, authorized, retryAuth = false)
            }
            if (!response.isSuccessful) {
                throw TraktError.Http(response.code, composeTraktErrorDetail(text))
            }
            text
        }
    }

    /**
     * 有效 token：没过期直接给；快过期（<1 小时）在 [refreshLock] 里刷新。
     * 锁内二次检查：并发的另一个请求可能已经刷完，别把单次有效的
     * refresh token 用两次。
     */
    private suspend fun validToken(force: Boolean = false): TraktToken {
        val current = tokens.load() ?: throw TraktError.NotLoggedIn
        if (!force && current.expiresAt > System.currentTimeMillis() / 1000 + 3600) {
            return current
        }
        return refreshLock.withLock {
            val fresh = tokens.load() ?: throw TraktError.NotLoggedIn
            if (!force && fresh.expiresAt > System.currentTimeMillis() / 1000 + 3600) {
                return@withLock fresh
            }
            refresh(fresh)
        }
    }

    private suspend fun refresh(current: TraktToken): TraktToken {
        val creds = requireCredentials()
        val body = buildJsonObject {
            put("refresh_token", current.refreshToken)
            put("client_id", creds.clientId)
            put("grant_type", "refresh_token")
            // 设备码应用没有 redirect uri，Trakt 要求这个固定值。
            put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob")
            if (creds.clientSecret.isNotEmpty()) put("client_secret", creds.clientSecret)
        }
        val text = send("POST", "/oauth/token", body, authorized = false)
        val fresh = parseTokenResponse(text, previousUsername = current.username)
        tokens.save(fresh)
        return fresh
    }
}

private fun JsonElement.jsonObjectOrNull(): JsonObject? = this as? JsonObject

/**
 * 匹配前的标题清洗（与桌面 `MediaText.clean` 同语义）：去掉尾巴上的
 * 「 - SKIT」这类分组标记和「（76集）」集数标记；清完为空就原样返回。
 */
fun cleanTraktTitle(raw: String?): String {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return ""
    var cleaned = text.replace(Regex("""\s+-\s+[A-Za-z0-9@]+$"""), "")
    cleaned = cleaned.replace(Regex("""\s*[（(]\s*\d{1,4}\s*集\s*[)）]"""), "")
    return cleaned.trim().ifEmpty { text }
}