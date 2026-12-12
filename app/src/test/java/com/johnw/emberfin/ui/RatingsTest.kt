package com.johnw.emberfin.ui

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RatingsTest {
    private val id = UUID(0, 2)
    private fun movie(critic: Float? = null, community: Float? = null, official: String? = null) = BaseItemDto(
        id = id, type = BaseItemKind.MOVIE, productionYear = 2019, runTimeTicks = 134L * 600_000_000L,
        criticRating = critic, communityRating = community, officialRating = official,
    )

    @Test fun criticScoreIsAWholePercent() {
        assertEquals(87, ItemFormat.criticScore(movie(critic = 87f)))
        assertEquals(88, ItemFormat.criticScore(movie(critic = 87.6f)))
        assertNull(ItemFormat.criticScore(movie()))
        assertNull(ItemFormat.criticScore(movie(critic = 0f)))
    }

    @Test fun ageRatingIsTrimmedAndHiddenWhenBlank() {
        assertEquals("PG-13", ItemFormat.ageRating(movie(official = " PG-13 ")))
        assertNull(ItemFormat.ageRating(movie(official = "  ")))
        assertNull(ItemFormat.ageRating(movie()))
    }

    @Test fun metaLineKeepsTheAgeRatingOutOfTheText() {
        assertEquals(listOf("2019", "2h 14m", "★ 7.4"), ItemFormat.metaParts(movie(community = 7.4f, official = "PG-13")))
        assertEquals(listOf("2019", "2h 14m"), ItemFormat.metaParts(movie()))
    }
}
