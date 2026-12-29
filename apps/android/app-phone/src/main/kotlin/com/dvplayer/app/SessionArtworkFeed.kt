package com.dvplayer.app

import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 系统媒体组件（锁屏 / 通知栏 / 蓝牙面板）的封面供给。
 *
 * 起播后异步把资源封面取出来交给媒体会话：下载走仓库的位图通道（内存 / 磁盘 /
 * 网络三级缓存、单飞去重，取图鉴权头由核心拼），不阻塞起播；无路径 / 下载失败 /
 * 解码失败都静默降级为无封面（系统回退默认图标），不打扰播放。
 *
 * [T] 是封面图类型：生产环境是 [Bitmap]，测试注入任意类型即可钉语义。
 */
internal class SessionArtworkFeed<T>(
    private val load: suspend (String) -> T?,
    private val onArtwork: (T) -> Unit,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    companion object {
        /** 取图宽度（px）：系统组件显示宽度有限，不拉原图。 */
        const val WIDTH_PX = 512
    }

    private var job: Job? = null

    /**
     * 按 [path] 发起取图；空白 / null 什么都不做（保持无封面）。
     * 重复调用先取消上一次在途取图，避免旧封面对新会话晚到覆盖。
     */
    fun start(path: String?): Job? {
        cancel()
        val cover = path?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val launched = scope.launch {
            val artwork = try {
                load(cover)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            } ?: return@launch
            onArtwork(artwork)
        }
        job = launched
        return launched
    }

    /** 取消在途取图；已交付的封面不受影响（随媒体会话的释放一起消失）。 */
    fun cancel() {
        job?.cancel()
        job = null
    }
}