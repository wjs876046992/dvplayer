package com.dvplayer.data.download

import com.dvplayer.core.PlaySource

/**
 * 媒体下载的裁决与文件命名口径（纯函数，单测直接钉住）。
 *
 * 哪些源能下载：emby / jellyfin / fnos / plex / custom 的播放地址是
 * 「带鉴权头的单文件 HTTP 直链」（核心 [PlaySource.isDirect]），可以直接
 * HTTP GET 取回整个文件。排除的几类：
 * - `strm`：指向外部地址的指针文件，本身不是可下载媒体；
 * - `local`：文件已经在设备上，没有下载语义；
 * - `p115` / `quark`：网盘签名直链时效短、风控多，另走网盘自己的流程；
 * - `iptv`：直播流不是文件。
 *
 * 源类型放行之外还要看具体播放地址：必须是 http(s)、非原盘、且不是
 * m3u8 / mpd 这类播放列表（列表不是单文件，下载没有意义）。custom 源里
 * 走本地媒体会话代理的地址 `isDirect` 为 false，也被这条挡住。
 */
object MediaDownloadPolicy {

    /** 允许下载的源类型（与 [com.dvplayer.ui.phone.data.SourceKindCatalog] 的 id 一致）。 */
    val downloadableSourceKinds: Set<String> = setOf("emby", "jellyfin", "fnos", "plex", "custom")

    /** 本地源扫描认得的视频后缀（与核心 `sources/local.rs` 的 VIDEO_EXTS 对齐）。 */
    val videoExtensions: Set<String> = setOf(
        "mkv", "mp4", "m4v", "ts", "m2ts", "m2t", "avi", "mov", "wmv", "flv",
        "webm", "rmvb", "rm", "mpg", "mpeg", "iso", "vob", "mts",
    )

    /** 这个源类型允不允许下载。 */
    fun canDownloadSourceKind(kind: String?): Boolean {
        val normalized = kind?.trim()?.lowercase() ?: return false
        return normalized in downloadableSourceKinds
    }

