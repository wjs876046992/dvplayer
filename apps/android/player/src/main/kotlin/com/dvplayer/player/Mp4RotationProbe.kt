package com.dvplayer.player

import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.math.abs
import kotlin.math.atan2

/**
 * MP4 / MOV 容器旋转探测：起播前直接读 `tkhd` 的 Display Matrix，得到与内核、
 * 解码器都无关的「权威旋转角」。
 *
 * 为什么要在 app 侧自己读 tkhd：旋转元数据唯一的容器来源是视频轨 `tkhd` 的
 * Display Matrix。Media3 的 `Mp4Extractor` 虽然也解析 tkhd，但它只识别 2.16 定点
 * （±0x00010000）写法的矩阵；手机拍摄 / ffmpeg 默认按 ISO BMFF 的 2.30 定点
 * （±0x40000000）写 90°/270° 旋转，这类矩阵会被漏判成 0，解码器又普遍不兑现
 * `KEY_ROTATION`，于是内核报出的 `VideoSize` 是未旋转的横屏尺寸，竖屏内容被误判
 * 成横屏。这里不依赖任何解码器 / 内核行为，直接按字节解析，两种定点写法都认。
 *
 * 探测失败、非 MP4、矩阵不是整 90° 倍旋转时返回 null（调用方维持原有判定，
 * 不引入新的误判面）。
 */
object Mp4RotationProbe {

    private const val TAG = "DvRotation"

    /** 探测结果：旋转角（度，0/90/180/270）+ 视频轨编码宽高（tkhd 16.16 定点还原）。 */
    data class Info(
        val rotationDegrees: Int?,
        val codedWidth: Int?,
        val codedHeight: Int?,
    )

    /** 探测不到（非 MP4 / 读不动 / 非整 90° 旋转）时的空结果。 */
    val UNKNOWN = Info(null, null, null)

    /** 「整 90° 旋转」的容差（度）：真实片源矩阵可能有轻微非正交，给一点余量。 */
    private const val QUARTER_TURN_TOLERANCE_DEG = 5.0

    /** tkhd 宽高 16.16 定点还原成像素后的合法上限（超过视为脏数据）。 */
    private const val MAX_DIMENSION = 16384

    /** 本地文件最多读这么多 moov 字节找视频轨（tkhd 都在 moov 前部，够用）。 */
    private const val LOCAL_MOOV_CAP = 512 * 1024

    /** HTTP 源读头部这么多字节找 moov（与 [MatroskaProbe] 同量级）。 */
    private const val HTTP_HEAD_BYTES = 256 * 1024

    /**
     * 探测片源旋转。[url] 为本地路径或 http(s) 地址；[headers] / [allowSelfSigned]
     * 与播放链路同一套（网络源鉴权头）。任何异常都收敛成 [UNKNOWN]，不抛出。
     */
    fun probe(
        url: String,
        headers: List<Pair<String, String>> = emptyList(),
        allowSelfSigned: Boolean = true,
    ): Info = try {
        if (!url.contains("://")) {
            probeLocal(File(url))
        } else {
            probeHttp(url, headers, allowSelfSigned)
        }
    } catch (t: Throwable) {
        Log.w(TAG, "旋转探测失败：$url", t)
        UNKNOWN
    }

    /**
     * 解析一个 `tkhd` box 的 body（不含 8 字节 box 头）：读 Display Matrix 与
     * 16.16 定点宽高，算出旋转角与编码宽高。矩阵不是整 90° 倍旋转、或数据不足时
     * 返回 [UNKNOWN]。
     */
    internal fun parseTkhdBody(body: ByteArray, len: Int): Info {
        if (len < 1) return UNKNOWN
        val version = body[0].toInt() and 0xFF
        // v0：version/flags(4) + 时间/trackID/reserved/duration(20) + reserved/layer/
        //     altGroup/volume/reserved(16) = 40 字节后是 matrix(36) + width/height(8)。
        // v1：creation/modification/duration 改 64 位，52 字节后是 matrix + width/height。
        val matrixAt = if (version == 1) 52 else 40
        val whAt = matrixAt + 36
        if (len < whAt + 8) return UNKNOWN
        val matrix = IntArray(9) { readIntBe(body, matrixAt + it * 4) }
        val rotation = quarterTurnRotation(matrix) ?: return UNKNOWN
        val w = (readUnsignedIntBe(body, whAt) / 65536).toInt()
        val h = (readUnsignedIntBe(body, whAt + 4) / 65536).toInt()
        val codedW = w.takeIf { it in 1 until MAX_DIMENSION }
        val codedH = h.takeIf { it in 1 until MAX_DIMENSION }
        return Info(rotation, codedW, codedH)
    }

