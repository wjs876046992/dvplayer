package com.dvplayer.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SessionArtworkFeed] 的语义钉桩：系统组件封面的「异步取图 + 静默降级」。
 *
 * 1. 无路径 / 空白路径不取图，保持无封面（系统默认图标）；
 * 2. 取图成功才交付封面；失败（异常 / null）静默，不打扰播放；
 * 3. 路径先 trim 再取（核心路径两端空白不该导致取图失败）；
 * 4. 重复 start 取消上一次在途取图：旧封面对新会话晚到不能覆盖；
 * 5. cancel 之后在途取图即使完成也不交付。
 *
 * 泛型 [T] 用 String 注入，测试不碰 Android 图形栈；取图通道本身的缓存 /
 * 并发语义由 data 模块的 DvRepositoryImageLoadTest 钉。
 */
class SessionArtworkFeedTest {

    /** 轮询等条件成立（取图跑在 IO 线程上，没有确定性完成信号）。 */
    private suspend fun waitFor(timeoutMs: Long = 5_000, cond: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!cond()) delay(10)
        }
    }

    @Test
    fun blankPathDoesNotLoad() = runBlocking {
        val loaded = mutableListOf<String>()
        val delivered = mutableListOf<String>()
        val feed = SessionArtworkFeed<String>(
            load = { p -> loaded.add(p); "art" },
            onArtwork = { delivered.add(it) },
        )

        assertNull("空白路径不该有在途任务", feed.start(null))
        assertNull(feed.start(""))
        assertNull(feed.start("   "))
        delay(100)

        assertTrue("空白 / null 路径不能取图", loaded.isEmpty())
        assertTrue("空白 / null 路径不能交付封面", delivered.isEmpty())
    }

    @Test
    fun successDeliversArtwork() = runBlocking {
        val loaded = mutableListOf<String>()
        val delivered = mutableListOf<String>()
        val feed = SessionArtworkFeed<String>(
            load = { p -> loaded.add(p); "cover-of-$p" },
            onArtwork = { delivered.add(it) },
        )

        feed.start("s1:poster")
        waitFor { delivered.isNotEmpty() }

        assertEquals(listOf("s1:poster"), loaded)
        assertEquals(listOf("cover-of-s1:poster"), delivered)
    }

    @Test
    fun pathIsTrimmedBeforeLoad() = runBlocking {
        val loaded = mutableListOf<String>()
        val feed = SessionArtworkFeed<String>(
            load = { p -> loaded.add(p); "art" },
            onArtwork = { },
        )

        feed.start("  s1:poster  ")
        waitFor { loaded.isNotEmpty() }

        assertEquals("取图路径必须先 trim", listOf("s1:poster"), loaded)
    }

    @Test
    fun loadFailureStaysSilent() = runBlocking {
        val delivered = mutableListOf<String>()
        val feed = SessionArtworkFeed<String>(
            load = { throw IllegalStateException("源挂了") },
            onArtwork = { delivered.add(it) },
        )

        feed.start("s1:poster")?.join()
        delay(50)

        assertTrue("取图失败必须静默降级为无封面", delivered.isEmpty())
    }

    @Test
    fun nullResultStaysSilent() = runBlocking {
        val delivered = mutableListOf<String>()
        val feed = SessionArtworkFeed<String>(
            load = { null },
            onArtwork = { delivered.add(it) },
        )

        feed.start("s1:poster")?.join()
        delay(50)

        assertTrue("取不到图（null）必须静默降级为无封面", delivered.isEmpty())
    }

    @Test
    fun restartCancelsPreviousInflightLoad() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val oldStarted = CompletableDeferred<Unit>()
        val loaded = mutableListOf<String>()
        val delivered = mutableListOf<String>()
        var previousCancelled = false
        val feed = SessionArtworkFeed<String>(
            load = { p ->
                loaded.add(p)
                if (p == "old") {
                    oldStarted.complete(Unit)
                    try {
                        gate.await()
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        previousCancelled = true
                        throw ce
                    }
                    "stale-old"
                } else {
                    "fresh-new"
                }
            },
            onArtwork = { delivered.add(it) },
        )

        feed.start("old")
        oldStarted.await()
        feed.start("new")
        waitFor { delivered.contains("fresh-new") }
        waitFor { previousCancelled }

        // 旧取图被取消：即使它的闸门后来放行，过期封面也不能交付。
        gate.complete(Unit)
        delay(100)
        assertEquals("只交付新会话的封面", listOf("fresh-new"), delivered)
        assertTrue("旧取图必须真的被取消", previousCancelled)
    }

    @Test
    fun cancelStopsDeliveryOfInflightLoad() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val delivered = mutableListOf<String>()
        val feed = SessionArtworkFeed<String>(
            load = {
                started.complete(Unit)
                gate.await()
                "late-art"
            },
            onArtwork = { delivered.add(it) },
        )

        feed.start("s1:poster")
        started.await()
        feed.cancel()
        gate.complete(Unit)
        delay(100)

        assertTrue("cancel 之后在途取图不得交付", delivered.isEmpty())
    }
}