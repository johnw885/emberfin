package com.johnw.emberfin.player

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NextUpKeyTest {
    private var choice = NextUpChoice.PLAY_NEXT
    private val done = mutableListOf<String>()

    private fun press(code: Int) =
        onNextUpKey(code, choice, onMove = { choice = it }, onWatchCredits = { done += "credits" }, onPlayNext = { done += "next" })

    @Test fun `OK on the starting button plays the next one`() {
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(listOf("next"), done)
    }

    @Test fun `Left reaches Watch Credits and Right comes back, stopping at the ends`() {
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(NextUpChoice.PLAY_NEXT, choice)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(NextUpChoice.WATCH_CREDITS, choice)
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("credits"), done)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(NextUpChoice.PLAY_NEXT, choice)
    }

    @Test fun `Up and Down are left to the player`() {
        assertFalse(press(KeyEvent.KEYCODE_DPAD_UP))
        assertFalse(press(KeyEvent.KEYCODE_DPAD_DOWN))
        assertTrue(done.isEmpty())
    }
}
