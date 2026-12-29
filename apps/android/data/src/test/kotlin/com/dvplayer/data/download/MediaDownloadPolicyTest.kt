package com.dvplayer.data.download

import com.dvplayer.core.HttpHeader
import com.dvplayer.core.PlaySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载裁决与文件命名的纯函数口径：哪些源 / 地址能下载、文件名怎么定、
 * 大小与速度怎么展示、进度百分比怎么夹。
 */
class MediaDownloadPolicyTest {

    private fun playSource(
        url: String = "https://nas.example.com/Videos/abc/stream?Static=true",
        isDirect: Boolean = true,
        disc: Boolean = false,
        headers: List<HttpHeader> = emptyList(),
    ) = PlaySource(
        itemId = "s-1:abc",
        title = "示例影片",
        url = url,
        headers = headers,
        isDirect = isDirect,
        disc = disc,
    )

    // ---------------------------------------------------------------- 源类型

    @Test
    fun `媒体服务器与自定义源允许下载`() {
        for (kind in listOf("emby", "jellyfin", "fnos", "plex", "custom")) {
            assertTrue("$kind 应允许下载", MediaDownloadPolicy.canDownloadSourceKind(kind))
        }
    }

    @Test
    fun `strm 本地 网盘 直播不允许下载`() {
        // strm 按需求排除；local 本来就是本机文件；网盘签名链另走流程；直播不是文件。
        for (kind in listOf("strm", "local", "p115", "quark", "iptv")) {
            assertFalse("$kind 不应允许下载", MediaDownloadPolicy.canDownloadSourceKind(kind))
        }
    }

    @Test
    fun `源类型大小写与空白不敏感`() {
        assertTrue(MediaDownloadPolicy.canDownloadSourceKind("Emby"))
        assertTrue(MediaDownloadPolicy.canDownloadSourceKind(" JELLYFIN "))
        assertFalse(MediaDownloadPolicy.canDownloadSourceKind(null))
        assertFalse(MediaDownloadPolicy.canDownloadSourceKind(""))
        assertFalse(MediaDownloadPolicy.canDownloadSourceKind("unknown"))
    }

    // ---------------------------------------------------------------- 播放地址

    @Test
    fun `直连 http 地址可下载`() {
        assertTrue(MediaDownloadPolicy.isDownloadablePlaySource(playSource()))
        assertTrue(
            MediaDownloadPolicy.isDownloadablePlaySource(
                playSource(url = "http://nas.local:8096/Videos/x/stream?Static=true"),
            )
        )
    }

    @Test
    fun `非直连 原盘 非http 地址不可下载`() {
        assertFalse(MediaDownloadPolicy.isDownloadablePlaySource(playSource(isDirect = false)))
        assertFalse(MediaDownloadPolicy.isDownloadablePlaySource(playSource(disc = true)))
        // 本地源给的是文件系统路径。
        assertFalse(
            MediaDownloadPolicy.isDownloadablePlaySource(
                playSource(url = "/storage/emulated/0/Movies/a.mp4"),
            )
        )
        // 自定义源走本地媒体会话代理时 isDirect 为 false，同样被挡。
        assertFalse(
            MediaDownloadPolicy.isDownloadablePlaySource(
                playSource(url = "http://127.0.0.1:39871/media", isDirect = false),
            )
        )
    }

    @Test
    fun `播放列表不是单文件 不可下载`() {
        assertTrue(MediaDownloadPolicy.isPlaylistUrl("https://cdn.example.com/a/index.m3u8?token=1"))
        assertTrue(MediaDownloadPolicy.isPlaylistUrl("https://cdn.example.com/a/manifest.mpd"))
        assertTrue(MediaDownloadPolicy.isPlaylistUrl("https://cdn.example.com/A.M3U8#frag"))
        assertFalse(MediaDownloadPolicy.isPlaylistUrl("https://cdn.example.com/a/movie.mkv"))
        assertFalse(
            MediaDownloadPolicy.isDownloadablePlaySource(
                playSource(url = "https://cdn.example.com/a/index.m3u8?token=1"),
            )
        )
    }

    // ---------------------------------------------------------------- 标题清洗

    @Test
    fun `标题清洗去掉非法字符并压缩空白`() {
        assertEquals("电影 名", MediaDownloadPolicy.sanitizeDownloadTitle(" 电影   名 "))
        // 每个非法字符各换一个空格，再压缩连续空白。
        assertEquals("a b c d e f g h i j", MediaDownloadPolicy.sanitizeDownloadTitle("a/b\\c:d*e?f\"g<h>i|j"))
        assertEquals("正片", MediaDownloadPolicy.sanitizeDownloadTitle("...正片..."))
        assertEquals("", MediaDownloadPolicy.sanitizeDownloadTitle("///"))
        assertEquals("", MediaDownloadPolicy.sanitizeDownloadTitle(null))
    }

    @Test
    fun `标题清洗截断超长`() {
        val long = "a".repeat(200)
        val cleaned = MediaDownloadPolicy.sanitizeDownloadTitle(long, maxChars = 100)
        assertEquals(100, cleaned.length)
    }

