package com.dvplayer.data.download

import android.util.Log
import com.dvplayer.core.PlaySource
import com.dvplayer.data.DvRepository
import com.dvplayer.design.DvToasts
import com.dvplayer.design.DvToastDuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 媒体下载管理器（进程级单例）：详情页把「可直取的播放地址」交给它排队下载，
 * 文件落进仓库的下载目录（[DvRepository.downloadsDir]）后由仓库登记成
 * 本地源库条目，即可像本地视频一样播放。
 *
 * 队列并发 1：大文件下载吃带宽也吃服务器，串行最稳；任务按入队顺序跑。
 * 失败重试带断点续传：`.part` 保留在目录里，重试时带 Range 接着传；
 * 服务器不支持 Range（回 200）就截断从头下。取消会删掉 `.part`。
 *
 * 状态走 Compose snapshot（与 [DvRepository] 同一口径），界面直接观察
 * [tasks]；完成 / 失败弹应用内通知（[DvToasts]）。
 *
 * 下载跑在应用进程里：应用被杀任务就停（重进应用后在任务里点重试续传），
 * 不做前台服务——最小形态。
 */
object MediaDownloadManager {

    private const val TAG = "DvDownload"

    /** 单块读缓冲：64KB，与下一集预热的读法一致。 */
    private const val CHUNK = 64 * 1024

    private val _tasks = androidx.compose.runtime.mutableStateListOf<DownloadTask>()

    /** 任务列表（入队序追加；界面要倒序展示自己排）。写入有锁保护。 */
    val tasks: List<DownloadTask> get() = _tasks

    private val gate = Any()
    private val queue = ArrayDeque<String>()
    private var pumpJob: Job? = null

    /** 正在跑的任务：当前 OkHttp 调用（取消用）、取消标志与断点文件路径。 */
    private val activeCall = AtomicReference<Call?>(null)
    private val activeCanceled = AtomicBoolean(false)
    private val activePartPath = AtomicReference<String?>(null)
    private var activeItemId: String? = null

    private var repo: DvRepository? = null

    /** 进程级后台作用域：队列泵与「完成后入库」都挂在这。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 时间源；单测换掉它。 */
    internal var nowMs: () -> Long = { System.currentTimeMillis() }

    /** 装仓库引用：PhoneApp 启动时调一次。 */
    fun install(repository: DvRepository) {
        repo = repository
        // 下载副本持久索引跟着装：重启 / 断网后「原源优先本地副本」仍成立。
        DownloadIndex.install(repository.androidContext)
    }

    /** 某条目的任务（没有返回 null）。 */
    fun taskOf(itemId: String): DownloadTask? = _tasks.firstOrNull { it.itemId == itemId }

    /** 入队结果：界面据此给提示。 */
    enum class EnqueueResult {
        /** 已入队 / 已开始。 */
        STARTED,

        /** 已在队列或正在下载：不重复入队。 */
        ALREADY_ACTIVE,

        /** 之前已下载完成：不重复下载（要重下先在任务里删文件）。 */
        ALREADY_DONE,

        /** 管理器还没装好（理论到不了界面这一步）。 */
        NOT_READY,
    }

    /**
     * 入队一个下载任务。同一 [itemId] 只保留一个任务：进行中再入队返回
     * [EnqueueResult.ALREADY_ACTIVE]；已完成返回 [EnqueueResult.ALREADY_DONE]。
     * 失败 / 取消的任务重新入队即重试（`.part` 在就续传）。
     */
    fun enqueue(itemId: String, title: String): EnqueueResult {
        if (itemId.isBlank()) return EnqueueResult.NOT_READY
        if (repo == null) return EnqueueResult.NOT_READY
        synchronized(gate) {
            val existing = _tasks.firstOrNull { it.itemId == itemId }
            when (existing?.status) {
                DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING -> return EnqueueResult.ALREADY_ACTIVE
                DownloadStatus.DONE -> return EnqueueResult.ALREADY_DONE
                else -> Unit
            }
            val task = DownloadTask(
                itemId = itemId,
                title = title.ifBlank { itemId },
                status = DownloadStatus.QUEUED,
                updatedAt = nowMs(),
            )
            // 进程重启后内存任务表没了：持久索引里副本还在就不再重下（省流量）。
            if (existing == null && DownloadIndex.localCopyFor(itemId)) {
                return EnqueueResult.ALREADY_DONE
            }
            if (existing == null) _tasks.add(task) else replaceTask(task)
            queue.addLast(itemId)
        }
        pump()
        return EnqueueResult.STARTED
    }

