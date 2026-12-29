package com.dvplayer.player.media3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Media3 视频显示比例换算（PAR / 旋转），供 TV 壳层给 SurfaceView 定尺寸。 */
class Media3VideoAspectTest {

    @Test
    fun `宽银幕片源按显示宽高比返回`() {
        assertEquals(1920f / 804f, media3VideoAspect(1920, 804, 1f, 0)!!, 1e-4f)
    }

    @Test
    fun `非方形像素按 PAR 换算`() {
        assertEquals((720f * 4f / 3f) / 576f, media3VideoAspect(720, 576, 4f / 3f, 0)!!, 1e-4f)
    }

    @Test
    fun `旋转九十度交换宽高`() {
        assertEquals(804f / 1920f, media3VideoAspect(1920, 804, 1f, 90)!!, 1e-4f)
        assertEquals(804f / 1920f, media3VideoAspect(1920, 804, 1f, 270)!!, 1e-4f)
    }

    @Test
    fun `竖屏短剧——1920x1080 加 90 度旋转是 9 比 16 竖屏而非 16 比 9 横屏`() {
        // 手机拍的竖屏短剧：容器里是 1920×1080 的横帧 + 90° 旋转元数据。
        // 原始宽高会算成 1.778（误判横屏强横）；显示比例必须是 0.5625。
        assertEquals(0.5625f, media3VideoAspect(1920, 1080, 1f, 90)!!, 1e-4f)
        assertEquals(0.5625f, media3VideoAspect(1920, 1080, 1f, 270)!!, 1e-4f)
    }

    @Test
    fun `尺寸非法返回 null`() {
        assertNull(media3VideoAspect(0, 804, 1f, 0))
        assertNull(media3VideoAspect(1920, 0, 1f, 0))
        assertNull(media3VideoAspect(-1, 804, 1f, 0))
    }

    // ---------- resolveVideoAspectInputs：容器权威旋转优先于内核自报 ----------

    @Test
    fun `容器探到90或270——按容器编码宽换算，不依赖内核自报`() {
        // portrait-rot90.mp4 实测：tkhd 编码 1280×720 + 270° 旋转，
        // 内核（Media3 漏判）报 1280×720、unapplied=0。按容器换算得竖屏 0.5625。
        val (w, h, rot) = resolveVideoAspectInputs(270, 1280, 720, 1280, 720, 0)
        assertEquals(1280, w)
        assertEquals(720, h)
        assertEquals(270, rot)
        assertEquals(0.5625f, media3VideoAspect(w, h, 1f, rot)!!, 1e-4f)

        val (w2, h2, rot2) = resolveVideoAspectInputs(90, 1920, 1080, 1920, 1080, 0)
        assertEquals(1920, w2)
        assertEquals(1080, h2)
        assertEquals(90, rot2)
        assertEquals(0.5625f, media3VideoAspect(w2, h2, 1f, rot2)!!, 1e-4f)
    }

    @Test
    fun `容器没探到旋转——维持内核自报口径`() {
        // 非 MP4 / 探测失败 / 非整 90° 旋转：行为与接入前一致。
        val (w, h, rot) = resolveVideoAspectInputs(null, 0, 0, 1920, 1080, 0)
        assertEquals(1920, w)
        assertEquals(1080, h)
        assertEquals(0, rot)

        val (w2, h2, rot2) = resolveVideoAspectInputs(null, 0, 0, 1920, 1080, 90)
        assertEquals(1920, w2)
        assertEquals(1080, h2)
        assertEquals(90, rot2)
    }

    @Test
    fun `容器旋转为零或180——不改变横竖，维持内核自报`() {
        // 0 / 180 不交换宽高；内核若真转了画面（unapplied=90）仍按内核口径。
        val (w, h, rot) = resolveVideoAspectInputs(0, 1280, 720, 1280, 720, 0)
        assertEquals(1280, w)
        assertEquals(720, h)
        assertEquals(0, rot)

        val (w2, h2, rot2) = resolveVideoAspectInputs(180, 1280, 720, 1280, 720, 0)
        assertEquals(1280, w2)
        assertEquals(720, h2)
        assertEquals(0, rot2)

        val (w3, h3, rot3) = resolveVideoAspectInputs(0, 1280, 720, 1280, 720, 90)
        assertEquals(1280, w3)
        assertEquals(720, h3)
        assertEquals(90, rot3)
    }

    @Test
    fun `容器编码宽高缺失——维持内核自报口径不叠加容器旋转`() {
        // 探测只拿到旋转角、没有编码宽高（tkhd 宽高为 0）：维持内核自报口径。
        // 无法区分解码器是否真旋转，叠加容器旋转会在正常旋转的设备上二次旋转，
        // 故维持自报、与接入前一致。
        val (w, h, rot) = resolveVideoAspectInputs(270, 0, 0, 1280, 720, 0)
        assertEquals(1280, w)
        assertEquals(720, h)
        assertEquals(0, rot)
    }

    @Test
    fun `Case c 解码器正常旋转且容器旋转但编码宽高缺失——维持自报不二次旋转`() {
        // 正常设备解码器兑现 KEY_ROTATION：reported 已是旋转后的竖屏 720×1280、unapplied=0。
        // 若再叠加容器 270 会算成 1.778 横屏（二次旋转误判）；维持自报得 0.5625 竖屏。
        val (w, h, rot) = resolveVideoAspectInputs(270, 0, 0, 720, 1280, 0)
        assertEquals(720, w)
        assertEquals(1280, h)
        assertEquals(0, rot)
        assertEquals(0.5625f, media3VideoAspect(w, h, 1f, rot)!!, 1e-4f)
    }
}