    // ---------------------------------------------------------------- 后缀裁决

    @Test
    fun `URL 后缀只认视频白名单`() {
        assertEquals("mkv", MediaDownloadPolicy.extensionFromUrl("https://x.com/a/b.mkv"))
        assertEquals("mp4", MediaDownloadPolicy.extensionFromUrl("https://x.com/a/b.MP4?t=1"))
        assertEquals("mkv", MediaDownloadPolicy.extensionFromUrl("https://x.com/a/b.mkv#f"))
        // 查询串里的点不算：/stream?Static=true 没有后缀。
        assertNull(MediaDownloadPolicy.extensionFromUrl("https://x.com/Videos/abc/stream?Static=true"))
        // 非视频后缀不认（下载回来也进不了本地源库）。
        assertNull(MediaDownloadPolicy.extensionFromUrl("https://x.com/a/b.exe"))
        assertNull(MediaDownloadPolicy.extensionFromUrl("https://x.com/a.b/c"))
    }

    @Test
    fun `Content-Type 映射常见容器`() {
        assertEquals("mp4", MediaDownloadPolicy.extensionFromContentType("video/mp4"))
        assertEquals("mp4", MediaDownloadPolicy.extensionFromContentType("video/mp4; codecs=\"avc1\""))
        assertEquals("mkv", MediaDownloadPolicy.extensionFromContentType("video/x-matroska"))
        assertEquals("mov", MediaDownloadPolicy.extensionFromContentType("video/quicktime"))
        assertEquals("webm", MediaDownloadPolicy.extensionFromContentType("video/webm"))
        assertEquals("flv", MediaDownloadPolicy.extensionFromContentType("video/x-flv"))
        assertEquals("avi", MediaDownloadPolicy.extensionFromContentType("video/x-msvideo"))
        assertEquals("ts", MediaDownloadPolicy.extensionFromContentType("video/mp2t"))
        assertNull(MediaDownloadPolicy.extensionFromContentType("application/octet-stream"))
        assertNull(MediaDownloadPolicy.extensionFromContentType(null))
        assertNull(MediaDownloadPolicy.extensionFromContentType("video/unknown-codec"))
    }

    @Test
    fun `Content-Disposition 取文件名后缀`() {
        assertEquals("mkv", MediaDownloadPolicy.extensionFromContentDisposition("attachment; filename=\"movie.mkv\""))
        assertEquals("mp4", MediaDownloadPolicy.extensionFromContentDisposition("attachment; filename=movie.mp4"))
        // RFC 5987：语言前缀 + 编码文件名。
        assertEquals(
            "mkv",
            MediaDownloadPolicy.extensionFromContentDisposition("attachment; filename*=UTF-8''%E7%94%B5%E5%BD%B1.mkv"),
        )
        assertNull(MediaDownloadPolicy.extensionFromContentDisposition("attachment"))
        assertNull(MediaDownloadPolicy.extensionFromContentDisposition(null))
        // 非视频后缀不认。
        assertNull(MediaDownloadPolicy.extensionFromContentDisposition("attachment; filename=\"a.exe\""))
    }

    @Test
    fun `后缀裁决优先级 URL 优先 兜底 mp4`() {
        assertEquals(
            "mkv",
            MediaDownloadPolicy.resolveDownloadExtension(
                "https://x.com/a/b.mkv",
                "video/mp4",
                "attachment; filename=\"c.mp4\"",
            ),
        )
        assertEquals(
            "mov",
            MediaDownloadPolicy.resolveDownloadExtension(
                "https://x.com/stream?id=1",
                "video/quicktime",
                null,
            ),
        )
        assertEquals(
            "mp4",
            MediaDownloadPolicy.resolveDownloadExtension(
                "https://x.com/stream?id=1",
                "application/octet-stream",
                null,
            ),
        )
    }

    @Test
    fun `最终文件名 标题加后缀`() {
        assertEquals(
            "电影 名.mkv",
            MediaDownloadPolicy.downloadFileName("电影 名", "https://x.com/a/b.mkv", null, null, "fallback"),
        )
        // 标题清洗后为空：用兜底名。
        assertEquals(
            "s-1-abc.mp4",
            MediaDownloadPolicy.downloadFileName("///", "https://x.com/s", null, null, "s-1-abc"),
        )
        // 兜底也空：download。
        assertEquals("download.mp4", MediaDownloadPolicy.downloadFileName("", "", null, null, ""))
    }

    // ---------------------------------------------------------------- 展示

    @Test
    fun `字节格式化`() {
        assertEquals("0 B", MediaDownloadPolicy.formatBytes(0))
        assertEquals("999 B", MediaDownloadPolicy.formatBytes(999))
        assertEquals("1.5 KB", MediaDownloadPolicy.formatBytes(1500))
        assertEquals("12.3 MB", MediaDownloadPolicy.formatBytes(12_345_678))
        assertEquals("2.0 GB", MediaDownloadPolicy.formatBytes(2_000_000_000))
        assertEquals("0 B", MediaDownloadPolicy.formatBytes(-5))
    }

