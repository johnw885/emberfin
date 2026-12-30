package com.johnw.emberfin.player

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterNavTest {
    private val chapters = listOf(Chapter("Opening", 0, null), Chapter("The Plan", 100_000, null), Chapter("The End", 200_000, null))
    private val late = chapters.drop(1)

    @Test fun `the current chapter is the last one started`() {
        assertEquals(0, ChapterNav.indexAt(chapters, 0))
        assertEquals(0, ChapterNav.indexAt(chapters, 98_000))
        assertEquals(1, ChapterNav.indexAt(chapters, 100_000))
        assertEquals(2, ChapterNav.indexAt(chapters, 9_000_000))
        assertEquals("before the first", 0, ChapterNav.indexAt(late, 10))
    }

    @Test fun `next stops at the last chapter`() {
        assertEquals(100_000L, ChapterNav.next(chapters, 5_000))
        assertNull(ChapterNav.next(chapters, 200_000))
        assertEquals(100_000L, ChapterNav.next(late, 0))
    }

    @Test fun `a jump that lands a little early still moves on`() {
        assertEquals(200_000L, ChapterNav.next(chapters, 99_500))
        assertEquals(0L, ChapterNav.previous(chapters, 99_500))
    }

    @Test fun `previous restarts the chapter, or goes back one near its start`() {
        assertEquals(100_000L, ChapterNav.previous(chapters, 106_000))
        assertEquals(0L, ChapterNav.previous(chapters, 104_000))
        assertEquals(0L, ChapterNav.previous(chapters, 2_000))
        assertEquals("before the first", 0L, ChapterNav.previous(late, 50_000))
        assertEquals("the first, just begun", 0L, ChapterNav.previous(late, 101_000))
    }

    @Test fun `channel keys jump, and do nothing without chapters`() {
        assertEquals(100_000L, ChapterNav.jump(KeyEvent.KEYCODE_CHANNEL_UP, chapters, 0))
        assertEquals(100_000L, ChapterNav.jump(KeyEvent.KEYCODE_CHANNEL_DOWN, chapters, 150_000))
        assertNull(ChapterNav.jump(KeyEvent.KEYCODE_CHANNEL_DOWN, emptyList(), 150_000))
        assertNull(ChapterNav.jump(KeyEvent.KEYCODE_DPAD_UP, chapters, 0))
    }

    @Test fun `spoiler-free mode names only the chapters up to the current one`() {
        fun names(current: Int, on: Boolean) = chapters.indices.map { ChapterNav.name(chapters, it, current, on) }
        assertEquals(listOf("Opening", "The Plan", "The End"), names(0, on = false))
        assertEquals(listOf("Opening", "Chapter 2", "Chapter 3"), names(0, on = true))
        assertEquals(listOf("Opening", "The Plan", "Chapter 3"), names(1, on = true))
        assertNull(ChapterNav.name(emptyList(), 0, 0, true))
    }

    @Test fun `ticks leave out the bar's ends and ones that would touch`() {
        assertEquals(listOf(0.25f, 0.5f), ChapterNav.ticks(chapters, 400_000))
        assertTrue(ChapterNav.ticks(chapters, 0).isEmpty())
        assertEquals(listOf(0.5f), ChapterNav.ticks(chapters, 200_000))
        val close = listOf(Chapter("a", 100_000, null), Chapter("b", 100_500, null))
        assertEquals(listOf(0.5f), ChapterNav.ticks(close, 200_000))
    }

    @Test fun `the drawer's keys stop at both ends`() {
        var focus = 0
        var picked = -1
        fun press(code: Int) = onChaptersKey(code, focus, chapters.size, onMove = { focus = it }, onPick = { picked = it })
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(0, focus)
        repeat(5) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertEquals(2, focus)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(2, picked)
    }
}