    /** 播放地址是不是播放列表（HLS / DASH）：不是单文件，不给下载。 */
    fun isPlaylistUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".mpd")
    }

    /**
     * 这条播放地址能不能直接下载成文件：直连、非原盘、http(s)、非播放列表。
     * 源类型那关由 [canDownloadSourceKind] 在调用方先过；这里兜地址本身的形态。
     */
    fun isDownloadablePlaySource(source: PlaySource): Boolean {
        if (!source.isDirect || source.disc) return false
        val url = source.url.trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
        return !isPlaylistUrl(url)
    }

    /**
     * 下载钮文案。内存任务表是首选真相；进程重启后表空、但持久索引说副本还在
     * （文件实存）时同样显示「已下载」——按钮状态与播放副本优先 / 下载条目跳回
     * 原源详情共用一份持久真相，不再出现「副本在、重启后按钮却回到下载」。
     */
    fun downloadButtonLabel(
        taskStatus: DownloadStatus?,
        taskPercent: Int?,
        hasLocalCopy: Boolean,
    ): String = when (taskStatus) {
        DownloadStatus.QUEUED -> "排队中"
        DownloadStatus.DOWNLOADING -> taskPercent?.let { "$it%" } ?: "下载中"
        DownloadStatus.DONE -> "已下载"
        DownloadStatus.FAILED -> "重试"
        // 已取消 / 无任务（进程重启后表空）：回落持久索引的副本存在性。
        DownloadStatus.CANCELED, null -> if (hasLocalCopy) "已下载" else "下载"
    }

    /**
     * 下载钮是否 active（主题色圆底）。与 [downloadButtonLabel] 同源同口径：
     * 内存任务表优先（下载中 / 排队中 / 已完成都亮）；无任务或已取消（进程
     * 重启后表空等）回落持久索引的副本存在性——副本在盘上同样是用户已达成的
     * 状态，不能因内存表没了就把钮打回灰色。
     */
    fun downloadButtonActive(
        taskStatus: DownloadStatus?,
        hasLocalCopy: Boolean,
    ): Boolean = when (taskStatus) {
        DownloadStatus.DOWNLOADING,
        DownloadStatus.QUEUED,
        DownloadStatus.DONE,
        -> true

        DownloadStatus.FAILED -> false
        DownloadStatus.CANCELED, null -> hasLocalCopy
    }

    // ---------------------------------------------------------------- 文件名

    /**
     * 条目标题 → 安全文件名：去掉路径分隔符与保留字符、压掉多余空白、
     * 首尾的点与空格（Windows / Android 都不喜欢），截到 [maxChars]。
     * 清洗后为空返回空串，由调用方换兜底名。
     */
    fun sanitizeDownloadTitle(title: String?, maxChars: Int = 100): String {
        val cleaned = title.orEmpty()
            .replace(Regex("[\\\\/:*?\"<>|\u0000-\u001f]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
        if (cleaned.isEmpty()) return ""
        return if (cleaned.length <= maxChars) cleaned else cleaned.take(maxChars).trimEnd()
    }

    /** URL 路径里的视频后缀（只认白名单内的）；没有返回 null。 */
    fun extensionFromUrl(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#')
        val segment = path.substringAfterLast('/', "")
        val dot = segment.lastIndexOf('.')
        if (dot <= 0 || dot == segment.length - 1) return null
        val ext = segment.substring(dot + 1).lowercase()
        return ext.takeIf { it in videoExtensions }
    }

    /**
     * Content-Type → 后缀。常见视频容器都给了映射；不认识（含
     * application/octet-stream）返回 null，让后面的来源接着兜底。
     */
    fun extensionFromContentType(contentType: String?): String? {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return null
        return when (mime) {
            "video/mp4", "video/x-m4v" -> "mp4"
            "video/quicktime" -> "mov"
            "video/x-matroska", "video/mkv" -> "mkv"
            "video/webm" -> "webm"
            "video/x-flv" -> "flv"
            "video/x-msvideo", "video/avi" -> "avi"
            "video/mp2t", "video/mp2ts" -> "ts"
            "video/x-ms-wmv" -> "wmv"
            "video/mpeg" -> "mpeg"
            else -> null
        }
    }

    /**
     * Content-Disposition 里的文件名后缀：先认 RFC 5987 的 `filename*`，
     * 再退回普通 `filename`。取不到或后缀不在视频白名单返回 null。
     */
    fun extensionFromContentDisposition(header: String?): String? {
        val raw = header?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val star = Regex("filename\\*\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE).find(raw)
        val plain = Regex("(?:^|;\\s*)filename\\s*=\\s*\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(raw)
        val candidates = listOfNotNull(
            star?.groupValues?.get(1)?.trim()?.trim('"'),
            plain?.groupValues?.get(1)?.trim(),
        )
        for (candidate in candidates) {
            // filename* 可能带语言前缀：UTF-8''name.mkv。
            val name = candidate.substringAfter("''", candidate).trim().trim('"')
            val segment = name.substringAfterLast('/', name).substringAfterLast('\\', name)
            val dot = segment.lastIndexOf('.')
            if (dot <= 0) continue
            val ext = segment.substring(dot + 1).lowercase()
            if (ext in videoExtensions) return ext
        }
        return null
    }

    /** 后缀兜底：URL → Content-Type → Content-Disposition，都没有按 mp4。 */
    fun resolveDownloadExtension(url: String, contentType: String?, disposition: String?): String {
        return extensionFromUrl(url)
            ?: extensionFromContentType(contentType)
            ?: extensionFromContentDisposition(disposition)
            ?: "mp4"
    }

    /**
     * 下载完成的最终文件名：`<清洗后的标题>.<后缀>`。标题清洗后为空时用
     * [fallback]（调用方一般传条目 id 的短哈希，保证不重名也不空名）。
     */
    fun downloadFileName(title: String?, url: String, contentType: String?, disposition: String?, fallback: String): String {
        val base = sanitizeDownloadTitle(title).ifBlank { sanitizeDownloadTitle(fallback).ifBlank { "download" } }
        val ext = resolveDownloadExtension(url, contentType, disposition)
        return "$base.$ext"
    }

    // ---------------------------------------------------------------- 展示

    /** 字节数 → 人话（B / KB / MB / GB，一位小数；<1000 不带小数）。 */
    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "0 B"
        if (bytes < 1000) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes / 1000.0
        var unit = 0
        while (value >= 1000.0 && unit < units.lastIndex) {
            value /= 1000.0
            unit++
        }
        return String.format(java.util.Locale.US, "%.1f %s", value, units[unit])
    }

    /** 字节/秒 → 人话速度；0 或负数返回空串（界面隐藏速度位）。 */
    fun formatSpeed(bytesPerSecond: Double): String {
        if (bytesPerSecond <= 0.0 || bytesPerSecond.isNaN() || bytesPerSecond.isInfinite()) return ""
        return "${formatBytes(bytesPerSecond.toLong())}/s"
    }

    /**
     * 下载进度百分比：总大小未知（分块编码）返回 null，界面走不确定进度；
     * 已知时夹在 0..100 取整。
     */
    fun progressPercent(bytesDone: Long, bytesTotal: Long?): Int? {
        if (bytesTotal == null || bytesTotal <= 0) return null
        val percent = bytesDone.toDouble() / bytesTotal * 100.0
        return percent.coerceIn(0.0, 100.0).toInt()
    }
}