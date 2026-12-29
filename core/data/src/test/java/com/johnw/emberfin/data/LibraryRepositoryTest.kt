package com.johnw.emberfin.data

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.SortOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryRepositoryTest {
    private fun uuid(n: Long) = UUID(0, n)

    private fun episode(
        n: Long,
        season: Int? = 1,
        ep: Int? = n.toInt(),
        airsBeforeSeason: Int? = null,
        airsBeforeEp: Int? = null,
        airsAfterSeason: Int? = null,
    ) = BaseItemDto(
        id = uuid(n),
        type = BaseItemKind.EPISODE,
        name = "Ep $n",
        parentIndexNumber = season,
        indexNumber = ep,
        airsBeforeSeasonNumber = airsBeforeSeason,
        airsBeforeEpisodeNumber = airsBeforeEp,
        airsAfterSeasonNumber = airsAfterSeason,
    )

    private fun view(type: CollectionType?) = BaseItemDto(
        id = uuid(1),
        type = BaseItemKind.COLLECTION_FOLDER,
        collectionType = type,
    )

    @Test fun `pickNextEpisode advances to the following episode`() {
        val e1 = episode(1, season = 1, ep = 1)
        val e2 = episode(2, season = 1, ep = 2)
        assertEquals(e2, LibraryRepository.pickNextEpisode(listOf(e1, e2), e1))
    }

    @Test fun `pickNextEpisode returns null at series finale`() {
        val e10 = episode(10, season = 1, ep = 10)
        assertNull(LibraryRepository.pickNextEpisode(listOf(e10), e10))
    }

    @Test fun `pickNextEpisode returns null instead of S1E1 when startItemId is missing from server list`() {
        val special = episode(99, season = 0, ep = 1)
        val s1e1 = episode(1, season = 1, ep = 1)
        val s1e2 = episode(2, season = 1, ep = 2)
        assertNull(LibraryRepository.pickNextEpisode(listOf(s1e1, s1e2), special))
    }

    @Test fun `pickNextEpisode advances within standalone specials and stops before S1E1`() {
        val sp1 = episode(91, season = 0, ep = 1)
        val sp2 = episode(92, season = 0, ep = 2)
        val s1e1 = episode(1, season = 1, ep = 1)
        assertEquals(sp2, LibraryRepository.pickNextEpisode(listOf(sp1, sp2), sp1))
        assertNull(LibraryRepository.pickNextEpisode(listOf(sp2, s1e1), sp2))
    }

    @Test fun `pickNextEpisode lets placed story specials continue to the following season episode`() {
        val christmasSpecial = episode(95, season = 0, ep = 5, airsBeforeSeason = 2, airsBeforeEp = 1)
        val s2e1 = episode(21, season = 2, ep = 1)
        assertEquals(s2e1, LibraryRepository.pickNextEpisode(listOf(christmasSpecial, s2e1), christmasSpecial))
    }

    @Test fun `pickNextEpisode returns null for non-episodes`() {
        val movie = BaseItemDto(id = uuid(1), type = BaseItemKind.MOVIE)
        assertNull(LibraryRepository.pickNextEpisode(listOf(movie, episode(2)), movie))
    }

    @Test fun `view helpers classify mixed and music videos views`() {
        assertTrue(LibraryRepository.isMixed(view(null)))
        assertTrue(LibraryRepository.isMixed(view(CollectionType.UNKNOWN)))
        assertFalse(LibraryRepository.isMixed(view(CollectionType.MOVIES)))
        assertFalse(LibraryRepository.isMixed(view(CollectionType.FOLDERS)))

        assertTrue(LibraryRepository.isMusicVideos(view(CollectionType.MUSICVIDEOS)))
        assertFalse(LibraryRepository.isMusicVideos(view(CollectionType.MUSIC)))
        assertFalse(LibraryRepository.isMusicVideos(view(null)))
    }

    @Test fun `sortOrders keeps tie-breaker SORT_NAME ascending when primary sort is descending`() {
        assertEquals(
            listOf(SortOrder.DESCENDING, SortOrder.ASCENDING),
            LibraryRepository.sortOrders(listOf(ItemSortBy.DATE_CREATED, ItemSortBy.SORT_NAME), SortOrder.DESCENDING),
        )
        assertEquals(
            listOf(SortOrder.DESCENDING),
            LibraryRepository.sortOrders(listOf(ItemSortBy.SORT_NAME), SortOrder.DESCENDING),
        )
        assertNull(LibraryRepository.sortOrders(null, SortOrder.DESCENDING))
    }

    @Test fun `canDirectPlayTrailerContainer handles direct-play and transcode containers`() {
        assertTrue(LibraryRepository.canDirectPlayTrailerContainer("mp4"))
        assertTrue(LibraryRepository.canDirectPlayTrailerContainer("MKV"))
        assertTrue(LibraryRepository.canDirectPlayTrailerContainer("webm"))
        assertTrue(LibraryRepository.canDirectPlayTrailerContainer("mov,mp4,m4a,3gp,3g2,mj2"))
        assertTrue(LibraryRepository.canDirectPlayTrailerContainer(null))
        assertFalse(LibraryRepository.canDirectPlayTrailerContainer("avi"))
        assertFalse(LibraryRepository.canDirectPlayTrailerContainer("wmv"))
    }
}