    /**
     * 取消：排队中的直接摘掉；下载中的断掉连接、由跑任务的协程删 `.part` 落状态。
     * 状态在锁内复查——runTask 拿到泵出的条目后也在锁内把 QUEUED 原子翻成
     * DOWNLOADING，不能依赖锁外读到的旧状态，否则刚取消的排队任务还会被泵起来跑。
     */
    fun cancel(itemId: String) {
        val call = synchronized(gate) {
            val task = taskOf(itemId) ?: return
            when (task.status) {
                DownloadStatus.QUEUED -> {
                    queue.remove(itemId)
                    updateTask(itemId) { it.copy(status = DownloadStatus.CANCELED, updatedAt = nowMs()) }
                    null
                }
                DownloadStatus.DOWNLOADING -> {
                    if (activeItemId == itemId) {
                        activeCanceled.set(true)
                        activeCall.get()
                    } else {
                        null
                    }
                }
                else -> null
            }
        }
        // OkHttp 的 cancel 放锁外调（只是置标志，不需要持锁）。
        call?.cancel()
    }

    /** 重试失败 / 已取消的任务：重新入队（`.part` 在就续传）。 */
    fun retry(itemId: String) {
        val task = taskOf(itemId) ?: return
        if (task.status == DownloadStatus.FAILED || task.status == DownloadStatus.CANCELED) {
            enqueue(itemId, task.title)
        }
    }

    /**
     * 删除已完成任务的文件并移出列表；文件删了库里的条目要跟着消失，
     * 所以删完后台重扫一次下载源。
     */
    fun deleteCompleted(itemId: String) {
        val task = taskOf(itemId) ?: return
        if (task.status != DownloadStatus.DONE) return
        task.filePath?.let { path ->
            runCatching { File(path).delete() }
                .onFailure { Log.w(TAG, "删除下载文件失败：$path ${it.message}") }
        }
        DownloadIndex.remove(itemId)
        synchronized(gate) { _tasks.removeAll { it.itemId == itemId } }
        val repository = repo
        if (repository != null) {
            scope.launch {
                runCatching { repository.reconnect(DvRepository.DOWNLOADS_SOURCE_ID) }
            }
        }
    }

    /**
     * 清掉已完成 / 失败 / 已取消的任务（进行中的不动）。已完成任务的
     * 文件保留（它们已是媒体库内容）；失败 / 取消的连 `.part` 一起删。
     */
    fun clearFinished() {
        val leftovers = synchronized(gate) {
            val removed = _tasks.filter { !it.isActive }
            _tasks.removeAll { !it.isActive }
            removed
        }
        for (task in leftovers) {
            if (task.status == DownloadStatus.FAILED || task.status == DownloadStatus.CANCELED) {
                task.partPath?.let { path -> runCatching { File(path).delete() } }
            }
        }
    }

    // ---------------------------------------------------------------- 队列

    /** 推动队列：同一时刻只有一条泵在跑，串行消费。 */
    private fun pump() {
        synchronized(gate) {
            if (pumpJob?.isActive == true) return
            pumpJob = scope.launch {
                while (true) {
                    val itemId = synchronized(gate) { queue.removeFirstOrNull() } ?: break
                    if (taskOf(itemId) == null) continue // 排队期间被删了
                    runTask(itemId)
                }
            }
        }
    }

