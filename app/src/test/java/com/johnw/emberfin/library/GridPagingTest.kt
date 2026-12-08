package com.johnw.emberfin.library

import com.johnw.emberfin.data.LibraryQuery
import com.johnw.emberfin.data.LibraryRepository
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class GridPagingTest {
    private val q = LibraryQuery(kinds = LibraryRepository.MovieKinds)
    private fun item(n: Int, date: LocalDateTime? = null) =
        BaseItemDto(id = UUID(0, n.toLong()), type = BaseItemKind.VIDEO, premiereDate = date)

    @Test fun aFailedPageNoLongerBlocksPaging() {
        val loading = GridState(query = q, items = List(70) { item(it) }, total = 200, loading = true)
        assertFalse(GridPaging.shouldLoad(loading))
        val failed = GridPaging.failed(loading)
        assertFalse(failed.loading)
        assertEquals(70, failed.items.size)
        assertTrue(GridPaging.shouldLoad(failed))
    }

    @Test fun stopsWhenEverythingIsIn() {
        assertFalse(GridPaging.shouldLoad(GridState(query = q, items = List(5) { item(it) }, total = 5)))
        assertTrue(GridPaging.shouldLoad(GridState(query = q)))
        assertFalse(GridPaging.shouldLoad(GridState(query = null)))
    }

    @Test fun homeVideosFromSeveralLibrariesNewestFirst() {
        val d = { y: Int -> LocalDateTime.of(y, 1, 1, 0, 0) }
        val merged = newestFirst(listOf(listOf(item(1, d(2020)), item(2, null)), listOf(item(3, d(2024)), item(1, d(2020)))))
        assertEquals(listOf(3L, 1L, 2L), merged.map { it.id.leastSignificantBits })
    }
}
