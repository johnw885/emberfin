package com.johnw.emberfin.ui

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResumeLineTest {
    private val id = UUID(0, 1)
    private val minute = 600_000_000L

    private fun item(
        type: BaseItemKind, runtimeMin: Long, posMin: Long, season: Int? = null, episode: Int? = null,
    ) = BaseItemDto(
        id = id, type = type, name = "Name", parentIndexNumber = season, indexNumber = episode,
        runTimeTicks = runtimeMin * minute,
        userData = UserItemDataDto(
            playedPercentage = posMin * 100.0 / runtimeMin, playbackPositionTicks = posMin * minute,
            playCount = 0, isFavorite = false, played = false, key = "k", itemId = id,
        ),
    )

    @Test fun timeLeftRoundsToWholeMinutes() {
        assertEquals("23 min left", ItemFormat.timeLeft(23 * minute))
        assertEquals("23 min left", ItemFormat.timeLeft(23 * minute + 29 * 10_000_000L))
        assertEquals("24 min left", ItemFormat.timeLeft(23 * minute + 30 * 10_000_000L))
        assertEquals("59 min left", ItemFormat.timeLeft(59 * minute))
    }

    @Test fun underAMinuteStillShowsOneMinute() {
        assertEquals("1 min left", ItemFormat.timeLeft(5 * 10_000_000L))
        assertEquals("1 min left", ItemFormat.timeLeft(1))
        assertNull(ItemFormat.timeLeft(0))
        assertNull(ItemFormat.timeLeft(-5))
    }

    @Test fun anHourOrMoreShowsHoursAndMinutes() {
        assertEquals("1 h 12 min left", ItemFormat.timeLeft(72 * minute))
        assertEquals("1 h left", ItemFormat.timeLeft(60 * minute))
        assertEquals("2 h 5 min left", ItemFormat.timeLeft(125 * minute))
        assertEquals("1 h left", ItemFormat.timeLeft(59 * minute + 45 * 10_000_000L))
    }

    @Test fun episodeCodeNeedsBothNumbers() {
        assertEquals("S2:E5", ItemFormat.episodeCode(item(BaseItemKind.EPISODE, 45, 10, season = 2, episode = 5)))
        assertNull(ItemFormat.episodeCode(item(BaseItemKind.EPISODE, 45, 10, season = 2)))
        assertNull(ItemFormat.episodeCode(item(BaseItemKind.MOVIE, 45, 10, season = 2, episode = 5)))
    }

    @Test fun resumeLineForEpisodesAndMovies() {
        assertEquals("S2:E5  ·  23 min left", ItemFormat.resumeLine(item(BaseItemKind.EPISODE, 45, 22, season = 2, episode = 5)))
        assertEquals("1 h 12 min left", ItemFormat.resumeLine(item(BaseItemKind.MOVIE, 120, 48)))
    }

    @Test fun noResumeLineWhenNotInProgress() {
        assertNull(ItemFormat.resumeLine(item(BaseItemKind.MOVIE, 120, 0)))
        val ep = item(BaseItemKind.EPISODE, 45, 0, season = 1, episode = 3)
        assertNull(ItemFormat.resumeLine(ep))
        assertEquals("S1:E3  ·  Name", ItemFormat.tileLine(ep))
    }
}
