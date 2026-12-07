package com.johnw.emberfin.ui

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The watched check on tiles and the mark watched/unwatched labels. */
class WatchedMarkTest {
    private val id = UUID(0L, 2L)

    private fun item(
        type: BaseItemKind,
        played: Boolean? = false,
        unplayed: Int? = null,
        episodes: Int? = null,
        name: String = "Name",
        seriesName: String? = null,
    ) = BaseItemDto(
        id = id, type = type, name = name, seriesName = seriesName, recursiveItemCount = episodes,
        userData = played?.let {
            UserItemDataDto(
                playbackPositionTicks = 0, playCount = 0, isFavorite = false, played = it,
                unplayedItemCount = unplayed, key = "k", itemId = id,
            )
        },
    )

    @Test fun moviesAndEpisodesFollowThePlayedFlag() {
        assertTrue(ItemFormat.played(item(BaseItemKind.MOVIE, played = true)))
        assertFalse(ItemFormat.played(item(BaseItemKind.MOVIE, played = false)))
        assertTrue(ItemFormat.played(item(BaseItemKind.EPISODE, played = true)))
        // No user data at all: never a check.
        assertFalse(ItemFormat.played(item(BaseItemKind.MOVIE, played = null)))
        // A movie's unplayed count means nothing.
        assertFalse(ItemFormat.played(item(BaseItemKind.MOVIE, played = false, unplayed = 0, episodes = 1)))
    }

    @Test fun seriesIsWatchedOnlyWhenEveryEpisodeIs() {
        assertTrue(ItemFormat.played(item(BaseItemKind.SERIES, played = true)))
        assertTrue(ItemFormat.played(item(BaseItemKind.SERIES, played = false, unplayed = 0, episodes = 24)))
        assertTrue(ItemFormat.played(item(BaseItemKind.SEASON, played = false, unplayed = 0, episodes = 10)))
        assertFalse(ItemFormat.played(item(BaseItemKind.SERIES, played = false, unplayed = 1, episodes = 24)))
        assertFalse(ItemFormat.played(item(BaseItemKind.SEASON, played = false, unplayed = 9, episodes = 10)))
        // An empty series (or an unknown count) isn't "all watched".
        assertFalse(ItemFormat.played(item(BaseItemKind.SERIES, played = false, unplayed = 0, episodes = 0)))
        assertFalse(ItemFormat.played(item(BaseItemKind.SERIES, played = false, unplayed = 0, episodes = null)))
    }

    @Test fun whatCanBeMarked() {
        assertTrue(ItemFormat.canMarkPlayed(item(BaseItemKind.MOVIE)))
        assertTrue(ItemFormat.canMarkPlayed(item(BaseItemKind.EPISODE)))
        assertTrue(ItemFormat.canMarkPlayed(item(BaseItemKind.SERIES)))
        assertTrue(ItemFormat.canMarkPlayed(item(BaseItemKind.SEASON)))
        assertFalse(ItemFormat.canMarkPlayed(item(BaseItemKind.BOX_SET)))
        assertFalse(ItemFormat.canMarkPlayed(item(BaseItemKind.PLAYLIST)))
        assertTrue(ItemFormat.isEpisodeContainer(item(BaseItemKind.SERIES)))
        assertTrue(ItemFormat.isEpisodeContainer(item(BaseItemKind.SEASON)))
        assertFalse(ItemFormat.isEpisodeContainer(item(BaseItemKind.EPISODE)))
    }

    @Test fun labelsAndConfirmation() {
        assertEquals("Mark as watched", ItemFormat.markPlayedLabel(false))
        assertEquals("Mark as unwatched", ItemFormat.markPlayedLabel(true))
        assertEquals(
            "Mark every episode of Silo as watched?",
            ItemFormat.markAllQuestion(item(BaseItemKind.SERIES, name = "Silo"), played = false),
        )
        assertEquals(
            "Mark every episode of Silo · Season 2 as unwatched?",
            ItemFormat.markAllQuestion(item(BaseItemKind.SEASON, name = "Season 2", seriesName = "Silo"), played = true),
        )
    }
}
