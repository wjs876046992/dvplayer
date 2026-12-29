package com.dvplayer.data.trakt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 纯解析函数：设备码 / token / 用户名 / playback / 搜索响应。
 * 用 Trakt 文档里的真实响应形状喂，解析不动的一律跳过不抛。
 */
class TraktParsingTest {

    @Test
    fun `parse device code response`() {
        val code = parseDeviceCode(
            """
            {
              "device_code": "abcd1234",
              "user_code": "WQTV-BMLK",
              "expires_in": 600,
              "interval": 5,
              "verification_url": "https://trakt.tv/activate",
              "verification_url_expired": "https://trakt.tv/activate/expired"
            }
            """.trimIndent(),
        )
        assertEquals("abcd1234", code.deviceCode)
        assertEquals("WQTV-BMLK", code.userCode)
        assertEquals("https://trakt.tv/activate", code.verificationUrl)
        assertEquals(600L, code.expiresIn)
        assertEquals(5L, code.interval)
    }

    @Test
    fun `device code interval is floored at two seconds`() {
        // Trakt 偶尔给 0 / 1：轮询太密会被限流，兜底到 2（与桌面同）。
        val code = parseDeviceCode(
            """{"device_code":"a","user_code":"b","interval":0}""",
        )
        assertEquals(2L, code.interval)
    }

    @Test
    fun `malformed device code response throws http error`() {
        try {
            parseDeviceCode("""{"user_code":"b"}""")
            throw AssertionError("应抛 TraktError")
        } catch (e: TraktError.Http) {
            assertEquals(0, e.status)
        }
    }

    @Test
    fun `parse token response with created_at`() {
        val token = parseTokenResponse(
            """
            {
              "access_token": "acc",
              "refresh_token": "ref",
              "created_at": 1700000000,
              "expires_in": 604800,
              "token_type": "bearer",
              "scope": "public"
            }
            """.trimIndent(),
        )
        assertEquals("acc", token.accessToken)
        assertEquals("ref", token.refreshToken)
        assertEquals(1700000000L + 604800L, token.expiresAt)
        assertNull(token.username)
    }

    @Test
    fun `token refresh keeps the previous username`() {
        // token 响应里没有用户名：刷新时把旧的带过去，别把「已连接：xxx」洗掉。
        val token = parseTokenResponse(
            """{"access_token":"a2","refresh_token":"r2","expires_in":3600}""",
            previousUsername = "wcl",
        )
        assertEquals("wcl", token.username)
    }

    @Test
    fun `parse username from users settings`() {
        assertEquals("wcl", parseUsername("""{"user":{"username":"wcl","private":false}}"""))
        assertNull(parseUsername("""{"user":{}}"""))
    }

    @Test
    fun `parse playback entries for movie and show`() {
        val entries = parsePlaybackEntries(
            """
            [
              {
                "progress": 1.0,
                "paused_at": null,
                "id": 11,
                "movie": {"title": "Dune", "year": 2021, "ids": {"trakt": 538804, "slug": "dune-2021"}},
                "updated_at": "2026-01-01T00:00:00Z"
              },
              {
                "progress": 42.5,
                "id": 12,
                "episode": {"season": 2, "number": 5},
                "show": {"title": "Attack on Titan", "year": 2013, "ids": {"trakt": 1, "slug": "aot"}}
              },
              {"progress": 10.0, "id": 13},
              {"id": 14, "movie": {"ids": {}}}
            ]
            """.trimIndent(),
        )
        assertEquals(2, entries.size)
        val movie = entries[0]
        assertEquals("movie", movie.kind)
        assertEquals(538804, movie.traktId)
        assertEquals(1.0, movie.progress, 1e-9)
        val show = entries[1]
        assertEquals("show", show.kind)
        assertEquals(1, show.traktId)
        assertEquals(2, show.season)
        assertEquals(5, show.episode)
        assertEquals(42.5, show.progress, 1e-9)
    }

    @Test
    fun `playback parse of non-array or empty body yields nothing`() {
        assertEquals(emptyList<TraktPlaybackEntry>(), parsePlaybackEntries("[]"))
        assertEquals(emptyList<TraktPlaybackEntry>(), parsePlaybackEntries("{}"))
        assertEquals(emptyList<TraktPlaybackEntry>(), parsePlaybackEntries("not json"))
    }

    @Test
    fun `parse search items with wrapped payload`() {
        // 标题搜索的每条包一层 show / movie。
        val items = parseSearchItems(
            """
            [
              {"score": 0.9, "show": {"title": "Attack on Titan", "year": 2013,
               "ids": {"trakt": 1389, "slug": "attack-on-titan", "tmdb": 1429}}},
              {"score": 0.1, "show": {"title": "No ids", "ids": {}}}
            ]
            """.trimIndent(),
            "show",
        )
        assertEquals(1, items.size)
        assertEquals(1389, items[0].traktId)
        assertEquals("attack-on-titan", items[0].slug)
        assertEquals(2013, items[0].year)
    }

    @Test
    fun `parse search items flat payload`() {
        // id 查询带 type 参数时可能平铺：包层缺失按平铺处理（与桌面 ?? entry 同）。
        val items = parseSearchItems(
            """[{"title": "Dune", "year": 2021, "ids": {"trakt": 538804}}]""",
            "movie",
        )
        assertEquals(1, items.size)
        assertEquals(538804, items[0].toMatch("movie").traktId)
    }

    @Test
    fun `error detail prefers error_description and is capped`() {
        // 详情文本不含状态码前缀：前缀由 TraktError.Http 统一拼。
        val msg = composeTraktErrorDetail(
            """{"error":"invalid_grant","error_description":"refresh token revoked"}""",
        )
        assertEquals("refresh token revoked", msg)

        // 没有 error_description 时取 error 字段。
        assertEquals(
            "invalid_grant",
            composeTraktErrorDetail("""{"error":"invalid_grant"}"""),
        )

        // 非 JSON 原文也清洗（换行压掉）。
        assertEquals("boom line2", composeTraktErrorDetail("boom\nline2"))

        // 空 body 回空串：TraktError.Http 据此只报状态码。
        assertEquals("", composeTraktErrorDetail(""))
        assertEquals("Trakt 返回 502", TraktError.Http(502, "").message)

        // 超长截断。
        val long = composeTraktErrorDetail("x".repeat(300))
        assertEquals(201, long.length)
        assertEquals('…', long.last())
    }

    @Test
    fun `clean title strips group and episode markers`() {
        // 与桌面 MediaText.clean 同语义。
        assertEquals("异能寻生机", cleanTraktTitle("异能寻生机（76集） - SKIT"))
        assertEquals("某剧", cleanTraktTitle("某剧 (12集)"))
        assertEquals("普通标题", cleanTraktTitle("  普通标题  "))
        // 清完为空就原样返回（不挂到空标题上）。
        assertEquals("（12集）", cleanTraktTitle("（12集）"))
        assertEquals("", cleanTraktTitle(null))
    }
}