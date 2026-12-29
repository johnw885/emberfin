package com.johnw.emberfin.ui

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class EndsAtTest {
    private val zone = ZoneId.of("America/New_York")
    private val now = ZonedDateTime.of(2026, 12, 12, 21, 0, 30, 0, zone).toInstant().toEpochMilli()

    @Test fun twelveHourClock() {
        val left = (1 * 60 + 42) * 60_000L
        val label = EndsAt.label(now, left, is24Hour = false, zone = zone, locale = Locale.US)
        assertEquals("Ends at 10:42 PM", label)
        assertFalse(label.contains('\u202F'))
    }

    @Test fun twentyFourHourClockAndPastMidnight() {
        val left = (3 * 60 + 15) * 60_000L
        assertEquals("Ends at 00:15", EndsAt.label(now, left, is24Hour = true, zone = zone, locale = Locale.US))
    }

    @Test fun negativeRemainingIsNow() {
        assertEquals("Ends at 9:00 PM", EndsAt.label(now, -5_000, is24Hour = false, zone = zone, locale = Locale.US))
    }

    @Test fun remainingFromResumePoint() {
        val item = BaseItemDto(
            id = UUID(0, 1), type = BaseItemKind.MOVIE, runTimeTicks = 2 * 3_600 * 10_000_000L,
            userData = data(positionTicks = 30 * 60 * 10_000_000L),
        )
        assertEquals(90 * 60_000L, EndsAt.remainingMs(item, resume = true))
        assertEquals(120 * 60_000L, EndsAt.remainingMs(item, resume = false))
        assertNull(EndsAt.remainingMs(item.copy(runTimeTicks = null), resume = false))
    }

    @Test fun nextMinute() {
        assertEquals(29_500L, EndsAt.msToNextMinute(30_500L))
        assertEquals(60_000L, EndsAt.msToNextMinute(120_000L))
    }

    private fun data(positionTicks: Long) = UserItemDataDto(
        playbackPositionTicks = positionTicks, playCount = 0, isFavorite = false, played = false, key = "k", itemId = UUID(0, 1),
    )
}
