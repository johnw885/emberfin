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

    @Test fun classifiesMixedAndMusicVideos() {
        assertTrue(LibraryViews.isMixed(view(1, null)))
        assertTrue(LibraryViews.isMixed(view(2, CollectionType.UNKNOWN)))
        assertTrue(LibraryViews.isMixed(view(3, CollectionType.FOLDERS)))
        assertFalse(LibraryViews.isMixed(view(4, CollectionType.MOVIES)))
        assertTrue(LibraryViews.isMusicVideos(view(5, CollectionType.MUSICVIDEOS)))
        assertFalse(LibraryViews.isMusicVideos(view(6, CollectionType.HOMEVIDEOS)))
    }

    @Test fun mixedLibraryExposesShowsAndMoviesTabsAndMusicVideosGetsTab() {
        val mixedOnly = listOf(view(1, null))
        assertEquals(listOf(Tab.Home, Tab.Shows, Tab.Movies, Tab.MyList), LibraryViews.tabsFor(mixedOnly))

        val musicVideosOnly = listOf(view(2, CollectionType.MUSICVIDEOS))
        assertEquals(listOf(Tab.Home, Tab.MyList, Tab.MusicVideos), LibraryViews.tabsFor(musicVideosOnly))
    }
}
