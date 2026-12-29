package com.dvplayer.data.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 速度估算与进度节流 / 进行中提示的纯函数口径。
 */
class SpeedEstimatorTest {

    @Test
    fun `首个采样只记基准 不出速度`() {
        val estimator = SpeedEstimator()
        assertEquals(0.0, estimator.sample(1_000, 0), 0.001)
        assertEquals(0.0, estimator.bytesPerSecond, 0.001)
    }

    @Test
    fun `间隔不足最小采样窗 不出新速度`() {
        val estimator = SpeedEstimator()
        estimator.sample(0, 0)
        // 100ms 后的采样：间隔 < 250ms，沿用旧速度（0）。
        assertEquals(0.0, estimator.sample(100, 500_000), 0.001)
    }

    @Test
    fun `整窗采样出瞬时速度 后续按指数平滑`() {
        val estimator = SpeedEstimator(weight = 0.3)
        estimator.sample(0, 0)
        // 1 秒下了 1 MB：瞬时 1 MB/s，首个样本直接采用。
        val first = estimator.sample(1_000, 1_000_000)
        assertEquals(1_000_000.0, first, 1.0)
        // 再 1 秒下了 0.5 MB：瞬时 0.5 MB/s，均值 = 1M*0.7 + 0.5M*0.3 = 0.85M。
        val second = estimator.sample(2_000, 1_500_000)
        assertEquals(850_000.0, second, 1.0)
        assertEquals(second, estimator.bytesPerSecond, 0.001)
    }

    @Test
    fun `时钟回拨产生的负速度被丢弃`() {
        val estimator = SpeedEstimator()
        estimator.sample(10_000, 0)
        // 时间倒流：瞬时速度为负，估算器应清零而不是污染均值。
        val speed = estimator.sample(5_000, 1_000)
        assertEquals(0.0, speed, 0.001)
    }

    @Test
    fun `重置后重新攒样本`() {
        val estimator = SpeedEstimator()
        estimator.sample(0, 0)
        estimator.sample(1_000, 1_000_000)
        assertTrue(estimator.bytesPerSecond > 0)
        estimator.reset()
        assertEquals(0.0, estimator.bytesPerSecond, 0.001)
        assertEquals(0.0, estimator.sample(2_000, 0), 0.001)
    }
}

class DownloadProgressPacingTest {

    @Test
    fun `从未发布过 立即发布`() {
        assertTrue(DownloadProgressPacing.shouldPublish(nowMs = 123, lastPublishMs = 0, force = false))
    }

    @Test
    fun `间隔不足不发布 到点发布 终态强制发布`() {
        // 上次发布在 1000ms：100ms 后不发布，250ms 后发布，终态无视间隔。
        assertFalse(DownloadProgressPacing.shouldPublish(nowMs = 1100, lastPublishMs = 1000, force = false))
        assertTrue(DownloadProgressPacing.shouldPublish(nowMs = 1250, lastPublishMs = 1000, force = false))
        assertTrue(DownloadProgressPacing.shouldPublish(nowMs = 1050, lastPublishMs = 1000, force = true))
    }

    @Test
    fun `活跃任务计数只算排队与下载中`() {
        val tasks = listOf(
            task(DownloadStatus.QUEUED),
            task(DownloadStatus.DOWNLOADING),
            task(DownloadStatus.DONE),
            task(DownloadStatus.FAILED),
            task(DownloadStatus.CANCELED),
        )
        assertEquals(2, DownloadProgressPacing.activeCount(tasks))
    }

    @Test
    fun `进行中提示 有百分比给百分比 无总量给速度 都没有给省略号`() {
        assertNull(DownloadProgressPacing.activeSummary(emptyList()))
        assertNull(
            DownloadProgressPacing.activeSummary(listOf(task(DownloadStatus.DONE, bytesDone = 5))),
        )
        assertEquals(
            "正在下载 · 45%",
            DownloadProgressPacing.activeSummary(
                listOf(task(DownloadStatus.DOWNLOADING, bytesDone = 45, bytesTotal = 100)),
            ),
        )
        assertEquals(
            "正在下载 · 2.0 KB/s",
            DownloadProgressPacing.activeSummary(
                listOf(task(DownloadStatus.DOWNLOADING, bytesDone = 10, bytesTotal = null, speedBps = 2_000.0)),
            ),
        )
        assertEquals(
            "正在下载…",
            DownloadProgressPacing.activeSummary(
                listOf(task(DownloadStatus.QUEUED)),
            ),
        )
    }

    private fun task(
        status: DownloadStatus,
        bytesDone: Long = 0,
        bytesTotal: Long? = null,
        speedBps: Double = 0.0,
    ) = DownloadTask(
        itemId = "s-1:x",
        title = "t",
        status = status,
        bytesDone = bytesDone,
        bytesTotal = bytesTotal,
        speedBps = speedBps,
    )
}