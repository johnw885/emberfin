package com.johnw.emberfin.data

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class CollectionOrderTest {
    private fun film(n: Long, year: Int? = null, date: LocalDateTime? = null, type: BaseItemKind = BaseItemKind.MOVIE) =
        BaseItemDto(id = UUID(0L, n), name = "Film $n", type = type, productionYear = year, premiereDate = date)

    private fun at(y: Int, m: Int = 1, d: Int = 1) = LocalDateTime.of(y, m, d, 0, 0)

    @Test fun `next film by release date`() {
        val list = listOf(film(1, date = at(1981, 6, 12)), film(2, date = at(1984, 5, 23)), film(3, date = at(1989, 5, 24)))
        assertEquals(UUID(0L, 2), CollectionOrder.next(list, UUID(0L, 1))?.id)
        assertEquals(UUID(0L, 3), CollectionOrder.next(list, UUID(0L, 2))?.id)
    }

    @Test fun `sorts even when the server's order is off`() {
        val list = listOf(film(3, date = at(1989)), film(1, date = at(1981)), film(2, date = at(1984)))
        assertEquals(UUID(0L, 2), CollectionOrder.next(list, UUID(0L, 1))?.id)
    }

    @Test fun `last film has no next`() {
        val list = listOf(film(1, date = at(2001)), film(2, date = at(2002)))
        assertNull(CollectionOrder.next(list, UUID(0L, 2)))
    }

    @Test fun `film not in the collection has no next`() {
        assertNull(CollectionOrder.next(listOf(film(1, 2001), film(2, 2002)), UUID(0L, 9)))
        assertNull(CollectionOrder.next(emptyList(), UUID(0L, 1)))
    }

    @Test fun `production year stands in for a missing date`() {
        val list = listOf(film(1, date = at(2003, 5)), film(2, year = 2001), film(3, date = at(2002, 2)))
        assertEquals(UUID(0L, 3), CollectionOrder.next(list, UUID(0L, 2))?.id)
        assertEquals(UUID(0L, 1), CollectionOrder.next(list, UUID(0L, 3))?.id)
    }

    @Test fun `unknown dates go last, in the given order`() {
        val list = listOf(film(1), film(2, date = at(2010)), film(3), film(4, date = at(2012)))
        assertEquals(UUID(0L, 4), CollectionOrder.next(list, UUID(0L, 2))?.id)
        assertEquals(UUID(0L, 1), CollectionOrder.next(list, UUID(0L, 4))?.id)
        assertEquals(UUID(0L, 3), CollectionOrder.next(list, UUID(0L, 1))?.id)
        assertNull(CollectionOrder.next(list, UUID(0L, 3)))
    }

    @Test fun `only films count`() {
        val list = listOf(
            film(1, date = at(2001)),
            film(2, date = at(2002), type = BaseItemKind.SERIES),
            film(3, date = at(2003)),
        )
        assertEquals(UUID(0L, 3), CollectionOrder.next(list, UUID(0L, 1))?.id)
    }
}
