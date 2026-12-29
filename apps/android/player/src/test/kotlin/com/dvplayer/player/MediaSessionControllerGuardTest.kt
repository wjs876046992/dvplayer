package com.dvplayer.player

import android.app.Notification
import android.app.NotificationManager
import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows

/**
 * 钉住 [MediaSessionController] 的释放守卫语义：`release()` 之后
 * `update()` / `setArtwork()` 不得再把通知挂回通知栏。
 *
 * 背景：封面下载跑在 IO 线程、ticker 协程取消是协作式的，二者都可能在释放后
 * 才回调进来；没有守卫就会在会话已释放后又把通知重新挂回，造成「界面关了、
 * 系统媒体栏还在」的残留。
 */
@RunWith(RobolectricTestRunner::class)
class MediaSessionControllerGuardTest {

    @org.junit.Test
    fun `release 后 update 与 setArtwork 不再改变已挂出的通知`() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)
        val shadow = Shadows.shadowOf(manager)

        val controller = MediaSessionController(context, FakeEngine(), "标题")
        // 首次 update（paused=false）挂出「正在播放」。
        controller.update(snapshot(paused = false))
        assertEquals(1, shadow.allNotifications.size)
        assertEquals("正在播放", textOf(shadow.allNotifications.last()))

        controller.release()

        // 释放后再推一个暂停态：有守卫则不 notify，文案保持「正在播放」。
        controller.update(snapshot(paused = true))
        // 释放后塞封面：有守卫则不 notify 重建。
        controller.setArtwork(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888))

        assertEquals(1, shadow.allNotifications.size)
        assertEquals("正在播放", textOf(shadow.allNotifications.last()))
    }

    @org.junit.Test
    fun `release 幂等，重复释放不抛异常`() {
        val context = RuntimeEnvironment.getApplication()
        val controller = MediaSessionController(context, FakeEngine(), "标题")
        controller.update(snapshot(paused = false))
        controller.release()
        controller.release() // 不应抛
    }

    private fun textOf(n: Notification): String? =
        n.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    private fun snapshot(paused: Boolean) =
        MediaSessionController.PlaybackStateSnapshot(
            positionMs = 0,
            durationMs = 60_000,
            paused = paused,
            speed = 1f,
        )

    /** 最小内核假件：守卫单测只关心通知行为，内核方法一律 no-op。 */
    private class FakeEngine : PlayerEngine {
        override val id: EngineId = EngineId.MPV
        override fun attach(surface: android.view.Surface, width: Int, height: Int) {}
        override fun detach() {}
        override fun load(url: String, startPositionMs: Long) {}
        override fun play() {}
        override fun pause() {}
        override fun togglePause() {}
        override fun seekTo(positionMs: Long) {}
        override fun setSpeed(speed: Float) {}
        override fun setVolume(scale: Float) {}
        override fun addSubtitle(path: String) {}
        override fun selectTrack(kind: TrackKind, id: String) {}
        override fun state(): PlaybackState = PlaybackState(paused = true)
        override fun tracks(): List<TrackInfo> = emptyList()
        override fun chapters(): List<ChapterInfo> = emptyList()
        override fun setListener(listener: PlayerEngine.Listener?) {}
        override fun close() {}
    }
}