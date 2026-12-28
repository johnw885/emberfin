package com.johnw.emberfin.watchnext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchNextTest {
    @Test fun `cold start with Watch Next off and nothing previously published skips ContentResolver clear`() {
        assertFalse(WatchNext.shouldClearOnDisabled(wasEnabled = null, hasPublished = false))
    }

    @Test fun `turning Watch Next off from on triggers clear`() {
        assertTrue(WatchNext.shouldClearOnDisabled(wasEnabled = true, hasPublished = false))
        assertTrue(WatchNext.shouldClearOnDisabled(wasEnabled = true, hasPublished = true))
    }

    @Test fun `cold start with Watch Next off clears when programs were previously published`() {
        assertTrue(WatchNext.shouldClearOnDisabled(wasEnabled = null, hasPublished = true))
    }

    @Test fun `clampMillis bounds negative and oversized durations to Int range`() {
        assertEquals(0, WatchNext.clampMillis(-500L))
        assertEquals(42_000, WatchNext.clampMillis(42_000L))
        assertEquals(Int.MAX_VALUE, WatchNext.clampMillis(Int.MAX_VALUE.toLong()))
        assertEquals(Int.MAX_VALUE, WatchNext.clampMillis(Int.MAX_VALUE.toLong() + 10_000L))
    }
}
