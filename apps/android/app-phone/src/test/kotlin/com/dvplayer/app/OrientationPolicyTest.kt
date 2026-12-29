package com.dvplayer.app

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 方向决策表与视频比例来源门控（[OrientationPolicy] / [VideoAspectGate]）。
 *
 * 决策表覆盖：各 reportedAspect × 初始状态（手机自动 / 大屏 / 显式 mode /
 * 手动旋转）→ requestedOrientation；竖屏短剧误判分支（原始 1920×1080 +
 * 90° 旋转元数据）用「原始兜底 → 显示比例覆盖 → 方向决策」的链路单测覆盖
 * （旋转元数据样片造不出来，以单测替代真机实证）。
 */
class OrientationPolicyTest {

    private val portrait = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    private val sensorLandscape = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    private val unspecified = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    /** 决策表里的比例采样：非法 / 竖屏 / 阈值边界 / 横屏 / 宽银幕。 */
    private val aspects = listOf(
        null,
        0f,
        0.05f,
        0.1f,
        0.5f,
        0.5625f, // 9:16 竖屏短剧（1920×1080 + 90° 旋转的显示比例）
        0.94f,
        0.95f, // 阈值边界：>= 0.95 算横屏内容
        1.0f, // 方屏
        4f / 3f,
        16f / 9f,
        2.39f,
    )

    @Test
    fun `手机自动——竖屏内容保持竖屏`() {
        for (aspect in listOf(0.5f, 0.5625f, 0.94f)) {
            assertEquals(
                "aspect=$aspect 应请求竖屏",
                portrait,
                OrientationPolicy.requestedOrientationFor(aspect, largeScreen = false, explicitMode = false, manualRotation = false),
            )
        }
    }

    @Test
    fun `手机自动——横屏内容转传感器横屏`() {
        for (aspect in listOf(0.95f, 1.0f, 4f / 3f, 16f / 9f, 2.39f)) {
            assertEquals(
                "aspect=$aspect 应请求传感器横屏",
                sensorLandscape,
                OrientationPolicy.requestedOrientationFor(aspect, largeScreen = false, explicitMode = false, manualRotation = false),
            )
        }
    }

    @Test
    fun `手机自动——比例未知或非法不发请求`() {
        for (aspect in listOf(null, 0f, 0.05f, 0.1f)) {
            assertNull(
                "aspect=$aspect 不应发方向请求",
                OrientationPolicy.requestedOrientationFor(aspect, largeScreen = false, explicitMode = false, manualRotation = false),
            )
        }
    }

    @Test
    fun `大屏——任何比例都不请求固定方向`() {
        // 大屏 letterbox 的根因就是固定方向请求：sw>=600dp 一律 UNSPECIFIED，
        // 把方向交用户 / 系统（比例未知时也释放可能残留的手机模式方向锁）。
        for (aspect in aspects) {
            assertEquals(
                "大屏 aspect=$aspect 应释放方向锁",
                unspecified,
                OrientationPolicy.requestedOrientationFor(aspect, largeScreen = true, explicitMode = false, manualRotation = false),
            )
        }
    }

    @Test
    fun `显式 mode（截图验收）优先——不动方向`() {
        for (aspect in aspects) {
            assertNull(
                "显式 mode aspect=$aspect 不应动方向",
                OrientationPolicy.requestedOrientationFor(aspect, largeScreen = false, explicitMode = true, manualRotation = false),
            )
            // 大屏上的验收同样以显式 mode 为准。
            assertNull(
                "大屏显式 mode aspect=$aspect 不应动方向",
                OrientationPolicy.requestedOrientationFor(aspect, largeScreen = true, explicitMode = true, manualRotation = false),
            )
        }
    }

    @Test
    fun `手动旋转优先——之后不再自动改`() {
        for (aspect in aspects) {
            assertNull(
                "手动旋转 aspect=$aspect 不应动方向",
                OrientationPolicy.requestedOrientationFor(aspect, largeScreen = false, explicitMode = false, manualRotation = true),
            )
            // 大屏上用户手动转过：手动意图仍然优先（letterbox 是系统兼容策略，
            // 显式请求由用户负责）。
            assertNull(
                "大屏手动旋转 aspect=$aspect 不应动方向",
                OrientationPolicy.requestedOrientationFor(aspect, largeScreen = true, explicitMode = false, manualRotation = true),
            )
        }
    }

    // ------------------------------------------------------------ VideoAspectGate

    @Test
    fun `显示比例可用时无条件覆盖（含原始兜底值）`() {
        // 竖屏短剧链路：原始 1920×1080 先兜底成 1.778，显示比例（含 90° 旋转）
        // 0.5625 到达后立刻覆盖——方向判定不会停在原始宽高上。
        var aspect: Float? = VideoAspectGate.updated(null, null, 1920 to 1080)
        assertEquals(1.7778f, aspect!!, 1e-3f)
        aspect = VideoAspectGate.updated(aspect, 0.5625f, null)
        assertEquals(0.5625f, aspect!!, 1e-4f)
        assertEquals(portrait, OrientationPolicy.requestedOrientationFor(aspect, largeScreen = false, explicitMode = false, manualRotation = false))
    }

    @Test
    fun `显示比例缺失时用原始宽高兜底`() {
        val aspect = VideoAspectGate.updated(null, null, 1920 to 1080)
        assertEquals(1.7778f, aspect!!, 1e-3f)
    }

    @Test
    fun `显示比例缺失且已有值时保持原值`() {
        val aspect = VideoAspectGate.updated(0.5625f, null, 1920 to 1080)
        assertEquals(0.5625f, aspect!!, 1e-4f)
    }

    @Test
    fun `什么都没有时保持等待`() {
        assertNull(VideoAspectGate.updated(null, null, null))
        assertNull(VideoAspectGate.updated(null, null, 0 to 0))
        assertNull(VideoAspectGate.updated(null, null, -1 to 1080))
        assertNull(VideoAspectGate.updated(null, 0f, null))
        assertNull(VideoAspectGate.updated(null, -1f, null))
        assertNull(VideoAspectGate.updated(null, Float.NaN, null))
    }

    @Test
    fun `显示比例非法时退回兜底或原值`() {
        // 非法显示比例不覆盖已有兜底值。
        assertEquals(1.7778f, VideoAspectGate.updated(1.7778f, 0f, null)!!, 1e-3f)
        // 非法显示比例 + 无已有值 + 有原始宽高 → 兜底。
        assertEquals(1.7778f, VideoAspectGate.updated(null, Float.NaN, 1920 to 1080)!!, 1e-3f)
    }

    @Test
    fun `旋转竖屏样片——就绪前不发方向请求，就绪后直接竖屏`() {
        // mpv 的显示比例与兜底宽高同读 video-out-params（含旋转）：解码就绪前
        // 两者都空，方向判定不动——不按未旋转的解码帧宽误请求横屏再翻转；
        // 就绪后报出 0.5625（9:16），直接请求竖屏。整个序列里没有横屏请求。
        var aspect: Float? = VideoAspectGate.updated(null, null, null)
        assertNull(aspect)
        assertNull(
            "解码未就绪不应发方向请求",
            OrientationPolicy.requestedOrientationFor(aspect, largeScreen = false, explicitMode = false, manualRotation = false),
        )
        aspect = VideoAspectGate.updated(aspect, 0.5625f, null)
        assertEquals(0.5625f, aspect!!, 1e-4f)
        assertEquals(
            "旋转竖屏样片应请求竖屏",
            portrait,
            OrientationPolicy.requestedOrientationFor(aspect, largeScreen = false, explicitMode = false, manualRotation = false),
        )
    }
}