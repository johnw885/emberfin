package com.johnw.emberfin.shell

import com.johnw.emberfin.details.pickSeasonIndex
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
}
