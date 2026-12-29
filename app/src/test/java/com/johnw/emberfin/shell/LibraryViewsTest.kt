package com.johnw.emberfin.shell

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryViewsTest {
    private fun view(n: Long, type: CollectionType?) = BaseItemDto(
        id = UUID(0L, n),
        type = BaseItemKind.COLLECTION_FOLDER,
        name = "Lib $n",
        collectionType = type,
    )

    @Test fun classifiesMusicVideos() {
        assertTrue(LibraryViews.isMusicVideos(view(5, CollectionType.MUSICVIDEOS)))
        assertFalse(LibraryViews.isMusicVideos(view(6, CollectionType.HOMEVIDEOS)))
    }

    @Test fun mixedLibraryExposesShowsAndMoviesTabsAndMusicVideosGetsTab() {
        val mixedOnly = listOf(view(1, null))
        assertEquals(listOf(Tab.Home, Tab.Shows, Tab.Movies, Tab.MyList), LibraryViews.tabsFor(mixedOnly))

        val musicVideosOnly = listOf(view(2, CollectionType.MUSICVIDEOS))
        assertEquals(listOf(Tab.Home, Tab.MyList, Tab.MusicVideos), LibraryViews.tabsFor(musicVideosOnly))
    }

    @Test fun foldersViewGetsItsOwnTabAndNoShowsOrMovies() {
        val folders = view(1, CollectionType.FOLDERS)
        assertEquals(listOf(Tab.Home, Tab.MyList, Tab.Folders), LibraryViews.tabsFor(listOf(folders)))
        assertFalse(Tab.Folders in LibraryViews.tabsFor(listOf(view(2, null), view(3, CollectionType.MOVIES))))
    }

    @Test fun kidsGetNoFoldersOrVideoTabs() {
        assertEquals(listOf(Tab.Home, Tab.Shows, Tab.Movies, Tab.MyList), LibraryViews.forKids(Tab.entries))
    }
}
