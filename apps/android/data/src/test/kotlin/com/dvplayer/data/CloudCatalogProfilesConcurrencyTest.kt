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
 * 1. **真并发**：各源拉取耗时之和明显超过整轮墙钟（串行时两者约等于 1:1）；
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

        // 事件流：网关进出与回调的先后顺序，用来判「流式」而不完全依赖墙钟。
        val events = Collections.synchronizedList(mutableListOf<String>())
        repository.gateway = { payload ->
            val id = sourceOf(payload)
            events += "gw-enter:$id"
            Thread.sleep(delays.getValue(id))
            events += "gw-exit:$id"
            profileJson(id)
        }

        val started = System.currentTimeMillis()
        val callbacks = mutableListOf<Pair<String, Long>>()
        runBlocking {
            repository.profiles { id, result ->
                assertTrue("结果应当成功：$id", result.isSuccess)
                callbacks += id to (System.currentTimeMillis() - started)
                events += "cb:$id"
            }
        }
        val wall = System.currentTimeMillis() - started

        // 并发口径：各源延时之和（900ms）应明显超过整轮墙钟（并发时 ≈ 最慢
        // 一档 ~300ms）。要求至少多出 30%，给足慢机器抖动；串行时两者约 1:1，
        // 该断言必失败。
        val totalDelay = delays.values.sum()
        println("profiles 并发口径：整轮 ${wall}ms，各源延时之和 ${totalDelay}ms（串行应 ≈ 1:1）")
        println("profiles 事件序：$events")
        assertTrue(
            "拉取没有重叠（疑似串行）：各源延时之和 ${totalDelay}ms，整轮 ${wall}ms",
            totalDelay > wall * 1.3,
        )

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