    /**
     * 跑一个任务：解析播放地址 → 裁决 → 下载（带鉴权头 / 代理 / 续传）→
     * 落盘改名 → 交仓库登记入库。任何一步失败都落成 FAILED（带人话原因），
     * 取消落 CANCELED 并删 `.part`。
     */
    private suspend fun runTask(itemId: String) {
        val repository = repo ?: return
        // 锁内原子交接：仍是 QUEUED 才开跑。cancel() 的排队分支持同一把锁，
        // 两边互斥——排队期间被取消的任务不会被泵出来继续执行。
        synchronized(gate) {
            if (taskOf(itemId)?.status != DownloadStatus.QUEUED) return
            activeItemId = itemId
            activeCanceled.set(false)
            updateTask(itemId) {
                it.copy(status = DownloadStatus.DOWNLOADING, error = null, updatedAt = nowMs())
            }
        }
        val estimator = SpeedEstimator()
        try {
            val source = withContext(Dispatchers.IO) { repository.playSource(itemId) }
            if (!MediaDownloadPolicy.isDownloadablePlaySource(source)) {
                fail(itemId, "该媒体不支持直接下载")
                return
            }
            download(source, repository, estimator)
        } catch (err: CancellationException) {
            if (activeCanceled.get()) {
                finishCanceled(itemId)
            } else {
                throw err
            }
        } catch (err: Exception) {
            if (activeCanceled.get()) {
                finishCanceled(itemId)
            } else {
                Log.w(TAG, "下载失败：$itemId ${err.message}")
                fail(itemId, err.message ?: "下载失败")
            }
        } finally {
            activeCall.set(null)
            activePartPath.set(null)
            activeItemId = null
            activeCanceled.set(false)
        }
    }

