package com.dvplayer.data.download

import com.dvplayer.core.HttpHeader
import com.dvplayer.core.PlaySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 下载副本裁决的纯函数口径：有副本 / 文件缺失 / 无记录三态，以及副本替换
 * 播放地址时改哪些字段（url 换本地路径、鉴权头清空、直读置真、续播点保留）。
 * 另覆盖「下载」源条目点开的跳转裁决三态（可连跳原源 / 不可连或已删留本地 /
 * 无记录留本地）。
 */
class DownloadIndexTest {

    private val entry = DownloadIndex.Entry(path = "/sdcard/dl/a.mp4", title = "电影")

    // ---------------------------------------------------------------- 三态

    @Test
    fun `有记录且文件实存给记录`() {
        val got = DownloadIndex.resolveLocalEntry(
            itemId = "s-1:a",
            lookup = { if (it == "s-1:a") entry else null },
            fileExists = { true },
        )
        assertEquals(entry, got)
    }

    @Test
    fun `有记录但文件缺失回退网络`() {
        // 用户在文件管理器里删了文件：记录还在，裁决按缺失走（回退网络直链）。
        val got = DownloadIndex.resolveLocalEntry(
            itemId = "s-1:a",
            lookup = { if (it == "s-1:a") entry else null },
            fileExists = { false },
        )
        assertNull(got)
    }

    @Test
    fun `无记录回退网络`() {
        val got = DownloadIndex.resolveLocalEntry(
            itemId = "s-1:a",
            lookup = { null },
            fileExists = { true },
        )
        assertNull(got)
    }

    @Test
    fun `记录路径空串按缺失处理`() {
        val got = DownloadIndex.resolveLocalEntry(
            itemId = "s-1:a",
            lookup = { DownloadIndex.Entry(path = "", title = "x") },
            fileExists = { true },
        )
        assertNull(got)
    }

    // ---------------------------------------------------------------- 替换

    @Test
    fun `替换换地址清鉴权头置直读并保留续播点`() {
        val base = PlaySource(
            itemId = "s-1:a",
            title = "电影",
            url = "https://nas.example.com/Videos/a/stream?Static=true",
            headers = listOf(HttpHeader("X-Emby-Token", "tok")),
            isDirect = true,
            positionSeconds = 120,
            durationSeconds = 3600,
        )
        val got = DownloadIndex.asLocalPlaySource(base, entry, "s-1:a")
        assertEquals("/sdcard/dl/a.mp4", got.url)
        assertEquals(emptyList<HttpHeader>(), got.headers)
        assertEquals(true, got.isDirect)
        // 续播点 / 时长 / 标题等元信息保留原解析结果。
        assertEquals(120, got.positionSeconds)
        assertEquals(3600, got.durationSeconds)
        assertEquals("电影", got.title)
    }

    @Test
    fun `断网无解析结果时用索引标题构造`() {
        val got = DownloadIndex.asLocalPlaySource(null, entry, "s-1:a")
        assertEquals("s-1:a", got.itemId)
        assertEquals("/sdcard/dl/a.mp4", got.url)
        assertEquals("电影", got.title)
        assertEquals(emptyList<HttpHeader>(), got.headers)
        assertEquals(true, got.isDirect)
    }

    @Test
    fun `preferLocal 无副本时原样返回`() {
        // 单例索引没装文件时 localEntryFor 为 null：preferLocal 必须透传。
        val base = PlaySource(
            itemId = "s-never:a",
            url = "https://nas.example.com/Videos/a/stream",
        )
        assertSame(base, DownloadIndex.preferLocal(base))
    }

    // ---------------------------------------------------------------- 点开跳回原源三态

    /** 索引里「电影」这个文件名主干对应原条目 `s-1:movie-1`。 */
    private fun jumpLookup(title: String): List<String> =
        if (title == "电影") listOf("s-1:movie-1") else emptyList()

    @Test
    fun `有记录且源可连跳原源详情`() {
        // 三态 ①：索引有原记录、源当前可连 → 返回原条目 id（进原源完整详情）。
        val got = DownloadIndex.resolveOriginalJumpTarget(
            fileTitle = "电影",
            lookupByFileTitle = ::jumpLookup,
            sourceExists = { it == "s-1" },
            sourceConnected = { it == "s-1" },
        )
        assertEquals("s-1:movie-1", got)
    }

    @Test
    fun `有记录但源不可连留本地详情`() {
        // 三态 ②（临时不可连）：源还在列表里但连接不正常 → null，留在本地详情。
        val got = DownloadIndex.resolveOriginalJumpTarget(
            fileTitle = "电影",
            lookupByFileTitle = ::jumpLookup,
            sourceExists = { it == "s-1" },
            sourceConnected = { false },
        )
        assertNull(got)
    }

    @Test
    fun `源已删按不可连留本地详情`() {
        // 三态 ②（删源遗留）：源被删 = 不在源列表（sourceExists 为 false），
        // 即使连接状态残留也不跳——「删源留孤儿记录」走这一态。
        val got = DownloadIndex.resolveOriginalJumpTarget(
            fileTitle = "电影",
            lookupByFileTitle = ::jumpLookup,
            sourceExists = { false },
            sourceConnected = { true },
        )
        assertNull(got)
    }

    @Test
    fun `无记录留本地详情`() {
        // 三态 ③：孤儿文件 / 手改目录——索引没有这条 → null，留在本地详情。
        val got = DownloadIndex.resolveOriginalJumpTarget(
            fileTitle = "手改的文件名",
            lookupByFileTitle = ::jumpLookup,
            sourceExists = { it == "s-1" },
            sourceConnected = { it == "s-1" },
        )
        assertNull(got)
    }

    @Test
    fun `同名冲突取第一条源可连的`() {
        // 同名两部都下过（最终文件名相同的已知边界）：第一条源不可连、
        // 第二条可连时跳第二条，不因顺序误判成不可连。
        val got = DownloadIndex.resolveOriginalJumpTarget(
            fileTitle = "电影",
            lookupByFileTitle = { listOf("s-1:movie-1", "s-2:movie-2") },
            sourceExists = { it == "s-1" || it == "s-2" },
            sourceConnected = { it == "s-2" },
        )
        assertEquals("s-2:movie-2", got)
    }

    @Test
    fun `空标题不跳`() {
        // 防御：标题空串（畸形条目）不参与匹配，避免误跳。
        val got = DownloadIndex.resolveOriginalJumpTarget(
            fileTitle = "",
            lookupByFileTitle = { emptyList() },
            sourceExists = { true },
            sourceConnected = { true },
        )
        assertNull(got)
    }
}