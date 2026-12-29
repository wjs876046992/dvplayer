package com.dvplayer.ui.phone.screens

import com.dvplayer.data.download.DownloadStatus
import com.dvplayer.data.download.DownloadTask
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 下载弹层状态行文案：进度 / 速度 / 大小 / 失败原因的组合。
 */
class DownloadsStatusTextTest {

    @Test
    fun `排队中与已取消给短文案`() {
        assertEquals("排队中…", statusText(task(DownloadStatus.QUEUED)))
        assertEquals("已取消", statusText(task(DownloadStatus.CANCELED)))
    }

    @Test
    fun `下载中给百分比 大小 速度`() {
        assertEquals(
            "45% · 450.0 KB / 1.0 MB · 2.0 MB/s",
            statusText(
                task(
                    DownloadStatus.DOWNLOADING,
                    bytesDone = 450_000,
                    bytesTotal = 1_000_000,
                    speedBps = 2_000_000.0,
                )
            ),
        )
    }

    @Test
    fun `下载中总量未知只给已下大小与速度`() {
        assertEquals(
            "1.0 MB · 500.0 KB/s",
            statusText(
                task(
                    DownloadStatus.DOWNLOADING,
                    bytesDone = 1_000_000,
                    bytesTotal = null,
                    speedBps = 500_000.0,
                )
            ),
        )
    }

    @Test
    fun `下载中速度还没算出来只给大小`() {
        assertEquals(
            "45% · 450.0 KB / 1.0 MB",
            statusText(
                task(
                    DownloadStatus.DOWNLOADING,
                    bytesDone = 450_000,
                    bytesTotal = 1_000_000,
                    speedBps = 0.0,
                )
            ),
        )
    }

    @Test
    fun `失败给原因 原因缺失给兜底`() {
        assertEquals("服务器返回 HTTP 403", statusText(task(DownloadStatus.FAILED, error = "服务器返回 HTTP 403")))
        assertEquals("下载失败", statusText(task(DownloadStatus.FAILED, error = null)))
    }

    @Test
    fun `已完成给文件状态`() {
        // 文件不存在（已被删）：给「已入库」兜底文案。
        assertEquals("已完成 · 已入库", statusText(task(DownloadStatus.DONE, filePath = "/nonexistent/x.mp4")))
    }

    private fun task(
        status: DownloadStatus,
        bytesDone: Long = 0,
        bytesTotal: Long? = null,
        speedBps: Double = 0.0,
        error: String? = null,
        filePath: String? = null,
    ) = DownloadTask(
        itemId = "s-1:x",
        title = "t",
        status = status,
        bytesDone = bytesDone,
        bytesTotal = bytesTotal,
        speedBps = speedBps,
        error = error,
        filePath = filePath,
    )
}