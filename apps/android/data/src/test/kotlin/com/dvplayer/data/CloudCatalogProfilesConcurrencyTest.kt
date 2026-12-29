package com.dvplayer.data

import android.content.Context
import com.dvplayer.core.CoreException
import com.dvplayer.core.SourceConfig
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Collections

/**
 * 网盘账号资料批量拉取（[CloudCatalogRepository.profiles]）的并发口径。
 *
 * 服务器列表页打开时要把所有 p115 / quark 源的头像 / 昵称 / 会员 / 容量刷一遍。
 * 旧实现逐源串行 await，整页资料时间 = 各源网络耗时之和，一个慢源拖住后面
 * 全部；这里钉住三件事：
 *
 * 1. **真并发**：各源拉取区间存在重叠（串行时任意两源互不重叠）；
 * 2. **逐源流式回报**：快的源拉完就回调，不等最慢的（界面靠这个逐卡点亮，
 *    与 TV 端逐卡拉取同口径）；
 * 3. **逐源隔离失败**：某个源失败只标记它自己，其它源照常返回；
 *    非网盘源（emby / 本地）根本不进批量拉取。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CloudCatalogProfilesConcurrencyTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private fun cloudSource(id: String, kind: String = "p115") = SourceConfig(
        id = id,
        name = "网盘$id",
        kind = kind,
        base = "https://$id.example.com",
        credential = "cookie=$id",
    )

    private fun repo(sources: List<SourceConfig>) = CloudCatalogRepository(
        context = context,
        configs = { sources },
        scrapePrefs = ScrapePrefs(context),
        onLocalChange = {},
    )

    /** 从编码后的请求里取 `query.source`，假网关按它决定这个源的延时 / 结果。 */
    private fun sourceOf(payload: String): String =
        json.parseToJsonElement(payload).jsonObject["query"]?.jsonObject
            ?.get("source")?.jsonPrimitive?.content ?: ""

    private fun profileJson(id: String) =
        """{"ok":true,"data":{"name":"账号-$id","userId":"$id"}}"""

    @Test
    fun profilesFetchConcurrentlyAndStreamPerSource() {
        // 顺序故意把零延时的 fast 放在最后：串行或「等全部完成再一起回报」
        // 都做不到「fast 的回调远早于其它源的网关返回」，只有逐源流式能过。
        val delays = mapOf("slow1" to 300L, "slow2" to 300L, "slow3" to 300L, "fast" to 0L)
        val repository = repo(delays.keys.map { cloudSource(it) })

        // 事件流：网关进出与回调的先后顺序。并发 / 流式判定全部走事件序，
        // 不依赖墙钟绝对值（本机负载下墙钟会抖动，事件序不受影响）。
        val events = Collections.synchronizedList(mutableListOf<String>())
        repository.gateway = { payload ->
            val id = sourceOf(payload)
            events += "gw-enter:$id"
            Thread.sleep(delays.getValue(id))
            events += "gw-exit:$id"
            profileJson(id)
        }

        val callbacks = mutableListOf<String>()
        runBlocking {
            repository.profiles { id, result ->
                assertTrue("结果应当成功：$id", result.isSuccess)
                callbacks += id
                events += "cb:$id"
            }
        }

        // 并发口径（纯事件序）：并发拉取必然存在至少一对源的活跃区间重叠——
        // 两个源都已进入网关而对方尚未退出。逐源串行（一个拉完才拉下一个）
        // 时任意两源的区间都不相交，该断言必失败。
        val ids = delays.keys.toList()
        fun pos(event: String): Int {
            val index = events.indexOf(event)
            assertTrue("缺少事件 $event：$events", index >= 0)
            return index
        }
        val overlap = ids.withIndex().any { (i, a) ->
            ids.withIndex().drop(i + 1).any { (_, b) ->
                pos("gw-enter:$a") < pos("gw-exit:$b") && pos("gw-enter:$b") < pos("gw-exit:$a")
            }
        }
        println("profiles 事件序：$events")
        assertTrue("拉取没有重叠（疑似串行）：事件序 $events", overlap)

        // 流式口径：fast 的回调必须早于任意一个慢源的网关返回。
        val fastCallback = events.indexOf("cb:fast")
        assertTrue("fast 应当有回调", fastCallback >= 0)
        for (slow in listOf("slow1", "slow2", "slow3")) {
            val slowExit = events.indexOf("gw-exit:$slow")
            assertTrue(
                "fast 的回调被 $slow 拖住了（非流式）：事件序 $events",
                slowExit < 0 || fastCallback < slowExit,
            )
        }
        assertEquals("每个源都应回调一次", delays.size, callbacks.size)
    }

    @Test
    fun profilesIsolatePerSourceFailures() {
        val repository = repo(
            listOf(cloudSource("ok1"), cloudSource("bad"), cloudSource("ok2", kind = "quark")),
        )
        repository.gateway = { payload ->
            val id = sourceOf(payload)
            if (id == "bad") """{"ok":false,"error":"风控拦截"}""" else profileJson(id)
        }

        val results = mutableMapOf<String, Result<com.dvplayer.core.CatalogProfile>>()
        runBlocking {
            repository.profiles { id, result -> results[id] = result }
        }

        assertEquals(setOf("ok1", "bad", "ok2"), results.keys)
        assertEquals("账号-ok1", results.getValue("ok1").getOrNull()?.name)
        assertEquals("账号-ok2", results.getValue("ok2").getOrNull()?.name)
        val failure = results.getValue("bad").exceptionOrNull()
        assertTrue("坏源应给出失败结果，实际：${results.getValue("bad")}", failure is CoreException)
        assertTrue("失败原因应保留核心文案", failure!!.message.orEmpty().contains("风控拦截"))
    }

    @Test
    fun profilesSkipNonCloudSources() {
        val repository = repo(
            listOf(
                cloudSource("cloud"),
                SourceConfig(id = "srv", name = "服务器", kind = "emby", base = "http://10.0.0.1:8096"),
                SourceConfig(id = "dir", name = "目录", kind = "local", base = "/tmp"),
                cloudSource("cloud2", kind = "quark"),
            ),
        )
        val requested = Collections.synchronizedList(mutableListOf<String>())
        repository.gateway = { payload ->
            val id = sourceOf(payload)
            requested += id
            profileJson(id)
        }

        runBlocking {
            repository.profiles { _, result -> assertTrue(result.isSuccess) }
        }

        assertEquals("只该拉网盘源的资料", setOf("cloud", "cloud2"), requested.toSet())
    }
}