package com.johnw.emberfin.details

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.random.Random

class ContainerPlaybackTest {
    private fun item(n: Long, kind: BaseItemKind, played: Boolean = false) = BaseItemDto(
        id = UUID(0L, n),
        type = kind,
        userData = UserItemDataDto(
            playbackPositionTicks = 0L,
            playCount = if (played) 1 else 0,
            isFavorite = false,
            played = played,
            key = "k$n",
            itemId = UUID(0L, n),
        ),
    )

    @Test fun playlistQueueIncludesOnlyPlayableItemsInOrder() {
        val children = listOf(
            item(1, BaseItemKind.MOVIE),
            item(2, BaseItemKind.SERIES),
            item(3, BaseItemKind.EPISODE),
            item(4, BaseItemKind.SEASON),
            item(5, BaseItemKind.VIDEO),
        )
        assertEquals(
            listOf(UUID(0L, 1).toString(), UUID(0L, 3).toString(), UUID(0L, 5).toString()),
            ContainerPlayback.playlistQueue(BaseItemKind.PLAYLIST, children),
        )
        assertEquals(emptyList<String>(), ContainerPlayback.playlistQueue(BaseItemKind.BOX_SET, children))
    }

    @Test fun pickTargetSelectsFirstUnwatchedOrFallsBackToFirst() {
        val watched = item(1, BaseItemKind.MOVIE, played = true)
        val unwatched = item(2, BaseItemKind.MOVIE, played = false)
        assertEquals(unwatched, ContainerPlayback.pickTarget(listOf(watched, unwatched)))
        assertEquals(watched, ContainerPlayback.pickTarget(listOf(watched, item(3, BaseItemKind.MOVIE, played = true))))
    }

    @Test fun shuffleQueueHoldsEveryPlayableItemOnce() {
        val children = (1L..30L).map { item(it, BaseItemKind.MOVIE) } + item(31, BaseItemKind.SERIES) + item(5, BaseItemKind.MOVIE)
        val queue = ContainerPlayback.shuffleQueue(children, Random(1))
        val inOrder = (1L..30L).map { UUID(0L, it).toString() }
        assertEquals(inOrder, queue.sorted())
        assertNotEquals(inOrder, queue)
        assertEquals(emptyList<String>(), ContainerPlayback.shuffleQueue(listOf(item(1, BaseItemKind.SERIES))))
    }

    @Test fun shuffleIsOfferedOnlyWhenThereIsSomethingToMix() {
        val movies = listOf(item(1, BaseItemKind.MOVIE), item(2, BaseItemKind.MOVIE))
        fun state(kind: BaseItemKind, children: List<BaseItemDto> = emptyList(), seasons: List<BaseItemDto> = emptyList()) =
            DetailsState(title = item(9, kind), children = children, seasons = seasons).canShuffle
        assertEquals(true, state(BaseItemKind.BOX_SET, movies))
        assertEquals(true, state(BaseItemKind.PLAYLIST, movies))
        assertEquals(false, state(BaseItemKind.PLAYLIST, movies.take(1)))
        assertEquals(false, state(BaseItemKind.BOX_SET, listOf(item(1, BaseItemKind.SERIES), item(2, BaseItemKind.SERIES))))
        assertEquals(true, state(BaseItemKind.SERIES, seasons = listOf(item(3, BaseItemKind.SEASON).copy(indexNumber = 1))))
        assertEquals(false, state(BaseItemKind.SERIES, seasons = listOf(item(3, BaseItemKind.SEASON).copy(indexNumber = 0))))
        assertEquals(false, state(BaseItemKind.MOVIE))
    }
}
