package com.johnw.emberfin.playback

import androidx.media3.common.Player
import com.johnw.emberfin.playback.ScreenAwakePolicy.isActive
import com.johnw.emberfin.playback.ScreenAwakePolicy.keepScreenOn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenAwakePolicyTest {
    @Test fun `playing and buffering are active`() {
        assertTrue(isActive(playWhenReady = true, playbackState = Player.STATE_READY))
        assertTrue(isActive(playWhenReady = true, playbackState = Player.STATE_BUFFERING))
    }

    @Test fun `paused, ended and idle are not active`() {
        assertFalse(isActive(playWhenReady = false, playbackState = Player.STATE_READY))
        assertFalse(isActive(playWhenReady = false, playbackState = Player.STATE_BUFFERING))
        assertFalse(isActive(playWhenReady = true, playbackState = Player.STATE_ENDED))
        assertFalse(isActive(playWhenReady = true, playbackState = Player.STATE_IDLE))
    }

    @Test fun `screen stays on while active, however long`() {
        assertTrue(keepScreenOn(inactiveSinceMs = null, nowMs = 3 * 60 * 60_000L, graceMs = 600_000))
    }

    @Test fun `a pause keeps the screen on for the grace, then lets it go`() {
        val paused = 1_000_000L
        assertTrue(keepScreenOn(paused, nowMs = paused, graceMs = 600_000))
        assertTrue(keepScreenOn(paused, nowMs = paused + 599_999, graceMs = 600_000))
        assertFalse(keepScreenOn(paused, nowMs = paused + 600_000, graceMs = 600_000))
    }

    @Test fun `grace follows the TV's timeout, within bounds`() {
        assertEquals(600_000L, ScreenAwakePolicy.graceMs(600_000))
        assertEquals(ScreenAwakePolicy.DEFAULT_GRACE_MS, ScreenAwakePolicy.graceMs(null))
        assertEquals(ScreenAwakePolicy.DEFAULT_GRACE_MS, ScreenAwakePolicy.graceMs(-1))
        assertEquals(ScreenAwakePolicy.MIN_GRACE_MS, ScreenAwakePolicy.graceMs(15_000))
        assertEquals(ScreenAwakePolicy.MAX_GRACE_MS, ScreenAwakePolicy.graceMs(Int.MAX_VALUE.toLong()))
    }
}
