package com.dvplayer.data.download

import kotlin.math.abs

/**
 * 下载速度的估算与进度刷新节流（纯逻辑，单测直接钉住）。
 *
 * 速度用指数滑动平均：每次采样（读到一块数据）算瞬时速度，再以
 * [WEIGHT] 混入近期均值。样本间隔太短（小于 [MIN_SAMPLE_MS]）时不单独
 * 采样，避免小块读把瞬时速度抖得没法看。
 */
class SpeedEstimator(private val weight: Double = 0.3) {

    private var lastSampleMs = -1L
    private var lastBytes = 0L
    private var speed = 0.0

    /** 当前估算速度（字节/秒）；还没攒出样本时为 0。 */
    val bytesPerSecond: Double get() = speed

    /** 清零：任务重开（重试 / 重新下载）时重新攒。 */
    fun reset() {
        lastSampleMs = -1L
        lastBytes = 0L
        speed = 0.0
    }

    /**
     * 喂一个采样点（[nowMs] 毫秒、[bytesDone] 累计字节），返回更新后的速度。
     * 间隔不足 [MIN_SAMPLE_MS] 时沿用旧速度（不产生新样本）。
     */
    fun sample(nowMs: Long, bytesDone: Long): Double {
        if (lastSampleMs < 0) {
            lastSampleMs = nowMs
            lastBytes = bytesDone
            return speed
        }
        val dt = nowMs - lastSampleMs
        if (dt < MIN_SAMPLE_MS) return speed
        val instant = (bytesDone - lastBytes).toDouble() * 1000.0 / dt.toDouble()
        speed = if (speed <= 0.0) instant else speed * (1.0 - weight) + instant * weight
        // 数值漂负（时钟回拨之类）就丢掉这个样本，别污染均值。
        if (speed < 0 || speed.isNaN() || speed.isInfinite()) {
            speed = 0.0
            lastSampleMs = nowMs
            lastBytes = bytesDone
            return speed
        }
        lastSampleMs = nowMs
        lastBytes = bytesDone
        return speed
    }

    companion object {
        /** 两次采样最小间隔：低于它视为同一瞬间，不更新均值。 */
        const val MIN_SAMPLE_MS = 250L

        /** 新样本在均值里的权重。 */
        const val WEIGHT = 0.3
    }
}

/**
 * 进度刷新节流：Compose 状态每收一次就重组一次页面，64KB 一块的读循环
 * 一秒能触发几十次。[shouldPublish] 决定这次读数要不要发布到界面：
 * 距上次发布不足 [MIN_INTERVAL_MS] 且不是终态（[force]）就不发。
 */
object DownloadProgressPacing {

    const val MIN_INTERVAL_MS = 250L

    /**
     * @param nowMs 当前毫秒
     * @param lastPublishMs 上次发布的时间戳（0 = 从未发布）
     * @param force 终态（完成 / 失败 / 取消）强制发布
     */
    fun shouldPublish(nowMs: Long, lastPublishMs: Long, force: Boolean): Boolean =
        force || lastPublishMs == 0L || nowMs - lastPublishMs >= MIN_INTERVAL_MS

    /**
     * 队列里活跃任务数（进行中提示用）：排队 + 下载中。
     * 纯函数形态方便单测；管理器直接对任务列表调它。
     */
    fun activeCount(tasks: List<DownloadTask>): Int = tasks.count { it.isActive }

    /**
     * 进行中提示的主文案：取第一个活跃任务（队列头），形如
     * 「正在下载 · 45%」或「正在下载 · 12.3 MB/s」；没有活跃任务返回 null。
     */
    fun activeSummary(tasks: List<DownloadTask>): String? {
        val active = tasks.firstOrNull { it.isActive } ?: return null
        val percent = active.percent
        return when {
            percent != null -> "正在下载 · $percent%"
            active.speedBps > 0 -> "正在下载 · ${MediaDownloadPolicy.formatSpeed(active.speedBps)}"
            else -> "正在下载…"
        }
    }

    /** 未取绝对值比较的容差（测试用）：浮点速度比较时收窄断言范围。 */
    internal fun near(a: Double, b: Double, tolerance: Double): Boolean = abs(a - b) <= tolerance
}