    @Test
    fun `速度格式化 零值给空串`() {
        assertEquals("", MediaDownloadPolicy.formatSpeed(0.0))
        assertEquals("", MediaDownloadPolicy.formatSpeed(-1.0))
        assertEquals("", MediaDownloadPolicy.formatSpeed(Double.NaN))
        assertEquals("1.5 MB/s", MediaDownloadPolicy.formatSpeed(1_500_000.0))
    }

    @Test
    fun `进度百分比 总量未知给空 超界夹住`() {
        assertNull(MediaDownloadPolicy.progressPercent(10, null))
        assertNull(MediaDownloadPolicy.progressPercent(10, 0))
        assertEquals(50, MediaDownloadPolicy.progressPercent(50, 100))
        assertEquals(100, MediaDownloadPolicy.progressPercent(150, 100))
        assertEquals(0, MediaDownloadPolicy.progressPercent(-3, 100))
    }

    // ---------------------------------------------------------------- 下载钮文案

    @Test
    fun `下载钮文案 内存任务表优先`() {
        assertEquals("排队中", MediaDownloadPolicy.downloadButtonLabel(DownloadStatus.QUEUED, null, false))
        assertEquals("下载中", MediaDownloadPolicy.downloadButtonLabel(DownloadStatus.DOWNLOADING, null, false))
        assertEquals("42%", MediaDownloadPolicy.downloadButtonLabel(DownloadStatus.DOWNLOADING, 42, false))
        assertEquals("已下载", MediaDownloadPolicy.downloadButtonLabel(DownloadStatus.DONE, null, false))
        assertEquals("重试", MediaDownloadPolicy.downloadButtonLabel(DownloadStatus.FAILED, null, false))
    }

    @Test
    fun `下载钮文案 表空回落持久索引副本存在性`() {
        // 进程重启后内存任务表空：副本在（文件实存）仍显示已下载，
        // 副本不在才回到下载——按钮与播放副本优先共用一份持久真相。
        assertEquals("已下载", MediaDownloadPolicy.downloadButtonLabel(null, null, true))
        assertEquals("下载", MediaDownloadPolicy.downloadButtonLabel(null, null, false))
        // 已取消的任务同样回落副本存在性（取消只删 .part，不动已有副本）。
        assertEquals("已下载", MediaDownloadPolicy.downloadButtonLabel(DownloadStatus.CANCELED, null, true))
        assertEquals("下载", MediaDownloadPolicy.downloadButtonLabel(DownloadStatus.CANCELED, null, false))
    }

    // ---------------------------------------------------------------- 下载钮配色（active）

    @Test
    fun `下载钮active 内存任务态优先`() {
        // 下载中 / 排队中 / 已完成：任务表在，钮亮。
        assertTrue(MediaDownloadPolicy.downloadButtonActive(DownloadStatus.DOWNLOADING, false))
        assertTrue(MediaDownloadPolicy.downloadButtonActive(DownloadStatus.QUEUED, false))
        assertTrue(MediaDownloadPolicy.downloadButtonActive(DownloadStatus.DONE, false))
        // 失败：钮灰（文案「重试」），副本即使曾在也不算已达成状态。
        assertFalse(MediaDownloadPolicy.downloadButtonActive(DownloadStatus.FAILED, true))
    }

    @Test
    fun `下载钮active 表空回落持久索引副本存在性`() {
        // 进程重启后内存任务表空：副本在（文件实存）钮亮，
        // 与文案「已下载」同口径同源，不再出现文案对了配色却灰的错位。
        assertTrue(MediaDownloadPolicy.downloadButtonActive(null, true))
        assertFalse(MediaDownloadPolicy.downloadButtonActive(null, false))
        // 已取消同样回落副本存在性（取消只删 .part，不动已有副本）。
        assertTrue(MediaDownloadPolicy.downloadButtonActive(DownloadStatus.CANCELED, true))
        assertFalse(MediaDownloadPolicy.downloadButtonActive(DownloadStatus.CANCELED, false))
    }

    @Test
    fun `下载钮文案与active 口径一致`() {
        // 文案说「已下载」的每个状态组合，钮都必须亮（主题色）；
        // 文案说「下载 / 排队中 / 下载中」且无副本时钮灰。
        val combos = listOf(
            Triple(DownloadStatus.DONE, true, true),
            Triple(DownloadStatus.DONE, false, true),
            Triple(null as DownloadStatus?, true, true),
            Triple(DownloadStatus.CANCELED, true, true),
        )
        for ((status, copy, expectActive) in combos) {
            val label = MediaDownloadPolicy.downloadButtonLabel(status, null, copy)
            val active = MediaDownloadPolicy.downloadButtonActive(status, copy)
            if (label == "已下载") assertTrue("文案已下载但钮灰: $status/$copy", active)
            assertEquals(expectActive, active)
        }
    }
}