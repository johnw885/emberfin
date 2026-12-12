package com.johnw.emberfin.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalTime
import java.util.Locale

class ClockFormatTest {
    @Test fun twelveHourClock() {
        assertEquals("9:05 PM", ClockFormat.format(LocalTime.of(21, 5, 59), is24Hour = false, locale = Locale.US))
        assertEquals("12:00 AM", ClockFormat.format(LocalTime.MIDNIGHT, is24Hour = false, locale = Locale.US))
        assertEquals("12:30 PM", ClockFormat.format(LocalTime.of(12, 30), is24Hour = false, locale = Locale.US))
    }

    @Test fun twentyFourHourClock() {
        assertEquals("21:05", ClockFormat.format(LocalTime.of(21, 5), is24Hour = true, locale = Locale.US))
        assertEquals("0:00", ClockFormat.format(LocalTime.MIDNIGHT, is24Hour = true, locale = Locale.US))
        assertEquals("7:09", ClockFormat.format(LocalTime.of(7, 9), is24Hour = true, locale = Locale.US))
    }

    @Test fun nextTickIsOnTheMinute() {
        assertEquals(60_000L, ClockFormat.msToNextMinute(1_800_000_000_000L))
        assertEquals(1L, ClockFormat.msToNextMinute(1_800_000_059_999L))
        assertEquals(30_000L, ClockFormat.msToNextMinute(1_800_000_030_000L))
    }
}
