package com.johnw.emberfin.remote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteControlTest {
    @Test fun `foreground tracker keeps foreground true across overlapping starts and stops`() {
        val tracker = RemoteControl.ForegroundTracker()
        assertTrue(tracker.update(true))   // activity 1 onStart -> 1
        assertTrue(tracker.update(true))   // activity 2 onStart -> 2
        assertTrue(tracker.update(false))  // activity 1 onStop -> 1 (still foreground)
        assertFalse(tracker.update(false)) // activity 2 onStop -> 0
    }

    @Test fun `extra stop calls clamp at zero without going negative`() {
        val tracker = RemoteControl.ForegroundTracker()
        assertFalse(tracker.update(false))
        assertFalse(tracker.update(false))
        assertTrue(tracker.update(true))
        assertFalse(tracker.update(false))
    }
}
