package com.dvplayer.data.download

/** 一个下载任务的状态。 */
enum class DownloadStatus {
    /** 排队中：前面还有任务在跑（队列并发 1）。 */
    QUEUED,

    /** 下载中。 */
    DOWNLOADING,

    /** 已完成：文件落在下载目录并入了本地源库。 */
    DONE,

    /** 失败：[error] 是一句给人看的原因；可重试（断点续传从 .part 接着传）。 */
    FAILED,

    /** 已取消：.part 已删除。 */
    CANCELED,
}

/**
 * 下载任务的可见状态。[MediaDownloadManager] 里的任务列表就是它，
 * UI 直接消费；字段都是不可变快照，更新整体替换。
 *
 * - [itemId]：条目 id（`源:内部 id`），任务的身份；同一 id 只保留一个任务。
 * - [bytesTotal]：服务器没给 Content-Length 时为 null（进度走不确定形态）。
 * - [speedBps]：近期平均速度（字节/秒），0 = 还没算出来。
 * - [filePath]：完成后的文件路径（未完成为 null）。
 * - [partPath]：未完成时的断点文件路径（失败 / 取消后清理用；完成置 null）。
 */
data class DownloadTask(
    val itemId: String,
    val title: String,
    val status: DownloadStatus,
    val bytesDone: Long = 0,
    val bytesTotal: Long? = null,
    val speedBps: Double = 0.0,
    val error: String? = null,
    val filePath: String? = null,
    val partPath: String? = null,
    val updatedAt: Long = 0,
) {
    /** 进行中的任务（排队 / 下载中）算「活跃」，全局入口据此显示。 */
    val isActive: Boolean get() = status == DownloadStatus.QUEUED || status == DownloadStatus.DOWNLOADING

    /** 进度百分比；总大小未知返回 null。 */
    val percent: Int? get() = MediaDownloadPolicy.progressPercent(bytesDone, bytesTotal)
}