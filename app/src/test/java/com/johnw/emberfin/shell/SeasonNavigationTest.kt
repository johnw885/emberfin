package com.johnw.emberfin.shell

import com.johnw.emberfin.details.pickSeasonIndex
import com.johnw.emberfin.details.sameProgress
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeasonNavigationTest {
    private fun id(n: Long) = UUID(0L, n)

    private fun season(n: Long, index: Int) =
        BaseItemDto(id = id(n), type = BaseItemKind.SEASON, name = "Season $index", seriesName = "Show", indexNumber = index)

    @Test fun `seasons open details and are treated as containers`() {
        assertTrue(opensDetails(BaseItemKind.SEASON))
        assertTrue(isContainerKind(BaseItemKind.SEASON))
        assertTrue(opensDetails(BaseItemKind.SERIES))
        assertTrue(isContainerKind(BaseItemKind.SERIES))
        assertTrue(opensDetails(BaseItemKind.MOVIE))
        assertFalse(isContainerKind(BaseItemKind.MOVIE))
        assertFalse(opensDetails(BaseItemKind.VIDEO))
        assertFalse(isContainerKind(BaseItemKind.VIDEO))
    }

    @Test fun `opening a season selects its tab on first load`() {
        val s1 = season(1, 1)
        val s2 = season(2, 2)
        val epInS1 = BaseItemDto(id = id(10), type = BaseItemKind.EPISODE, seasonId = s1.id)
        assertEquals(1, pickSeasonIndex(opened = s2, target = epInS1, seasons = listOf(s1, s2), previousIndex = 0, firstLoad = true))
    }

    @Test fun `reloading after opening a season follows target or keeps current tab`() {
        val s1 = season(1, 1)
        val s2 = season(2, 2)
        val epInS1 = BaseItemDto(id = id(10), type = BaseItemKind.EPISODE, seasonId = s1.id)
        assertEquals(0, pickSeasonIndex(opened = s2, target = epInS1, seasons = listOf(s1, s2), previousIndex = 1, firstLoad = false))
        assertEquals(1, pickSeasonIndex(opened = s2, target = null, seasons = listOf(s1, s2), previousIndex = 1, firstLoad = false))
    }

    @Test fun `a reload keeps the tab being browsed unless the viewer watched on into another season`() {
        val seasons = listOf(season(1, 1), season(2, 2), season(3, 3))
        fun episode(n: Long, season: Int) = BaseItemDto(id = id(n), type = BaseItemKind.EPISODE, seasonId = seasons[season].id)
        val series = BaseItemDto(id = id(99), type = BaseItemKind.SERIES)
        // Browsing season 3 while season 1 is up next; an episode there goes to My List.
        assertEquals(2, pickSeasonIndex(series, episode(10, 0), seasons, previousIndex = 2, firstLoad = false, previousTarget = episode(10, 0)))
        // Finished season 1: on to season 2.
        assertEquals(1, pickSeasonIndex(series, episode(20, 1), seasons, previousIndex = 0, firstLoad = false, previousTarget = episode(10, 0)))
    }

    @Test fun `progress is the same only for the same episode at the same point`() {
        fun at(n: Long, ticks: Long) = BaseItemDto(
            id = id(n), type = BaseItemKind.EPISODE,
            userData = org.jellyfin.sdk.model.api.UserItemDataDto(playbackPositionTicks = ticks, playCount = 0, isFavorite = false, played = false, key = "k", itemId = id(n)),
        )
        assertTrue(sameProgress(at(1, 5), at(1, 5)))
        assertFalse(sameProgress(at(1, 5), at(1, 6)))
        assertFalse(sameProgress(at(1, 5), at(2, 5)))
        assertTrue(sameProgress(null, null))
        assertFalse(sameProgress(at(1, 5), null))
    }
}
