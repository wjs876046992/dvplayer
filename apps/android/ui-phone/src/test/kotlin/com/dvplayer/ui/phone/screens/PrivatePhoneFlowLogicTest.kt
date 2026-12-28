package com.dvplayer.ui.phone.screens

import com.dvplayer.core.SourceConfig
import com.dvplayer.ui.phone.MediaStack
import com.dvplayer.ui.phone.PhoneRoute
import com.dvplayer.ui.phone.canRenderRouteForSession
import com.dvplayer.ui.phone.hasPrivateRootRoute
import com.dvplayer.ui.phone.normalFallbackSourceId
import com.dvplayer.ui.phone.routeBelongsToSource
import com.dvplayer.ui.phone.shouldResetSourcePointer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 验证隐私会话的栈裁剪、路由守卫、持久源指针重置判定与流程互斥状态。
 */
class PrivatePhoneFlowLogicTest {

    @Test
    fun `resetToSources collapses private root and children to Sources`() {
        val stack = MediaStack(PhoneRoute.Sources)
        stack.push(PhoneRoute.SourceHome("src-lock"))
        stack.push(PhoneRoute.Category("src-lock", "lib-1", "电影"))
        stack.push(PhoneRoute.Detail("src-lock:item-1"))

        stack.resetToSources()

        assertEquals(listOf(PhoneRoute.Sources), stack.routes.toList())
        assertEquals(1, stack.size)
    }

    @Test
    fun `switchToSourceHome replaces private root so back lands on Sources`() {
        val stack = MediaStack(PhoneRoute.Sources)
        stack.push(PhoneRoute.SourceHome("src-lock"))
        stack.push(PhoneRoute.Detail("src-lock:item-1"))

        stack.switchToSourceHome("src-normal")

        assertEquals(
            listOf(PhoneRoute.Sources, PhoneRoute.SourceHome("src-normal")),
            stack.routes.toList(),
        )
        stack.pop()
        assertEquals(PhoneRoute.Sources, stack.routes.last())
    }

    @Test
    fun `removeSourceRoutes drops every route belonging to target and keeps other sources`() {
        val stack = MediaStack(PhoneRoute.Sources)
        val routes = listOf(
            PhoneRoute.SourceHome("src-a"),
            PhoneRoute.Category("src-a", "l1", "库"),
            PhoneRoute.MyMedia("src-a"),
            PhoneRoute.ManageMedia("src-a"),
            PhoneRoute.CloudFolder("src-a", null),
            PhoneRoute.CloudLibrary(11L, "网盘库A", privateSourceId = "src-a"),
            PhoneRoute.Detail("src-a:123"),
        )
        val kept = listOf(
            PhoneRoute.SourceHome("src-b"),
            PhoneRoute.CloudFolder("src-b", null),
            PhoneRoute.CloudLibrary(22L, "普通网盘库"),
            PhoneRoute.Detail("src-b:456"),
        )
        routes.forEach { stack.push(it) }
        kept.forEach { stack.push(it) }

        stack.removeSourceRoutes("src-a")

        assertEquals(listOf(PhoneRoute.Sources) + kept, stack.routes.toList())
        assertFalse(stack.routes.any { it is PhoneRoute.SourceHome && it.sourceId == "src-a" })
    }

    @Test
    fun `routeBelongsToSource matches item prefix and explicit cloud owner`() {
        assertTrue(routeBelongsToSource(PhoneRoute.Detail("src-a:9"), "src-a"))
        assertFalse(routeBelongsToSource(PhoneRoute.Detail("src-a:9"), "src-a-extra"))
        assertTrue(routeBelongsToSource(PhoneRoute.CloudLibrary(1L, "t", privateSourceId = "src-a"), "src-a"))
        assertFalse(routeBelongsToSource(PhoneRoute.CloudLibrary(1L, "t"), "src-a"))
        assertFalse(routeBelongsToSource(PhoneRoute.Sources, "src-a"))
    }

