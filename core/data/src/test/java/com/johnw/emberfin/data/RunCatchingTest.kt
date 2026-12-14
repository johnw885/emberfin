package com.johnw.emberfin.data

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.coroutines.cancellation.CancellationException

class RunCatchingTest {
    @Test fun `a value is a success`() {
        assertEquals(Result.success(3), runCatchingCancellable { 3 })
    }

    @Test fun `an ordinary failure is a failure`() {
        val r = runCatchingCancellable { error("boom") }
        assertTrue(r.isFailure)
        assertEquals("boom", r.exceptionOrNull()?.message)
    }

    @Test fun `cancellation is rethrown`() {
        try {
            runCatchingCancellable { throw CancellationException("stop") }
            fail("expected the cancellation")
        } catch (e: CancellationException) {
            assertEquals("stop", e.message)
        }
    }

    @Test fun `a timeout inside still ends withTimeoutOrNull`() = runBlocking {
        var after = false
        val r = withTimeoutOrNull(50) {
            runCatchingCancellable { delay(5_000) }
            after = true
            "carried on"
        }
        assertNull(r)
        assertTrue(!after)
    }

    @Test fun `suspend calls work inside`() = runBlocking {
        assertEquals(1, runCatchingCancellable { delay(1); 1 }.getOrNull())
        // The type itself is a CancellationException subclass, so it's rethrown too.
        assertTrue(CancellationException::class.java.isAssignableFrom(TimeoutCancellationException::class.java))
    }
}
