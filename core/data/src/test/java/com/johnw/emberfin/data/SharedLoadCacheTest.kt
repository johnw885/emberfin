package com.johnw.emberfin.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SharedLoadCacheTest {
    private var now = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun cache() = SharedLoadCache<String, Int>(scope, ttlMs = 1_000, clock = { now })

    @Test fun concurrentCallersShareOneLoad() = runBlocking {
        val c = cache()
        val loads = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val a = async { c.get("k") { loads.incrementAndGet(); gate.await(); 7 } }
        val b = async { c.get("k") { loads.incrementAndGet(); gate.await(); 8 } }
        while (loads.get() == 0) yield()
        yield()
        gate.complete(Unit)
        assertEquals(7, a.await())
        assertEquals(7, b.await())
        assertEquals(1, loads.get())
    }

    @Test fun keptUntilExpiryThenLoadedAgain() = runBlocking {
        val c = cache()
        val loads = AtomicInteger()
        val load: suspend () -> Int = { loads.incrementAndGet() }
        assertEquals(1, c.get("k", load))
        now = 999
        assertEquals(1, c.get("k", load))
        now = 1_000
        assertEquals(2, c.get("k", load))
        assertEquals(2, loads.get())
    }

    @Test fun keysAreSeparate() = runBlocking {
        val c = cache()
        assertEquals(1, c.get("a") { 1 })
        assertEquals(2, c.get("b") { 2 })
        assertEquals(1, c.get("a") { 3 })
    }

    @Test fun aFailedLoadIsNotKept() = runBlocking {
        val c = cache()
        try {
            c.get("k") { throw IllegalStateException("boom") }
            fail("expected the failure")
        } catch (e: IllegalStateException) {
            assertEquals("boom", e.message)
        }
        assertEquals(5, c.get("k") { 5 })
    }

    private fun swrCache() = SharedLoadCache<String, Int>(scope, ttlMs = 1_000, clock = { now }, staleWhileRevalidate = true)

    @Test fun staleValueIsServedWhileOneBackgroundLoadRuns() = runBlocking {
        val c = swrCache()
        assertEquals(1, c.get("k") { 1 })
        now = 1_000
        val loads = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val reload: suspend () -> Int = { loads.incrementAndGet(); gate.await(); 2 }
        assertEquals(1, c.get("k", reload))
        assertEquals(1, c.get("k", reload))
        while (loads.get() == 0) yield()
        gate.complete(Unit)
        withTimeout(5_000) { while (c.get("k") { 99 } != 2) yield() }
        assertEquals(1, loads.get())
        // The new value's lifetime starts at its reload.
        now = 1_999
        assertEquals(2, c.get("k") { 3 })
    }

    @Test fun aFailedBackgroundLoadKeepsTheStaleValueAndRetries() = runBlocking {
        val c = swrCache()
        assertEquals(1, c.get("k") { 1 })
        now = 1_000
        val failed = CompletableDeferred<Unit>()
        assertEquals(1, c.get("k") { try { throw IllegalStateException("boom") } finally { failed.complete(Unit) } })
        failed.await()
        val retried = AtomicInteger()
        withTimeout(5_000) { while (c.get("k") { retried.incrementAndGet(); 4 } != 4) yield() }
        assertTrue(retried.get() >= 1)
    }

    @Test fun withoutStaleWhileRevalidateAnExpiredValueWaitsForTheLoad() = runBlocking {
        val c = cache()
        assertEquals(1, c.get("k") { 1 })
        now = 1_000
        assertEquals(2, c.get("k") { 2 })
    }

    @Test fun aCancelledCallerDoesNotCancelTheSharedLoad() = runBlocking {
        val c = cache()
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val first = launch { c.get("k") { started.complete(Unit); gate.await(); 9 } }
        started.await()
        val second = async { c.get("k") { 10 } }
        first.cancelAndJoin()
        gate.complete(Unit)
        assertEquals(9, second.await())
        assertTrue(first.isCancelled)
    }
}
