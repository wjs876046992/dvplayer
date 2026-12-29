package com.dvplayer.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * MP4 容器旋转探测（[Mp4RotationProbe]）：矩阵 → 旋转角换算、tkhd body 解析、
 * box 树里挑视频轨。只测纯函数，不碰文件 / 网络（探测入口的 IO 在真机上验证）。
 */
class Mp4RotationProbeTest {

    /** 2.30 定点的 1.0（ISO BMFF 规范写法，手机拍摄 / ffmpeg 默认）。 */
    private val u1 = 0x40000000 // 1073741824

    /** 2.16 定点的 1.0（Media3 parseTkhd 目前只认这个量级）。 */
    private val u16 = 0x00010000 // 65536

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var p = 0
        for (part in parts) {
            part.copyInto(out, p)
            p += part.size
        }
        return out
    }

    private fun i32(v: Int) = bytes(
        (v ushr 24) and 0xFF, (v ushr 16) and 0xFF, (v ushr 8) and 0xFF, v and 0xFF,
    )

    /** ISO box：4 字节大小 + 4 字节类型 + body。 */
    private fun box(type: String, vararg body: ByteArray): ByteArray {
        val b = concat(*body)
        val size = b.size + 8
        val out = ByteArray(size)
        out[0] = ((size ushr 24) and 0xFF).toByte()
        out[1] = ((size ushr 16) and 0xFF).toByte()
        out[2] = ((size ushr 8) and 0xFF).toByte()
        out[3] = (size and 0xFF).toByte()
        type.toByteArray(Charsets.ISO_8859_1).copyInto(out, 4)
        b.copyInto(out, 8)
        return out
    }

    /** tkhd body（不含 box 头）：version/flags + 前段 + matrix + 16.16 定点宽高。 */
    private fun tkhdBody(version: Int, matrix: IntArray, w: Int, h: Int): ByteArray {
        // 前段长度：v0 是 36 字节（4+4+4+4+4+8+2+2+2+2），v1 是 48 字节（三处 64 位）。
        val prefixLen = if (version == 1) 48 else 36
        val prefix = ByteArray(prefixLen)
        val wh = concat(i32(w * 65536), i32(h * 65536))
        val matrixBytes = concat(*matrix.map { i32(it) }.toTypedArray())
        val header = bytes(version, 0, 0, 0)
        return concat(header, prefix, matrixBytes, wh)
    }

    /** hdlr body：version/flags(4) + pre_defined(4) + handler_type(4) + 剩余全 0。 */
    private fun hdlrBody(handler: String): ByteArray {
        val rest = ByteArray(12 + 8) // reserved(12) + 一个空 name
        return concat(
            bytes(0, 0, 0, 0, 0, 0, 0, 0),
            handler.toByteArray(Charsets.ISO_8859_1),
            rest,
        )
    }

    /** 一条 trak：tkhd + mdia/hdlr。 */
    private fun trak(tkhd: ByteArray, handler: String) =
        box("trak", box("tkhd", tkhd), box("mdia", box("hdlr", hdlrBody(handler))))

    /** 90° 旋转矩阵（2.30 定点）：[[0, 1], [-1, 0]]， portrait-rot90.mp4 实测写法。 */
    private val rot90Matrix230 = intArrayOf(0, u1, 0, -u1, 0, 0, 0, 0, u1)
    private val identityMatrix230 = intArrayOf(u1, 0, 0, 0, u1, 0, 0, 0, u1)

    // ---------- quarterTurnRotation ----------

    @Test
    fun `单位矩阵——2点30定点与2点16定点都判零度`() {
        assertEquals(0, Mp4RotationProbe.quarterTurnRotation(identityMatrix230))
        assertEquals(
            0,
            Mp4RotationProbe.quarterTurnRotation(intArrayOf(u16, 0, 0, 0, u16, 0, 0, 0, u16)),
        )
    }

    @Test
    fun `90度旋转——两种定点写法都吸附到四分之一转`() {
        // atan2(c, a) 只看分量比值：2.16 / 2.30 两种量级算出的角度一致。
        assertEquals(270, Mp4RotationProbe.quarterTurnRotation(rot90Matrix230))
        assertEquals(
            270,
            Mp4RotationProbe.quarterTurnRotation(intArrayOf(0, u16, 0, -u16, 0, 0, 0, 0, u16)),
        )
        // 反向 90°（270°）写法。
        assertEquals(90, Mp4RotationProbe.quarterTurnRotation(intArrayOf(0, -u1, 0, u1, 0, 0, 0, 0, u1)))
    }

    @Test
    fun `180度旋转`() {
        assertEquals(
            180,
            Mp4RotationProbe.quarterTurnRotation(intArrayOf(-u1, 0, 0, 0, -u1, 0, 0, 0, u1)),
        )
    }

    @Test
    fun `非整四分之一转返回null`() {
        // 45° 左右的斜矩阵：吸附误差超容差，不能猜成整旋转。
        assertNull(
            Mp4RotationProbe.quarterTurnRotation(
                intArrayOf(u1, u1 / 2, 0, -u1 / 2, u1, 0, 0, 0, u1),
            ),
        )
    }

    @Test
    fun `零矩阵与长度不足返回null`() {
        assertNull(Mp4RotationProbe.quarterTurnRotation(IntArray(9)))
        assertNull(Mp4RotationProbe.quarterTurnRotation(IntArray(8)))
    }

    // ---------- parseTkhdBody ----------

    @Test
    fun `v0_tkhd解析出旋转与编码宽高`() {
        val body = tkhdBody(version = 0, matrix = rot90Matrix230, w = 1280, h = 720)
        val info = Mp4RotationProbe.parseTkhdBody(body, body.size)
        assertEquals(270, info.rotationDegrees)
        assertEquals(1280, info.codedWidth)
        assertEquals(720, info.codedHeight)
    }

    @Test
    fun `v1_tkhd解析出旋转与编码宽高`() {
        val body = tkhdBody(version = 1, matrix = rot90Matrix230, w = 1920, h = 1080)
        val info = Mp4RotationProbe.parseTkhdBody(body, body.size)
        assertEquals(270, info.rotationDegrees)
        assertEquals(1920, info.codedWidth)
        assertEquals(1080, info.codedHeight)
    }

    @Test
    fun `数据不足返回UNKNOWN`() {
        val full = tkhdBody(version = 0, matrix = rot90Matrix230, w = 1280, h = 720)
        assertEquals(Mp4RotationProbe.UNKNOWN, Mp4RotationProbe.parseTkhdBody(full, 0))
        assertEquals(Mp4RotationProbe.UNKNOWN, Mp4RotationProbe.parseTkhdBody(full, 10))
        assertEquals(Mp4RotationProbe.UNKNOWN, Mp4RotationProbe.parseTkhdBody(full, full.size - 1))
    }

    @Test
    fun `宽高为零时仍返回旋转角`() {
        val body = tkhdBody(version = 0, matrix = identityMatrix230, w = 0, h = 0)
        val info = Mp4RotationProbe.parseTkhdBody(body, body.size)
        assertEquals(0, info.rotationDegrees)
        assertNull(info.codedWidth)
        assertNull(info.codedHeight)
    }

    // ---------- scanVideoTkhd ----------

    @Test
    fun `从完整文件字节里挑出视频轨tkhd`() {
        val videoTkhd = tkhdBody(0, rot90Matrix230, 1280, 720)
        val audioTkhd = tkhdBody(0, identityMatrix230, 0, 0)
        val ftyp = box("ftyp", bytes(0x69, 0x73, 0x6F, 0x6D), bytes(0, 0, 0, 0))
        val moov = box("moov", box("mvhd", ByteArray(4)), trak(audioTkhd, "soun"), trak(videoTkhd, "vide"))
        val buf = concat(ftyp, moov, ByteArray(64)) // 后面再跟点 mdat 之类的垃圾

        val found = Mp4RotationProbe.scanVideoTkhd(buf, buf.size)
        assertArrayEquals(videoTkhd, found)
    }

    @Test
    fun `音频轨在前视频轨在后——只认hdlr为vide的轨`() {
        val videoTkhd = tkhdBody(0, rot90Matrix230, 1280, 720)
        val moov = box(
            "moov",
            trak(tkhdBody(0, identityMatrix230, 0, 0), "soun"),
            trak(videoTkhd, "vide"),
        )
        val found = Mp4RotationProbe.scanVideoTkhd(moov, moov.size)
        assertArrayEquals(videoTkhd, found)
    }

    @Test
    fun `只有音频轨时不猜返回null`() {
        val moov = box("moov", trak(tkhdBody(0, rot90Matrix230, 1280, 720), "soun"))
        assertNull(Mp4RotationProbe.scanVideoTkhd(moov, moov.size))
    }

    @Test
    fun `缺hdlr辨不出类型时不猜返回null`() {
        // trak 里只有 tkhd、没有 mdia/hdlr：不能拿它冒充视频轨。
        val moov = box("moov", box("trak", box("tkhd", tkhdBody(0, rot90Matrix230, 1280, 720))))
        assertNull(Mp4RotationProbe.scanVideoTkhd(moov, moov.size))
    }

    @Test
    fun `moov_body直接作为buffer也能解析`() {
        val videoTkhd = tkhdBody(0, rot90Matrix230, 1280, 720)
        val moovBody = concat(box("mvhd", ByteArray(4)), trak(videoTkhd, "vide"))
        val found = Mp4RotationProbe.scanVideoTkhd(moovBody, moovBody.size)
        assertArrayEquals(videoTkhd, found)
    }

    @Test
    fun `截断与垃圾字节不崩溃`() {
        val videoTkhd = tkhdBody(0, rot90Matrix230, 1280, 720)
        val moov = box("moov", trak(videoTkhd, "vide"))
        // 截到一半：最多返回 null，不能抛。
        Mp4RotationProbe.scanVideoTkhd(moov, moov.size / 2)
        // 全垃圾：返回 null。
        val junk = ByteArray(256) { (it * 31 and 0xFF).toByte() }
        assertNull(Mp4RotationProbe.scanVideoTkhd(junk, junk.size))
    }

    @Test
    fun `找不到视频轨返回null`() {
        val ftyp = box("ftyp", bytes(0x69, 0x73, 0x6F, 0x6D))
        assertNull(Mp4RotationProbe.scanVideoTkhd(ftyp, ftyp.size))
    }
}