    /**
     * 由 2x2 子矩阵 [[a, b], [c, d]] 判定旋转角。旋转矩阵对缩放不敏感，直接对原始
     * 定点整数取 `atan2(c, a)`（比值与定点位数无关），再吸附到最近的 90° 倍角；
     * 吸附误差超出容差说明不是整 90° 旋转（或矩阵异常），返回 null。
     *
     * 2.30 定点（±0x40000000）与 2.16 定点（±0x00010000）两种写法都覆盖：atan2 只
     * 看分量比值，单位「1.0」写成哪个量级都不影响角度。
     */
    internal fun quarterTurnRotation(matrix: IntArray): Int? {
        if (matrix.size < 9) return null
        val a = matrix[0].toDouble()
        val c = matrix[3].toDouble()
        if (a == 0.0 && c == 0.0) return null
        val theta = Math.toDegrees(atan2(c, a))
        val nearest = Math.round(theta / 90.0) * 90.0
        if (abs(theta - nearest) >= QUARTER_TURN_TOLERANCE_DEG) return null
        return (((nearest.toLong() % 360) + 360) % 360).toInt()
    }

    /**
     * 在一段字节里找视频轨的 `tkhd` body。按 box 树遍历：顶层遇 `moov` 下钻，遇
     * `trak` 解析（取 `tkhd` body + `mdia/hdlr` handler），handler 为 `vide` 的那条
     *  trak 即视频轨。buffer 既可以是完整文件（含 ftyp/moov/mdat），也可以直接是
     *  moov 的 body（mvhd/trak/...）。找不到返回 null。
     */
    internal fun scanVideoTkhd(buf: ByteArray, len: Int): ByteArray? {
        val video = scanForVideoTkhd(buf, 0, len, 0)
        return video
    }

    /** 遍历 box 找视频轨 tkhd body；[depth] 限制嵌套深度防畸形文件死循环。 */
    private fun scanForVideoTkhd(buf: ByteArray, start: Int, end: Int, depth: Int): ByteArray? {
        if (depth > 8) return null
        var pos = start
        while (pos + 8 <= end) {
            val size = readU32At(buf, pos, end) ?: return null
            val type = readType(buf, pos + 4)
            var bodyStart = pos + 8
            val boxEnd: Long
            when {
                size == 0L -> boxEnd = end.toLong()
                size == 1L -> {
                    // 64 位 largesize：body 从 pos+16 开始。
                    val large = readU64At(buf, pos + 8, end) ?: return null
                    bodyStart = pos + 16
                    boxEnd = bodyStart + (large - 16)
                }
                else -> boxEnd = pos + size
            }
            if (boxEnd > end || boxEnd <= pos) return null
            val bodyEnd = boxEnd.toInt()
            when (type) {
                "moov" -> scanForVideoTkhd(buf, bodyStart, bodyEnd, depth + 1)?.let { return it }
                "trak" -> {
                    val trak = scanTrak(buf, bodyStart, bodyEnd)
                    // 只认 hdlr='vide' 的视频轨；辨不出（无 hdlr / 音频轨）就不猜，
                    // 返回 null 让调用方维持原判定，避免拿音频轨矩阵误判方向。
                    if (trak.second == "vide") trak.first?.let { return it }
                }
            }
            pos = bodyEnd
        }
        return null
    }

    /** 解析一个 trak：返回 (视频轨判定用的 tkhd body, hdlr handler)。 */
    private fun scanTrak(buf: ByteArray, start: Int, end: Int): Pair<ByteArray?, String?> {
        var tkhd: ByteArray? = null
        var handler: String? = null
        var pos = start
        while (pos + 8 <= end) {
            val size = readU32At(buf, pos, end) ?: break
            val type = readType(buf, pos + 4)
            var bodyStart = pos + 8
            val boxEnd: Long
            when {
                size == 0L -> boxEnd = end.toLong()
                size == 1L -> {
                    val large = readU64At(buf, pos + 8, end) ?: break
                    bodyStart = pos + 16
                    boxEnd = bodyStart + (large - 16)
                }
                else -> boxEnd = pos + size
            }
            if (boxEnd > end || boxEnd <= pos) break
            val bodyEnd = boxEnd.toInt()
            when (type) {
                "tkhd" -> tkhd = copyRange(buf, bodyStart, bodyEnd)
                "mdia" -> handler = scanMdiaForHandler(buf, bodyStart, bodyEnd) ?: handler
            }
            pos = bodyEnd
        }
        return tkhd to handler
    }

