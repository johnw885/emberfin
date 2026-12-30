package com.johnw.emberfin.player

import android.view.KeyEvent
import com.johnw.emberfin.playback.TimingRange
import com.johnw.emberfin.playback.TimingRange.AUDIO_DELAY
import com.johnw.emberfin.playback.TimingRange.SUBTITLE_OFFSET
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMenuTest {
    private var state = PlayerUiState(
        audioTracks = listOf(TrackOption(1, "English"), TrackOption(2, "French")), selectedAudio = 2,
        subtitleTracks = listOf(TrackOption(3, "English")), selectedSubtitle = 3,
    )
    private var focus = TrackMenuFocus.on(0, state)
    private var picked = 0

    private fun press(code: Int, repeat: Int = 0) = onTrackMenuKey(
        code, repeat, state, focus, onMove = { focus = it }, onPick = { picked++ },
        onTiming = { range, ms -> state = if (range == AUDIO_DELAY) state.copy(audioDelayMs = ms) else state.copy(subtitleOffsetMs = ms) },
    )

    @Test fun `the sign is said in words`() {
        assertEquals("In sync", TimingRows.words(AUDIO_DELAY, 0))
        assertEquals("120 ms later", TimingRows.words(AUDIO_DELAY, 120))
        assertEquals("30 ms earlier", TimingRows.words(AUDIO_DELAY, -30))
        assertEquals("0.3 s later", TimingRows.words(SUBTITLE_OFFSET, 300))
        assertEquals("10.0 s earlier", TimingRows.words(SUBTITLE_OFFSET, -10_000))
    }

    @Test fun `one press is one step, and holding speeds up to the limit`() {
        assertEquals(10, TimingRows.step(AUDIO_DELAY, 0, later = true, repeat = 0))
        assertEquals(-100, TimingRows.step(SUBTITLE_OFFSET, 0, later = false, repeat = 0))
        assertEquals(500, TimingRows.step(AUDIO_DELAY, 500, later = true, repeat = 0))
        fun pressesTo(range: TimingRange): Int {
            var ms = 0
            return generateSequence(0) { it + 1 }.first { repeat -> ms = TimingRows.step(range, ms, true, repeat); ms == range.maxMs }
        }
        // About 20 repeats a second: a few seconds, not half a minute.
        assertTrue(pressesTo(SUBTITLE_OFFSET) in 40..70)
        assertTrue(pressesTo(AUDIO_DELAY) in 20..40)
    }

    @Test fun `Down leaves either column for the timing rows, and Up comes back`() {
        assertEquals(TrackMenuFocus(0, 1), focus)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(AUDIO_DELAY, focus.timing)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(SUBTITLE_OFFSET, focus.timing)
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(TrackMenuFocus(0, 1), focus)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(TrackMenuFocus(1, 1), focus)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, picked)
    }

    @Test fun `Left and Right at the edge keep the row`() {
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(TrackMenuFocus(0, 0), focus)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(TrackMenuFocus(0, 0), focus)
        // To the other column goes to its selected track.
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(TrackMenuFocus(1, 1), focus)
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(TrackMenuFocus(1, 0), focus)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(TrackMenuFocus(0, 1), focus)
    }

    @Test fun `Left and Right change the value, OK resets it`() {
        focus = TrackMenuFocus(timing = SUBTITLE_OFFSET)
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(200, state.subtitleOffsetMs)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(0, state.subtitleOffsetMs)
        assertEquals(0, picked)
    }

    @Test fun `timing can't change while subtitles are off or burned in`() {
        focus = TrackMenuFocus(timing = SUBTITLE_OFFSET)
        for (blocked in listOf(state.copy(selectedSubtitle = null), state.copy(subtitleBurnedIn = true))) {
            state = blocked
            assertFalse(TimingRows.of(SUBTITLE_OFFSET, state).enabled)
            assertTrue(TimingRows.of(AUDIO_DELAY, state).enabled)
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals(0, state.subtitleOffsetMs)
        }
        assertEquals("Can't be changed", TimingRows.of(SUBTITLE_OFFSET, state).value)
    }

    @Test fun `without audio tracks the timing rows are still reachable`() {
        state = state.copy(audioTracks = emptyList())
        focus = TrackMenuFocus.on(0, state)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(AUDIO_DELAY, focus.timing)
    }
}
