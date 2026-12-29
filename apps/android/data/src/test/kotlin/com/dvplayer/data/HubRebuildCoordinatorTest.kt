package com.dvplayer.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HubRebuildCoordinatorTest {

    private class FakeHub(val id: Int)

    @Test
    fun removeSourceThenConnectMountsRemainingSourcesExactlyOnce() = runBlocking {
        var nextId = 1
        val opened = mutableListOf<FakeHub>()
        val closed = mutableListOf<FakeHub>()
        val coordinator = HubRebuildCoordinator<FakeHub>(
            close = { closed += it },
            open = { FakeHub(nextId++).also { opened += it } },
        )
        val defaultMounts = mutableListOf<FakeHub>()
        val connectMounts = mutableListOf<FakeHub>()

        val first = coordinator.ensure { defaultMounts += it }
        assertNotNull(first)
        assertEquals(1, opened.size)
        assertTrue("initial open does not remount", defaultMounts.isEmpty())

        coordinator.markDirty() // removeSource
        val second = coordinator.ensureAndMount { connectMounts += it } // connect
        assertNotNull(second)
        assertEquals(2, opened.size)
        assertEquals(listOf(first), closed)
        assertTrue("connect must suppress the rebuild default remount", defaultMounts.isEmpty())
        assertEquals("connect mounts the full source set once", listOf(second), connectMounts)
    }

    @Test
    fun concurrentEnsureWaitsForRebuildMountBeforeReceivingHub() = runBlocking {
        var nextId = 1
        val coordinator = HubRebuildCoordinator<FakeHub>(
            close = {},
            open = { FakeHub(nextId++) },
        )
        val initial = coordinator.ensure { }
        assertNotNull(initial)
        coordinator.markDirty()

        val mountStarted = CompletableDeferred<Unit>()
        val releaseMount = CompletableDeferred<Unit>()
        var rebuildMountCalls = 0
        val rebuilder = async {
            coordinator.ensure { _ ->
                rebuildMountCalls++
                mountStarted.complete(Unit)
                releaseMount.await()
            }
        }
        mountStarted.await()

        var otherMountCalls = 0
        val waiter = async {
            coordinator.ensure { _ -> otherMountCalls++ }
        }
        assertNull(
            "concurrent ensureHub must not receive the empty rebuilt hub",
            withTimeoutOrNull(100) { waiter.await() },
        )

        releaseMount.complete(Unit)
        val rebuilt = rebuilder.await()
        val waited = waiter.await()
        assertNotNull(rebuilt)
        assertNotNull(waited)
        assertTrue(rebuilt === waited)
        assertTrue(rebuilt !== initial)
        assertEquals(1, rebuildMountCalls)
        assertEquals(0, otherMountCalls)
    }

    @Test
    fun ensureAndMountWithoutRebuildStillMountsOnce() = runBlocking {
        var openedCount = 0
        val coordinator = HubRebuildCoordinator<FakeHub>(
            close = {},
            open = { FakeHub(++openedCount) },
        )
        coordinator.ensure { }
        val mounts = mutableListOf<FakeHub>()
        coordinator.ensureAndMount { mounts += it }
        assertEquals(1, openedCount)
        assertEquals(1, mounts.size)
    }
}
