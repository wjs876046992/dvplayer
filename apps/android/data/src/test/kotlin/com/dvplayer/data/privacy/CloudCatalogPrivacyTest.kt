package com.dvplayer.data.privacy

import android.content.Context
import com.dvplayer.core.SourceConfig
import com.dvplayer.data.CloudCatalogRepository
import com.dvplayer.data.ScrapePrefs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CloudCatalogPrivacyTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val json = Json { ignoreUnknownKeys = true }

    private fun cloudCfg(id: String, kind: String = "p115") =
        SourceConfig(id = id, name = "Cloud-$id", kind = kind, base = "https://example.invalid", credential = "secret-$id")

    @Test
    fun defaultCatalogExcludesPrivateCloudAndScopedViewOnlyPassesOne() = runBlocking {
        val all = listOf(cloudCfg("normal-cloud", "p115"), cloudCfg("private-cloud", "quark"), cloudCfg("emby", "emby"))
        val catalog = CloudCatalogRepository(
            context = context,
            configs = { all },
            scrapePrefs = ScrapePrefs(context),
            onLocalChange = {},
            privateIds = { setOf("private-cloud") },
        )
        val payloads = mutableListOf<String>()
        catalog.gateway = { payload ->
            payloads += payload
            """{"ok":true,"data":{}}"""
        }

        catalog.readWork(1L, 10L)
        val defaultSourceIds = json.parseToJsonElement(payloads.single()).jsonObject
            .getValue("sources").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertEquals(listOf("normal-cloud"), defaultSourceIds)

        payloads.clear()
        val scoped = catalog.scopedForSource("private-cloud")
        scoped.readWork(1L, 11L)
        scoped.readWork(2L, 12L)
        assertEquals(2, payloads.size)
        for (payload in payloads) {
            val ids = json.parseToJsonElement(payload).jsonObject
                .getValue("sources").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
            assertEquals(listOf("private-cloud"), ids)
            assertTrue(!payload.contains("\"normal-cloud\""))
        }
    }

    @Test
    fun scopedViewForUnknownOrNonCloudSourceSendsEmptyCloudSources() = runBlocking {
        val all = listOf(cloudCfg("normal-cloud", "p115"), cloudCfg("server", "emby"))
        val catalog = CloudCatalogRepository(
            context = context,
            configs = { all },
            scrapePrefs = ScrapePrefs(context),
            onLocalChange = {},
        )
        val payloads = mutableListOf<String>()
        catalog.gateway = { payload ->
            payloads += payload
            """{"ok":true,"data":{}}"""
        }
        catalog.scopedForSource("server").readWork(1L, 1L)
        val ids = json.parseToJsonElement(payloads.single()).jsonObject
            .getValue("sources").jsonArray
        assertEquals(0, ids.size)
    }
}
