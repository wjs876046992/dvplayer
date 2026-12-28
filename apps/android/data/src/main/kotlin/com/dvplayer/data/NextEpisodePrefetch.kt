package com.dvplayer.data

import com.dvplayer.core.PlaySource
import com.dvplayer.core.SourceConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * 下一集预加载（与桌面端 NextEpisodePrefetch 同一套语义）：本集快播完时提前把
 * 下一集的播放地址取好，再读一小段数据把连接和服务器会话热起来；真正切集时
 * [take] 直接吃缓存，省掉一次取地址的往返和首包的等待。
 *
 * 只预热、不预解码：切集仍走原来的 load 流程，预热失败或不命中也只是退回普通
 * 切集，不影响播放。开关在设置 → 播放 →「预加载下一集」（[PlaybackPrefs]），
 * 默认开（和桌面端一致）。
 */
object NextEpisodePrefetch {

    private const val TAG = "DvPrefetch"

    /** 剩余多少毫秒开始预取（桌面端 leadSeconds = 90）。 */
    const val LEAD_MS = 90_000L

    /** 缓存多久算过期：直链里的签名 / 会话可能失效，太旧就别用。 */
    private const val TTL_MS = 10 * 60_000L

    /** 同一集失败后多久内不再重试，避免反复打服务器。 */
    private const val FAILURE_BACKOFF_MS = 30_000L

    /** 预热读多少字节就断开：够让服务端把会话和文件头准备好。 */
    private const val WARM_BYTES = 512 * 1024

    /** 没有片尾标记时「起播前 3 秒不预取」的保护（同桌面端）。 */
    private const val MIN_REMAINING_MS = 3_000L

    /** 时间源（毫秒）；单测换掉它验 TTL / 退避。 */
    internal var nowMs: () -> Long = { System.currentTimeMillis() }

    private data class Entry(val source: PlaySource, val atMs: Long)

    private val gate = Any()
    private val cache = HashMap<String, Entry>()
    private val inFlight = HashSet<String>()
    private val failedAt = HashMap<String, Long>()
    private val clients = HashMap<String, OkHttpClient>()

    /**
     * 预取触发时机（纯函数，同桌面端 maybePrefetchNext）：返回要预取的下一集
     * 条目 id；null = 这次不预取。
     *
     * [outroStartMs] 是「跳过片尾」标记的片尾开始（null = 无标记 / 标记关闭）：
     * 设了标记到点就会跳到末尾接下一集，本集的实际剩余时长要按片尾起点算，
     * 不能按整片长（否则快进片尾的时候永远等不到提前量）。与桌面端同一套边界：
     * 贴着片头（≤1 秒）或片尾（离结束不到 1 秒）的标记当误触，忽略。
     */
    fun nextToPrefetch(
        enabled: Boolean,
        ended: Boolean,
        disc: Boolean,
        positionMs: Long,
        durationMs: Long,
        outroStartMs: Long?,
        nextItemId: String?,
    ): String? {
        if (!enabled || ended || disc) return null
        val next = nextItemId?.takeIf { it.isNotBlank() } ?: return null
        // 时长未知 / 还没起播：不预取（剩余时长算不出来）。
        if (durationMs <= 0 || positionMs <= 0) return null
        val outro = outroStartMs?.takeIf { it > 1_000 && it < durationMs - 1_000 }
        val remaining = (outro ?: durationMs) - positionMs
        if (remaining > LEAD_MS) return null
        // 没有片尾标记时保留「起播前 3 秒不预取」的保护；有标记且已经播进
        // 片尾，说明马上就会跳走，这时立刻取。
        if (outro == null && remaining < MIN_REMAINING_MS) return null
        return next
    }

    /** 取缓存（取走即删）：命中说明这一集已经在后台取好地址了；过期的删掉不返回。 */
    fun take(itemId: String): PlaySource? = synchronized(gate) {
        val entry = cache.remove(itemId) ?: return@synchronized null
        if (nowMs() - entry.atMs >= TTL_MS) null else entry.source
    }

    /**
     * 这一集现在能不能发起预取：不在缓存、不在途、不在失败退避里。
     * 只是给调用方省掉空跑的协程；[prefetch] 内部还会做权威检查。
     */
    fun canStart(itemId: String): Boolean = synchronized(gate) {
        if (cache.containsKey(itemId) || inFlight.contains(itemId)) return@synchronized false
        val failed = failedAt[itemId] ?: return@synchronized true
        nowMs() - failed >= FAILURE_BACKOFF_MS
    }