    /** 在 mdia 里找 hdlr 的 handler_type（4 字节）。 */
    private fun scanMdiaForHandler(buf: ByteArray, start: Int, end: Int): String? {
        var pos = start
        while (pos + 8 <= end) {
            val size = readU32At(buf, pos, end) ?: return null
            val type = readType(buf, pos + 4)
            val bodyStart = pos + 8
            val boxEnd = (pos + size).toInt()
            if (size < 8 || boxEnd > end || boxEnd <= pos) return null
            if (type == "hdlr") {
                // hdlr body：version/flags(4) + pre_defined(4) + handler_type(4) + ...
                val at = bodyStart + 8
                if (at + 4 <= boxEnd) return readType(buf, at)
                return null
            }
            pos = boxEnd
        }
        return null
    }

    private fun copyRange(buf: ByteArray, start: Int, end: Int): ByteArray {
        val out = ByteArray(maxOf(0, end - start))
        buf.copyInto(out, 0, start, end)
        return out
    }

    private fun probeLocal(file: File): Info {
        if (!file.isFile) return UNKNOWN
        return RandomAccessFile(file, "r").use { raf ->
            val moov = findMoov(raf) ?: return@use UNKNOWN
            val (bodyAt, bodySize) = moov
            val take = minOf(bodySize, LOCAL_MOOV_CAP.toLong()).toInt()
            val buf = ByteArray(take)
            raf.seek(bodyAt)
            var done = 0
            while (done < take) {
                val r = raf.read(buf, done, take - done)
                if (r <= 0) break
                done += r
            }
            val tkhd = scanVideoTkhd(buf, done) ?: return@use UNKNOWN
            parseTkhdBody(tkhd, tkhd.size)
        }
    }

    /** 顶层找 moov，返回 (body 偏移, body 长度)。 */
    private fun findMoov(raf: RandomAccessFile): Pair<Long, Long>? {
        var pos = 0L
        val end = raf.length()
        val header = ByteArray(16)
        while (pos + 8 <= end) {
            raf.seek(pos)
            if (raf.read(header, 0, 8) < 8) return null
            var size = readU32(header, 0)
            val type = String(header, 4, 4, Charsets.ISO_8859_1)
            var bodyAt = pos + 8
            if (size == 1L) {
                if (raf.read(header, 8, 8) < 8) return null
                size = readU64(header, 8)
                bodyAt = pos + 16
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < 8 || pos + size > end) return null
            if (type == "moov") return bodyAt to (size - (bodyAt - pos))
            pos += size
        }
        return null
    }

    private fun probeHttp(
        url: String,
        headers: List<Pair<String, String>>,
        allowSelfSigned: Boolean,
    ): Info {
        val conn = openConn(url, headers, allowSelfSigned)
        try {
            conn.setRequestProperty("Range", "bytes=0-${HTTP_HEAD_BYTES - 1}")
            val code = conn.responseCode
            if (code != 206 && code != 200) return UNKNOWN
            val buf = ByteArray(HTTP_HEAD_BYTES)
            var done = 0
            conn.inputStream.use { input ->
                while (done < HTTP_HEAD_BYTES) {
                    val r = input.read(buf, done, HTTP_HEAD_BYTES - done)
                    if (r <= 0) break
                    done += r
                }
            }
            val tkhd = scanVideoTkhd(buf, done) ?: return UNKNOWN
            return parseTkhdBody(tkhd, tkhd.size)
        } finally {
            conn.disconnect()
        }
    }

    private fun openConn(
        url: String,
        headers: List<Pair<String, String>>,
        allowSelfSigned: Boolean,
        timeoutMs: Int = 5_000,
    ): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            requestMethod = "GET"
            setRequestProperty("Accept-Encoding", "identity")
            headers.forEach { (name, value) -> setRequestProperty(name, value) }
            if (allowSelfSigned && this is HttpsURLConnection) {
                sslSocketFactory = trustAllSslSocketFactory
                hostnameVerifier = HostnameVerifier { _, _ -> true }
            }
        }

    private fun readType(buf: ByteArray, at: Int): String =
        if (at + 4 <= buf.size) String(buf, at, 4, Charsets.ISO_8859_1) else ""

    private fun readU32At(buf: ByteArray, at: Int, len: Int): Long? {
        if (at + 4 > len || at + 4 > buf.size) return null
        return readU32(buf, at)
    }

    private fun readU64At(buf: ByteArray, at: Int, len: Int): Long? {
        if (at + 8 > len || at + 8 > buf.size) return null
        return readU64(buf, at)
    }

    private fun readU32(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0 until 4) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
        return v
    }

    private fun readU64(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
        return v
    }

    /** 有符号 32 位大端（matrix 分量是带符号定点数）。 */
    private fun readIntBe(b: ByteArray, at: Int): Int {
        var v = 0
        for (i in 0 until 4) v = (v shl 8) or (b[at + i].toInt() and 0xFF)
        return v
    }

    private fun readUnsignedIntBe(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0 until 4) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
        return v
    }

    private val trustAllManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val trustAllSslSocketFactory: javax.net.ssl.SSLSocketFactory by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        }.socketFactory
    }
}