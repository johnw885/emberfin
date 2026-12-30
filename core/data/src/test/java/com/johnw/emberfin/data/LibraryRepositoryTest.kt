package com.johnw.emberfin.data

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.LocationType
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

    @Test fun `only the Folders view is a folders view and it is never mixed`() {
        assertTrue(LibraryRepository.isFolders(view(CollectionType.FOLDERS)))
        listOf(null, CollectionType.UNKNOWN, CollectionType.MOVIES, CollectionType.HOMEVIDEOS).forEach {
            assertFalse(LibraryRepository.isFolders(view(it)))
        }
        CollectionType.entries.filter { it != CollectionType.UNKNOWN }.forEach { assertFalse("$it", LibraryRepository.isMixed(view(it))) }
    }

    @Test fun `a folder asks for its direct children, folders first, then by name`() {
        val r = LibraryRepository().folderRequest(uuid(1), uuid(2), start = 200, limit = 100)
        assertEquals(uuid(2), r.parentId)
        assertEquals(false, r.recursive)
        assertEquals(false, r.collapseBoxSetItems)
        assertEquals(listOf(ItemSortBy.IS_FOLDER, ItemSortBy.SORT_NAME), r.sortBy?.toList())
        assertEquals(listOf(SortOrder.ASCENDING, SortOrder.ASCENDING), r.sortOrder?.toList())
        assertEquals(200, r.startIndex)
        assertEquals(100, r.limit)
        assertEquals(true, r.enableTotalRecordCount)
    }

    @Test fun `folders leave out libraries the app can't show`() {
        assertFalse(LibraryRepository.showsInFolder(view(CollectionType.MUSIC)))
        assertFalse(LibraryRepository.showsInFolder(view(CollectionType.BOOKS)))
        assertTrue(LibraryRepository.showsInFolder(view(CollectionType.MOVIES)))
        assertTrue(LibraryRepository.showsInFolder(BaseItemDto(id = uuid(3), type = BaseItemKind.FOLDER)))
    }

    @Test fun `search and My List include music videos`() {
        assertTrue(BaseItemKind.MUSIC_VIDEO in LibraryRepository.SearchKinds)
        assertTrue(BaseItemKind.MUSIC_VIDEO in LibraryRepository.FavoriteKinds)
    }

    @Test fun `My List shows collections, playlists and seasons added to it`() {
        assertTrue(LibraryRepository.FavoriteKinds.containsAll(listOf(BaseItemKind.BOX_SET, BaseItemKind.PLAYLIST, BaseItemKind.SEASON)))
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

    @Test fun `shuffle asks for random episodes the server has, across seasons`() {
        val r = LibraryRepository().shuffleRequest(uuid(1), uuid(2), limit = 100)
        assertEquals(uuid(2), r.parentId)
        assertEquals(true, r.recursive)
        assertEquals(false, r.isMissing)
        assertEquals(listOf(BaseItemKind.EPISODE), r.includeItemTypes?.toList())
        assertEquals(listOf(ItemSortBy.RANDOM), r.sortBy?.toList())
        assertEquals(200, r.limit)
    }

    @Test fun `shuffle leaves out specials, missing episodes and duplicates, up to the limit`() {
        val special = episode(1, season = 0)
        val missing = episode(2).copy(locationType = LocationType.VIRTUAL)
        val regular = listOf(episode(5, season = 2), episode(3), episode(4, season = null))
        assertEquals(regular, LibraryRepository.pickShuffled(listOf(special, missing) + regular + regular.first(), limit = 10))
        assertEquals(regular.take(2), LibraryRepository.pickShuffled(regular, limit = 2))
    }
}
