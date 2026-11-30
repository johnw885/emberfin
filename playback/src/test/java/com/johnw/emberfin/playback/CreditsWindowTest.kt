package com.johnw.emberfin.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CreditsWindowTest {
    private fun min(m: Double) = (m * 60_000).toLong()

    @Test fun `the window is 12 percent of a feature film`() {
        assertEquals(min(93.0 * 0.12), CreditsWindow.windowMs(min(93.0)))
        assertEquals(min(130.0 * 0.12), CreditsWindow.windowMs(min(130.0)))
    }

    @Test fun `long films are capped at 20 minutes`() {
        assertEquals(min(20.0), CreditsWindow.windowMs(min(201.0)))
    }

    @Test fun `short films get at least 5 minutes but never more than a quarter`() {
        assertEquals(min(5.0), CreditsWindow.windowMs(min(30.0)))
        assertEquals(min(14.8) / 4, CreditsWindow.windowMs(min(14.8)))
    }

    @Test fun `unknown runtime trusts nothing`() {
        assertEquals(0L, CreditsWindow.windowMs(0))
        assertFalse(CreditsWindow.isPlausible(1_000, 0))
    }

    @Test fun `real credits are plausible`() {
        // The Odyssey: 172.6 min, credits at 165.69.
        assertTrue(CreditsWindow.isPlausible(min(165.69), min(172.6)))
        // Yesterday: credits 28 s before the end.
        assertTrue(CreditsWindow.isPlausible(min(115.78), min(116.24)))
        // Sintel, a 14.8 min short: credits at 12.4.
        assertTrue(CreditsWindow.isPlausible(min(12.4), min(14.8)))
        // Master and Commander: 9 min of credits in 138.4 min.
        assertTrue(CreditsWindow.isPlausible(min(129.36), min(138.36)))
    }

    @Test fun `an outro in the middle of the film is not`() {
        assertFalse(CreditsWindow.isPlausible(min(45.0), min(93.0)))
        // 15 min before the end of a 93 min film is past the 11.2 min window.
        assertFalse(CreditsWindow.isPlausible(min(78.0), min(93.0)))
        // A 30 min show: 6 min before the end is past the 5 min floor.
        assertFalse(CreditsWindow.isPlausible(min(24.0), min(30.0)))
    }

    @Test fun `a start at or after the end is not`() {
        assertFalse(CreditsWindow.isPlausible(min(93.0), min(93.0)))
        assertFalse(CreditsWindow.isPlausible(min(95.0), min(93.0)))
    }
}