    /** 真正的下载：发请求、拿头定文件名、流式落盘、改名、入库。 */
    private suspend fun download(
        source: PlaySource,
        repository: DvRepository,
        estimator: SpeedEstimator,
    ) {
        val itemId = source.itemId
        val dir = repository.downloadsDir
        if (!dir.exists() && !dir.mkdirs()) {
            fail(itemId, "下载目录不可用：${dir.absolutePath}")
            return
        }
        // 临时 .part 名带条目短哈希：同标题的不同条目不会写串。
        val base = MediaDownloadPolicy.sanitizeDownloadTitle(source.title.ifBlank { itemId })
            .ifBlank { "item" }
        val provisionalExt = MediaDownloadPolicy.extensionFromUrl(source.url) ?: "mp4"
        val partFile = File(dir, "$base.${hashTag(itemId)}.$provisionalExt.part")

        // 416 = 断点过期（.part 比服务器上的文件还长：源文件被改过，或 .part
        // 已完整但上次没来得及改名）。删掉 .part 从头再请求一次；再回 416
        // 就是服务器异常，直接报错——不然重试会永远绕回这里。
        var resumeAllowed = true
        while (true) {
            val resumeFrom = if (resumeAllowed && partFile.exists()) partFile.length() else 0L
            val request = Request.Builder()
                .url(source.url)
                .apply {
                    source.headers.forEach { header(it.name, it.value) }
                    // 有断点就带 Range 接着传；服务器不理会 Range 回 200 时从头下。
                    if (resumeFrom > 0) header("Range", "bytes=$resumeFrom-")
                }
                .build()
            val call = client(source.proxy).newCall(request)
            activeCall.set(call)

            val executed = withContext(Dispatchers.IO) { runCatching { call.execute() } }
            activeCall.set(null)
            val resp = executed.getOrNull()
            if (resp == null) {
                val err = executed.exceptionOrNull()
                if (activeCanceled.get()) {
                    runCatching { partFile.delete() }
                    finishCanceled(itemId)
                } else {
                    fail(itemId, "连接失败：${err?.message ?: "网络错误"}")
                }
                return
            }

            resp.use { r ->
                if (r.code == 416 && resumeAllowed && resumeFrom > 0) {
                    runCatching { partFile.delete() }
                    resumeAllowed = false
                    return@use // 断点过期：丢掉 .part，不带 Range 重新请求。
                }
                if (r.code !in 200..299) {
                    fail(itemId, "服务器返回 HTTP ${r.code}")
                    return
                }
            // 最终文件名：URL 后缀 → Content-Type → Content-Disposition → mp4。
            val finalName = MediaDownloadPolicy.downloadFileName(
                title = source.title.ifBlank { itemId },
                url = source.url,
                contentType = r.header("Content-Type"),
                disposition = r.header("Content-Disposition"),
                fallback = itemId,
            )
            val finalFile = File(dir, finalName)
            // 已经下过（重复入队 / 重试前文件已在）：不重复传，直接按完成收尾。
            if (finalFile.exists() && finalFile.length() > 0) {
                done(itemId, finalFile)
                return
            }
            // 后缀和临时名不一致时把 .part 挪成与最终名配套的名字。
            val finalPart = File(dir, "$finalName.part")
            var part = partFile
            if (finalPart.absolutePath != partFile.absolutePath) {
                if (partFile.exists()) {
                    runCatching { partFile.renameTo(finalPart) }
                }
                part = if (finalPart.exists()) finalPart else partFile
            }
            activePartPath.set(part.absolutePath)
            // 续传起点：206 才有「接着传」；200 是全量，截断从头写。
            val resumed = if (r.code == 206 && part.exists()) part.length() else 0L
            if (r.code == 206 && !part.exists()) {
                fail(itemId, "续传状态异常，请重试")
                return
            }
            val contentLength = r.body?.contentLength() ?: -1L
            val total = if (contentLength >= 0) resumed + contentLength else null

            // 先把断点 / 总量亮出来（进度条立刻有形态），再开始流式读。
            updateTask(itemId) {
                it.copy(bytesDone = resumed, bytesTotal = total, updatedAt = nowMs())
            }

            var lastPublish = nowMs()
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    streamBody(r, part, resumed, total, estimator) { doneBytes, totalBytes, speed ->
                        val now = nowMs()
                        if (DownloadProgressPacing.shouldPublish(now, lastPublish, false)) {
                            lastPublish = now
                            updateTask(itemId) {
                                it.copy(
                                    bytesDone = doneBytes,
                                    bytesTotal = totalBytes,
                                    speedBps = speed,
                                    updatedAt = now,
                                )
                            }
                        }
                    }
                }
            }
            val outcome = written.exceptionOrNull()
            if (outcome != null) {
                if (activeCanceled.get() || outcome is CancellationException) {
                    runCatching { part.delete() }
                    finishCanceled(itemId)
                } else {
                    // .part 留着：重试带 Range 续传。
                    fail(itemId, "下载中断：${outcome.message ?: "网络错误"}（重试可续传）")
                }
                return
            }
            val bytes = written.getOrNull() ?: 0L
            // 大小核对：知道总长却没下够 = 不完整，留 .part 给重试续传。
            if (total != null && bytes < total) {
                fail(
                    itemId,
                    "下载不完整（${MediaDownloadPolicy.formatBytes(bytes)} / " +
                        "${MediaDownloadPolicy.formatBytes(total)}），重试可续传",
                )
                return
            }
            if (!part.renameTo(finalFile)) {
                fail(itemId, "保存文件失败：${finalFile.absolutePath}")
                return
            }
                done(itemId, finalFile)
            }
            // return@use（416 断点过期）走到这里：回循环头重新请求。
        }
    }

    /**
     * 流式读响应体写进 `.part`。返回累计写入字节数（含续传起点）。
     * 进度回调在 IO 线程按节流调；取消标志置位即停（OkHttp 调用被 cancel
     * 后 read 会抛 IOException，同样走取消收尾）。
     */
    private fun streamBody(
        response: Response,
        part: File,
        resumed: Long,
        total: Long?,
        estimator: SpeedEstimator,
        onProgress: (doneBytes: Long, totalBytes: Long?, speed: Double) -> Unit,
    ): Long {
        val body = response.body ?: return resumed
        var done = resumed
        val raf = RandomAccessFile(part, "rw")
        try {
            if (resumed == 0L) raf.setLength(0) // 服务器忽略 Range 回全量：截断旧内容
            raf.seek(done)
            val buffer = ByteArray(CHUNK)
            body.byteStream().use { input ->
                while (true) {
                    if (activeCanceled.get()) throw CancellationException("canceled")
                    val read = input.read(buffer, 0, CHUNK)
                    if (read < 0) break
                    if (read == 0) continue
                    raf.write(buffer, 0, read)
                    done += read
                    val speed = estimator.sample(nowMs(), done)
                    onProgress(done, total, speed)
                }
            }
            raf.fd.sync()
        } finally {
            runCatching { raf.close() }
        }
        onProgress(done, total, estimator.bytesPerSecond)
        return done
    }

    // ---------------------------------------------------------------- 状态收尾

    /**
     * 完成：文件已落盘，先落 DONE；入库登记（建 / 重扫下载源）放后台跑，
     * 登记失败再翻成 FAILED——文件在，重试只补登记这一步。
     */
    private fun done(itemId: String, file: File) {
        updateTask(itemId) {
            it.copy(
                status = DownloadStatus.DONE,
                filePath = file.absolutePath,
                partPath = null,
                error = null,
                updatedAt = nowMs(),
            )
        }
        // 种持久索引：播放页「本地副本优先」靠这条记录跨进程生效（入库登记
        // 失败也种——文件在盘上就能本地播，登记只影响媒体库浏览）。
        DownloadIndex.record(itemId, file.absolutePath, taskOf(itemId)?.title.orEmpty())
        val repository = repo
        if (repository == null) return
        scope.launch {
            val ok = runCatching { repository.registerDownloadedFile(file) }.getOrDefault(false)
            if (!ok) {
                Log.w(TAG, "下载完成但入库失败：${file.absolutePath}")
                updateTask(itemId) {
                    it.copy(
                        status = DownloadStatus.FAILED,
                        error = "已下载，但入库失败；点重试重新入库",
                        updatedAt = nowMs(),
                    )
                }
                DvToasts.show("下载完成，但入库失败：${file.name}", DvToastDuration.LONG_MS)
            } else {
                DvToasts.show("下载完成：${file.name}")
            }
        }
    }

    private fun finishCanceled(itemId: String) {
        updateTask(itemId) {
            it.copy(status = DownloadStatus.CANCELED, speedBps = 0.0, updatedAt = nowMs())
        }
    }

    private fun fail(itemId: String, message: String) {
        Log.w(TAG, "下载失败：$itemId $message")
        updateTask(itemId) {
            it.copy(
                status = DownloadStatus.FAILED,
                error = message,
                speedBps = 0.0,
                // 断点文件路径记在任务上：清理任务时连它一起删。
                partPath = activePartPath.get() ?: it.partPath,
                updatedAt = nowMs(),
            )
        }
        DvToasts.show("下载失败：$message", DvToastDuration.LONG_MS)
    }

    private fun updateTask(itemId: String, transform: (DownloadTask) -> DownloadTask) {
        synchronized(gate) {
            val index = _tasks.indexOfFirst { it.itemId == itemId }
            if (index >= 0) _tasks[index] = transform(_tasks[index])
        }
    }

    private fun replaceTask(task: DownloadTask) {
        val index = _tasks.indexOfFirst { it.itemId == task.itemId }
        if (index >= 0) _tasks[index] = task else _tasks.add(task)
    }

    // ---------------------------------------------------------------- 网络

    private val clients = HashMap<String, OkHttpClient>()

    /** 下载客户端按代理复用（与下一集预热同一做法）：源配了代理就走它。 */
    private fun client(proxy: String): OkHttpClient = synchronized(gate) {
        clients.getOrPut(proxy) {
            val builder = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                // 流式下载按「每块读」计时：60 秒读不到下一块才算断。
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
            proxyOf(proxy)?.let { builder.proxy(it) }
            builder.build()
        }
    }

    /**
     * 代理地址 → HTTP 代理；空 / 非 http 代理返回 null。
     * 与 [com.dvplayer.data.NextEpisodePrefetch] 的预热同口径（只支持 http 代理）。
     */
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

    /** 条目 id 的短哈希：临时 .part 名里区分同标题的不同条目。 */
    internal fun hashTag(itemId: String): String {
        val hash = itemId.hashCode().toULong().toString(16)
        return hash.takeLast(8).padStart(8, '0')
    }
}