    /**
     * 后台预取：解析地址 → 预热一小段数据 → 写缓存。同一集只跑一份；失败
     * 30 秒内不再试。网盘直链只在用户明确点播放时解析（[isCloud] 由调用方按
     * [isCloudItemId] 判定），预加载不替网盘取链 / 暖连接。
     *
     * [resolve] 由调用方提供（手机走播放页借用的 hub，TV 走仓库）；[warm]
     * 默认真发 HTTP，单测可换。返回是否真的执行了这次预取。
     */
    suspend fun prefetch(
        itemId: String,
        isCloud: Boolean,
        resolve: suspend () -> PlaySource,
        warm: (PlaySource) -> Int = { warmHttp(it) },
    ): Boolean {
        if (itemId.isBlank() || isCloud) return false
        synchronized(gate) {
            if (cache.containsKey(itemId) || !inFlight.add(itemId)) return false
            val failed = failedAt[itemId]
            if (failed != null && nowMs() - failed < FAILURE_BACKOFF_MS) {
                inFlight.remove(itemId)
                return false
            }
        }
        val started = nowMs()
        try {
            val source = withContext(Dispatchers.IO) { resolve() }
            val read = withContext(Dispatchers.IO) { warm(source) }
            if (read < 0) {
                markFailed(itemId)
                android.util.Log.w(TAG, "预热失败：$itemId")
                return false
            }
            synchronized(gate) { cache[itemId] = Entry(source, nowMs()) }
            android.util.Log.i(TAG, "预取就绪：$itemId bytes=$read ms=${nowMs() - started}")
            return true
        } catch (err: CancellationException) {
            throw err
        } catch (err: Exception) {
            markFailed(itemId)
            android.util.Log.w(TAG, "预取失败：$itemId ${err.message}")
            return false
        } finally {
            synchronized(gate) { inFlight.remove(itemId) }
        }
    }

    /** 退出播放页时清掉：地址和服务器会话都别留着（同桌面端关窗）。 */
    fun clear() = synchronized(gate) {
        cache.clear()
        failedAt.clear()
    }

    /**
     * 这个条目的源是不是网盘（p115 / quark）：网盘直链只在用户明确点播放时
     * 解析，预加载不代取消（同桌面端 isCloudItem）。
     */
    fun isCloudItemId(itemId: String, configs: List<SourceConfig>): Boolean {
        val sourceId = itemId.substringBefore(':', "")
        if (sourceId.isEmpty()) return false
        val kind = configs.firstOrNull { it.id == sourceId }?.kind ?: return false
        return kind.equals("p115", true) || kind.equals("quark", true)
    }

    private fun markFailed(itemId: String) = synchronized(gate) {
        failedAt[itemId] = nowMs()
    }

    // ---------------------------------------------------------------- 预热

    /**
     * 读一小段数据把连接 / 服务端会话热起来。返回读到的字节数；不需要预热
     * （本地文件 / 原盘 / 非 HTTP 地址）返回 0，失败返回 -1（同桌面端）。
     * 服务端忽略 Range 返回整部时，读够就断开，不把整片拉下来。
     */
    internal fun warmHttp(source: PlaySource): Int {
        if (source.disc) return 0
        val url = source.url
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return 0
        val request = Request.Builder()
            .url(url)
            // 只要开头一段：服务端支持 Range 就精确；不支持我们读够就断。
            .header("Range", "bytes=0-${WARM_BYTES - 1}")
            .apply { source.headers.forEach { header(it.name, it.value) } }
            .build()
        client(source.proxy).newCall(request).execute().use { response ->
            if (response.code !in 200..399) return -1
            val body = response.body ?: return 0
            var total = 0
            body.byteStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (total < WARM_BYTES) {
                    val read = input.read(buffer, 0, minOf(buffer.size, WARM_BYTES - total))
                    if (read <= 0) break
                    total += read
                }
            }
            return total
        }
    }

    /** 预热客户端按代理复用：服务器设了 HTTP 代理时预热请求也要走它，否则连不上。 */
    private fun client(proxy: String): OkHttpClient = synchronized(gate) {
        clients.getOrPut(proxy) {
            val builder = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
            proxyOf(proxy)?.let { builder.proxy(it) }
            builder.build()
        }
    }

    /** 代理地址 → HTTP 代理；空 / 非 http 代理返回 null（同桌面端只支持 http 代理）。 */
    private fun proxyOf(raw: String): Proxy? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val withScheme = if (value.contains("://")) value else "http://$value"
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
        if (!uri.scheme.equals("http", true)) return null
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 8080
        return Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
    }
}