    @Test
    fun `route guard requires matching in-memory session for every private route`() {
        val privateIds = setOf("src-lock")
        val isPrivate: (String) -> Boolean = { it in privateIds }
        val privateRoutes = listOf(
            PhoneRoute.SourceHome("src-lock"),
            PhoneRoute.Category("src-lock", "lib", "库"),
            PhoneRoute.MyMedia("src-lock"),
            PhoneRoute.ManageMedia("src-lock"),
            PhoneRoute.CloudFolder("src-lock", null),
            PhoneRoute.CloudLibrary(7L, "云库", privateSourceId = "src-lock"),
            PhoneRoute.Detail("src-lock:123"),
        )
        for (route in privateRoutes) {
            assertFalse("无会话不得渲染隐私路由 $route", canRenderRouteForSession(route, null, isPrivate))
            assertFalse("其它会话不得渲染隐私路由 $route", canRenderRouteForSession(route, "src-other", isPrivate))
            assertTrue("匹配会话应渲染隐私路由 $route", canRenderRouteForSession(route, "src-lock", isPrivate))
        }
        assertFalse(
            "带子会话标记的云目录在无会话时不可渲染",
            canRenderRouteForSession(
                PhoneRoute.CloudFolder("src-normal", null, privateSourceId = "src-lock"),
                null,
                isPrivate,
            ),
        )
        val normalRoutes = listOf(
            PhoneRoute.Sources,
            PhoneRoute.SourceHome("src-normal"),
            PhoneRoute.Detail("src-normal:1"),
            PhoneRoute.CloudLibrary(8L, "普通云库"),
        )
        for (route in normalRoutes) {
            assertTrue(canRenderRouteForSession(route, null, isPrivate))
            assertTrue(canRenderRouteForSession(route, "src-lock", isPrivate))
        }
    }

    @Test
    fun `fallback observer helper detects whether private root still on stack`() {
        val withRoot = listOf(PhoneRoute.Sources, PhoneRoute.SourceHome("src-lock"), PhoneRoute.Detail("src-lock:1"))
        val withoutRoot = listOf(PhoneRoute.Sources, PhoneRoute.Detail("src-lock:1"))
        assertTrue(hasPrivateRootRoute(withRoot, "src-lock"))
        assertFalse(hasPrivateRootRoute(withoutRoot, "src-lock"))
    }

    @Test
    fun `persistent pointer reset and fallback only pick non-private sources`() {
        assertTrue(shouldResetSourcePointer("src-a", "src-a") { it == "src-a" })
        assertFalse(shouldResetSourcePointer("src-b", "src-a") { it == "src-a" })
        assertFalse(shouldResetSourcePointer("src-a", "src-a") { false })
        assertFalse(shouldResetSourcePointer(null, "src-a") { true })

        val normal = listOf(
            SourceConfig(id = "src-b", name = "B", kind = "emby", base = "http://b"),
            SourceConfig(id = "src-c", name = "C", kind = "emby", base = "http://c"),
        )
        assertEquals("src-b", normalFallbackSourceId("src-a", normal))
        assertEquals("src-b", normalFallbackSourceId("src-b", normal))
        assertNull(normalFallbackSourceId("src-a", emptyList<SourceConfig>()))
    }

    @Test
    fun `flow controller rejects repeated open and concurrent unlock or close while busy`() {
        val controller = PrivateFlowController()
        assertTrue(controller.openList())
        assertTrue(controller.flowOpen)
        assertFalse(controller.openList())

        controller.showPassword("src-lock", forManage = false)
        assertTrue(controller.tryBeginVerify())
        assertFalse(controller.tryBeginVerify())
        assertFalse(controller.canInteractWithRows)
        assertFalse(controller.openList())
        assertFalse(controller.close())
        controller.finishVerify()
        assertTrue(controller.canInteractWithRows)

        controller.showList()
        assertTrue(controller.tryBeginUnlock("src-lock"))
        assertEquals("src-lock", controller.unlockingSourceId)
        assertFalse(controller.tryBeginUnlock("src-other"))
        assertFalse(controller.tryBeginVerify())
        assertFalse(controller.openList())
        assertFalse(controller.close())

        controller.finishUnlock()
        assertNull(controller.unlockingSourceId)
        assertTrue(controller.canInteractWithRows)
        assertTrue(controller.canCloseFlow)
        assertTrue(controller.close())
        assertFalse(controller.flowOpen)
    }
}
