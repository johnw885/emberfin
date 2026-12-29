package com.johnw.emberfin.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinGuardTest {
    private val lock = ProfileLock().withPin("1234")
    private val t0 = 1_000_000L

    private fun wrongTimes(n: Int, start: ProfileLock = lock, now: Long = t0): ProfileLock {
        var l = start
        repeat(n) { l = (PinGuard.attempt(l, "0000", now) as PinGuard.Outcome.Wrong).lock }
        return l
    }

    @Test fun `four wrong PINs do not lock`() {
        val l = wrongTimes(4)
        assertEquals(4, l.failedAttempts)
        assertEquals(0L, PinGuard.waitMs(l, t0))
    }

    @Test fun `the fifth wrong PIN locks for 30 seconds`() {
        val out = PinGuard.attempt(wrongTimes(4), "0000", t0) as PinGuard.Outcome.Wrong
        assertEquals(30_000L, out.waitMs)
        assertEquals(t0 + 30_000, out.lock.lockedUntil)
    }

    @Test fun `while locked even the right PIN is refused unchecked`() {
        val l = wrongTimes(5)
        val out = PinGuard.attempt(l, "1234", t0 + 10_000)
        assertTrue(out is PinGuard.Outcome.Locked)
        assertEquals(20_000L, (out as PinGuard.Outcome.Locked).waitMs)
        assertEquals(l, out.lock)
    }

    @Test fun `each further wrong PIN doubles the wait up to 5 minutes`() {
        assertEquals(listOf(0L, 0L, 0L, 0L, 30_000L, 60_000L, 120_000L, 240_000L, 300_000L, 300_000L),
            (1..10).map { PinGuard.lockMs(it) })
        assertEquals(300_000L, PinGuard.lockMs(1000))
    }

    @Test fun `a wrong PIN after the wait locks for longer`() {
        val l = wrongTimes(5)
        val out = PinGuard.attempt(l, "9999", t0 + 31_000) as PinGuard.Outcome.Wrong
        assertEquals(60_000L, out.waitMs)
        assertEquals(6, out.lock.failedAttempts)
    }

    @Test fun `the right PIN after the wait resets the counter`() {
        val out = PinGuard.attempt(wrongTimes(5), "1234", t0 + 30_000)
        assertTrue(out is PinGuard.Outcome.Accepted)
        assertEquals(0, out.lock.failedAttempts)
        assertEquals(0L, out.lock.lockedUntil)
    }

    @Test fun `setting a new PIN clears a lock-out`() {
        val l = wrongTimes(5).withPin("5555")
        assertEquals(0, l.failedAttempts)
        assertEquals(0L, l.lockedUntil)
    }

    @Test fun `locks saved before the counter existed still load`() {
        val old = """{"kids":true,"pinHash":"ab","pinSalt":"cd"}"""
        val l = RowCodec.json.decodeFromString(ProfileLock.serializer(), old)
        assertEquals(0, l.failedAttempts)
        assertEquals(0L, l.lockedUntil)
        assertTrue(l.kids)
    }

    @Test fun `wait is described in seconds and minutes`() {
        assertEquals("30 s", PinGuard.describe(29_100))
        assertEquals("1 min", PinGuard.describe(60_000))
        assertEquals("4 min 10 s", PinGuard.describe(250_000))
    }

    @Test fun `no PIN opens an unreadable lock until a new one is set`() {
        assertTrue(ProfileLock.Unreadable.hasPin)
        assertTrue(PinGuard.attempt(ProfileLock.Unreadable, "1234", t0) is PinGuard.Outcome.Wrong)
        val renewed = ProfileLock.Unreadable.withPin("1234")
        assertTrue(renewed.checkPin("1234"))
        assertEquals(ProfileLock(), ProfileLock.Unreadable.withPin(null))
    }
}
