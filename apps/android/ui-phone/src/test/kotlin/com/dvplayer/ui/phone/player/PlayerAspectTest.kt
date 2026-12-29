package com.dvplayer.ui.phone.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画面比例五档 → 内核参数 / 直出壳层定尺寸的映射（[PlayerAspect]）。
 *
 * - mpv GL 路径：keepAspect / panscan / aspectOverride 三参数（VO 缩放）；
 * - Media3 / mpv embed 直出路径：[PlayerAspect.directOutputSizing] 给
 *   SurfaceView 定尺寸（scaling mode 不参与缩放）。
 * 两条路径的五档映射都要有真实视觉差异（「改比例没反应」的回归钉住）。
 */
class PlayerAspectTest {

    // ------------------------------------------------------------ mpv 内核参数

    @Test
    fun `适应——保持比例不裁切不覆盖`() {
        assertTrue(PlayerAspect.Fit.keepAspect)
        assertEquals(0f, PlayerAspect.Fit.panscan, 1e-6f)
        assertEquals("", PlayerAspect.Fit.aspectOverride)
        assertNull(PlayerAspect.Fit.forcedAspect)
    }

    @Test
    fun `填充——保持比例裁边铺满`() {
        assertTrue(PlayerAspect.Fill.keepAspect)
        assertEquals(1f, PlayerAspect.Fill.panscan, 1e-6f)
        assertEquals("", PlayerAspect.Fill.aspectOverride)
        assertNull(PlayerAspect.Fill.forcedAspect)
    }

    @Test
    fun `拉伸——不保持比例（变形拉满）`() {
        assertFalse(PlayerAspect.Stretch.keepAspect)
        assertEquals(0f, PlayerAspect.Stretch.panscan, 1e-6f)
        assertEquals("", PlayerAspect.Stretch.aspectOverride)
        assertNull(PlayerAspect.Stretch.forcedAspect)
    }

    @Test
    fun `强制 16 比 9 与 4 比 3——覆盖比例`() {
        assertTrue(PlayerAspect.Ratio16x9.keepAspect)
        assertEquals(0f, PlayerAspect.Ratio16x9.panscan, 1e-6f)
        assertEquals("16:9", PlayerAspect.Ratio16x9.aspectOverride)
        assertEquals(16f / 9f, PlayerAspect.Ratio16x9.forcedAspect!!, 1e-4f)

        assertTrue(PlayerAspect.Ratio4x3.keepAspect)
        assertEquals(0f, PlayerAspect.Ratio4x3.panscan, 1e-6f)
        assertEquals("4:3", PlayerAspect.Ratio4x3.aspectOverride)
        assertEquals(4f / 3f, PlayerAspect.Ratio4x3.forcedAspect!!, 1e-4f)
    }

    @Test
    fun `五档内核参数互不相同`() {
        // 「改比例没反应」的回归：五档交给内核的参数组合必须两两不同
        // （拉伸与填充、填充与适应、强制比例与其余都靠这些参数区分）。
        val signatures = PlayerAspect.entries.map {
            "${it.keepAspect}|${it.panscan}|${it.aspectOverride}"
        }
        assertEquals(5, signatures.toSet().size)
    }

    // ------------------------------------------------------------ 直出壳层定尺寸

    @Test
    fun `直出——适应跟随片源显示比例`() {
        val sizing = PlayerAspect.Fit.directOutputSizing(16f / 9f)
        assertEquals(16f / 9f, sizing!!.aspect, 1e-4f)
        assertFalse(sizing.cover)
    }

    @Test
    fun `直出——填充放大裁切`() {
        val sizing = PlayerAspect.Fill.directOutputSizing(0.5625f)
        assertEquals(0.5625f, sizing!!.aspect, 1e-4f)
        assertTrue(sizing.cover)
    }

    @Test
    fun `直出——拉伸整屏`() {
        assertNull(PlayerAspect.Stretch.directOutputSizing(16f / 9f))
        assertNull(PlayerAspect.Stretch.directOutputSizing(null))
    }

    @Test
    fun `直出——强制比例用指定画幅（片源比例无关）`() {
        val s169 = PlayerAspect.Ratio16x9.directOutputSizing(4f / 3f)
        assertEquals(16f / 9f, s169!!.aspect, 1e-4f)
        assertFalse(s169.cover)
        val s43 = PlayerAspect.Ratio4x3.directOutputSizing(2.39f)
        assertEquals(4f / 3f, s43!!.aspect, 1e-4f)
        assertFalse(s43.cover)
        // 片源比例未知也强制（画幅由用户指定）。
        assertEquals(16f / 9f, PlayerAspect.Ratio16x9.directOutputSizing(null)!!.aspect, 1e-4f)
    }

    @Test
    fun `直出——片源比例未知或非法时适应与填充先整屏`() {
        for (bad in listOf(null, 0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertNull("Fit videoAspect=$bad", PlayerAspect.Fit.directOutputSizing(bad))
            assertNull("Fill videoAspect=$bad", PlayerAspect.Fill.directOutputSizing(bad))
        }
    }

    @Test
    fun `直出——五档映射互不相同（片源比例不等于强制比例时）`() {
        // 五档在直出路径下的壳层行为必须两两不同：适应 / 填充跟随片源但裁切
        // 语义不同，拉伸整屏，16:9 / 4:3 强制画幅。片源取 2.39 宽银幕——
        // 若片源恰为 16:9，Fit 与 Ratio16x9 映射相同是语义正确的重合
        // （调查已证：片源原生比例等于强制比例时两者视觉无差异）。
        val signatures = PlayerAspect.entries.map { aspect ->
            val s = aspect.directOutputSizing(2.39f)
            "${s?.aspect}|${s?.cover}"
        }
        assertEquals(5, signatures.toSet().size)
    }
}