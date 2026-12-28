package com.dvplayer.data

import com.dvplayer.core.PlaySource
import com.dvplayer.core.SourceConfig
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 下一集预加载的三块语义：触发时机（[NextEpisodePrefetch.nextToPrefetch]）、
 * 缓存 / 退避 / 在途去重（take / prefetch）、网盘条目跳过（isCloudItemId）。
 *
 * 预热只测不联网的边界（原盘 / 本地文件返回 0）；HTTP 预热路径不在此覆盖。
 * 时间与桌面端同一套常量：提前量 90 秒、缓存 10 分钟、失败退避 30 秒。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NextEpisodePrefetchTest {

    private var now = 1_000_000L

    @Before
    fun setUp() {
        now = 1_000_000L
        NextEpisodePrefetch.nowMs = { now }
        NextEpisodePrefetch.clear()
    }

    @After
    fun tearDown() {
        NextEpisodePrefetch.clear()
        NextEpisodePrefetch.nowMs = { System.currentTimeMillis() }
    }

    private fun source(itemId: String, url: String = "https://example.com/$itemId.mp4") =
        PlaySource(itemId = itemId, url = url, durationSeconds = 100)

    // ------------------------------------------------------------ 触发时机

    @Test
    fun `剩余不足 90 秒才触发`() {
        // 剩 80 秒：在提前量内。
        assertEquals(
            "s2",
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = false,
                positionMs = 100_000, durationMs = 180_000,
                outroStartMs = null, nextItemId = "s2",
            ),
        )
        // 剩 91 秒：还没到提前量。
        assertNull(
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = false,
                positionMs = 89_000, durationMs = 180_000,
                outroStartMs = null, nextItemId = "s2",
            ),
        )
        // 正好 90 秒：边界算触发（<=）。
        assertEquals(
            "s2",
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = false,
                positionMs = 90_000, durationMs = 180_000,
                outroStartMs = null, nextItemId = "s2",
            ),
        )
    }

    @Test
    fun `没起播或时长未知不触发`() {
        // 位置还是 0：剩余时长算不出来。
        assertNull(
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = false,
                positionMs = 0, durationMs = 180_000,
                outroStartMs = null, nextItemId = "s2",
            ),
        )
        // 时长未知（服务端没给、内核也没报）。
        assertNull(
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = false,
                positionMs = 60_000, durationMs = 0,
                outroStartMs = null, nextItemId = "s2",
            ),
        )
    }

    @Test
    fun `开关关闭或已播完或原盘或没有下一集都不触发`() {
        val base = mapOf(
            "positionMs" to 170_000L, "durationMs" to 180_000L,
            "outroStartMs" to null, "nextItemId" to "s2",
        )
        assertNull(
            NextEpisodePrefetch.nextToPrefetch(
                enabled = false, ended = false, disc = false,
                positionMs = 170_000, durationMs = 180_000,
                outroStartMs = null, nextItemId = "s2",
            ),
        )
        assertNull(
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = true, disc = false,
                positionMs = 170_000, durationMs = 180_000,
                outroStartMs = null, nextItemId = "s2",
            ),
        )
        assertNull(
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = true,
                positionMs = 170_000, durationMs = 180_000,
                outroStartMs = null, nextItemId = "s2",
            ),
        )
        // 最后一集：没有下一集。
        assertNull(
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = false,
                positionMs = 170_000, durationMs = 180_000,
                outroStartMs = null, nextItemId = null,
            ),
        )
        assertNull(
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = false,
                positionMs = 170_000, durationMs = 180_000,
                outroStartMs = null, nextItemId = "  ",
            ),
        )
        base // 占位：上面用例各自展开参数，便于逐条读。
    }

    @Test
    fun `起播前 3 秒内不预取（无片尾标记）`() {
        // 剩 2 秒：太贴近结束，预取来不及也用不上。
        assertNull(
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = false,
                positionMs = 178_000, durationMs = 180_000,
                outroStartMs = null, nextItemId = "s2",
            ),
        )
        // 剩 3 秒：正好到保护线，触发。
        assertEquals(
            "s2",
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = false,
                positionMs = 177_000, durationMs = 180_000,
                outroStartMs = null, nextItemId = "s2",
            ),
        )
    }

    @Test
    fun `片尾标记按片尾起点算剩余`() {
        // 整片 30 分钟、片尾从 28 分钟开始：播到 5 分钟时离整片结束还远，
        // 但离片尾起点也远——不触发。
        assertNull(
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = false,
                positionMs = 300_000, durationMs = 1_800_000,
                outroStartMs = 1_680_000, nextItemId = "s2",
            ),
        )
        // 播进片尾（27:50，距片尾起点 10 秒）：马上就会跳走，立刻取。
        assertEquals(
            "s2",
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = false,
                positionMs = 1_670_000, durationMs = 1_800_000,
                outroStartMs = 1_680_000, nextItemId = "s2",
            ),
        )
    }

    @Test
    fun `误触的片尾标记忽略按整片算`() {
        // 标记贴着片尾（离结束不到 1 秒）：当误触，忽略，按整片长算剩余。
        // 此时距整片结束 25 分钟，不触发。
        assertNull(
            NextEpisodePrefetch.nextToPrefetch(
                enabled = true, ended = false, disc = false,
                positionMs = 300_000, durationMs = 1_800_000,
                outroStartMs = 1_799_500, nextItemId = "s2",
            ),
        )
    }

    // ------------------------------------------------------------ 缓存与退避

    @Test
    fun `预取成功后 take 取得到且取走即删`() = runBlocking {
        var resolved = 0
        val started = NextEpisodePrefetch.prefetch(
            "s2", isCloud = false,
            resolve = { resolved++; source("s2") },
            warm = { 1024 },
        )
        assertTrue(started)
        assertEquals(1, resolved)

        val taken = NextEpisodePrefetch.take("s2")
        assertEquals("https://example.com/s2.mp4", taken?.url)
        // 取走即删：第二次拿不到（同桌面端）。
        assertNull(NextEpisodePrefetch.take("s2"))
    }

    @Test
    fun `预热失败记退避不重试`() = runBlocking {
        var resolved = 0
        val first = NextEpisodePrefetch.prefetch(
            "s2", isCloud = false,
            resolve = { resolved++; source("s2") },
            warm = { -1 },
        )
        assertFalse(first)
        assertEquals(1, resolved)
        // 30 秒内：退避中，canStart 拒绝、prefetch 也不发起。
        assertFalse(NextEpisodePrefetch.canStart("s2"))
        assertFalse(
            NextEpisodePrefetch.prefetch(
                "s2", isCloud = false,
                resolve = { resolved++; source("s2") },
                warm = { 1024 },
            ),
        )
        assertEquals(1, resolved)
        // 30 秒后：退避过期，可以再试。
        now += 31_000
        assertTrue(NextEpisodePrefetch.canStart("s2"))
        assertTrue(
            NextEpisodePrefetch.prefetch(
                "s2", isCloud = false,
                resolve = { resolved++; source("s2") },
                warm = { 1024 },
            ),
        )
        assertEquals(2, resolved)
    }

    @Test
    fun `解析抛错同样记退避`() = runBlocking {
        val failed = NextEpisodePrefetch.prefetch(
            "s2", isCloud = false,
            resolve = { throw IllegalStateException("核心未加载") },
            warm = { 1024 },
        )
        assertFalse(failed)
        assertFalse(NextEpisodePrefetch.canStart("s2"))
    }

    @Test
    fun `同一集在途只跑一份`() = runBlocking {
        var resolved = 0
        // 第一个用 UNDISPATCHED 起跑：同步跑到第一次挂起（进 withContext 前
        // 已标记在途），第二个再进来就会被去重挡掉。
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            NextEpisodePrefetch.prefetch(
                "s2", isCloud = false,
                resolve = {
                    kotlinx.coroutines.delay(50)
                    resolved++
                    source("s2")
                },
                warm = { 1024 },
            )
        }
        val second = async {
            NextEpisodePrefetch.prefetch(
                "s2", isCloud = false,
                resolve = { resolved++; source("s2") },
                warm = { 1024 },
            )
        }
        assertTrue(first.await())
        assertFalse(second.await())
        assertEquals(1, resolved)
        // 完成后在缓存里：take 能拿到。
        assertEquals("https://example.com/s2.mp4", NextEpisodePrefetch.take("s2")?.url)
    }

    @Test
    fun `缓存 10 分钟过期`() = runBlocking {
        NextEpisodePrefetch.prefetch(
            "s2", isCloud = false,
            resolve = { source("s2") },
            warm = { 1024 },
        )
        // 9 分 59 秒：还在 TTL 内。
        now += 9 * 60_000L + 59_000
        assertEquals("https://example.com/s2.mp4", NextEpisodePrefetch.take("s2")?.url)

        // 重新预取一份，再推过 10 分钟：过期不返回（条目同时被删）。
        NextEpisodePrefetch.prefetch(
            "s2", isCloud = false,
            resolve = { source("s2", "https://example.com/s2-new.mp4") },
            warm = { 1024 },
        )
        now += 10 * 60_000L
        assertNull(NextEpisodePrefetch.take("s2"))
        assertNull(NextEpisodePrefetch.take("s2"))
    }

    @Test
    fun `网盘条目不预取`() = runBlocking {
        var resolved = 0
        val started = NextEpisodePrefetch.prefetch(
            "p115:abc", isCloud = true,
            resolve = { resolved++; source("p115:abc") },
            warm = { 1024 },
        )
        assertFalse(started)
        assertEquals(0, resolved)
        // 网盘判定由调用方按 isCloudItemId 把关，prefetch 的 isCloud 只是兜底
        // 护栏：提前返回、不写缓存也不记失败退避。
    }

    // ------------------------------------------------------------ 网盘判定

    @Test
    fun `网盘源判定按条目的源 kind`() {
        val configs = listOf(
            SourceConfig(id = "s1", name = "网盘", kind = "p115", base = ""),
            SourceConfig(id = "s2", name = "夸克", kind = "quark", base = ""),
            SourceConfig(id = "s3", name = "Emby", kind = "emby", base = "http://x"),
        )
        assertTrue(NextEpisodePrefetch.isCloudItemId("s1:abc", configs))
        assertTrue(NextEpisodePrefetch.isCloudItemId("s2:abc", configs))
        assertFalse(NextEpisodePrefetch.isCloudItemId("s3:abc", configs))
        // 源不在配置里 / 条目没有源段：都不算网盘（预取照常）。
        assertFalse(NextEpisodePrefetch.isCloudItemId("s9:abc", configs))
        assertFalse(NextEpisodePrefetch.isCloudItemId(":abc", configs))
        assertFalse(NextEpisodePrefetch.isCloudItemId("abc", configs))
    }

    // ------------------------------------------------------------ 预热边界

    @Test
    fun `原盘与本地文件不需要预热`() {
        // 原盘：0（不预热也不失败）。
        assertEquals(
            0,
            NextEpisodePrefetch.warmHttp(
                PlaySource(itemId = "d", url = "/mnt/iso/movie.iso", disc = true),
            ),
        )
        // 本地文件路径：没有 HTTP 可热。
        assertEquals(
            0,
            NextEpisodePrefetch.warmHttp(
                PlaySource(itemId = "l", url = "/storage/emulated/0/Movies/a.mkv"),
            ),
        )
    }
}