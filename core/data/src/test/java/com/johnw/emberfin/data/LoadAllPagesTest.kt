package com.johnw.emberfin.data

import kotlinx.coroutines.runBlocking
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.Assert.assertEquals
import org.junit.Test

class LoadAllPagesTest {
    private fun items(range: IntRange) = range.map { BaseItemDto(id = UUID(0, it.toLong()), type = BaseItemKind.MOVIE) }
    private fun ids(items: List<BaseItemDto>) = items.map { it.id.leastSignificantBits.toInt() }

    @Test fun `loads every page until the server's total`() = runBlocking {
        val server = items(1..1234)
        val starts = mutableListOf<Int>()
        val shown = mutableListOf<Int>()
        val all = loadAllPages(pageSize = 500, onPage = { shown += it.size }) { start, limit ->
            starts += start
            Page(server.drop(start).take(limit), server.size)
        }
        assertEquals((1..1234).toList(), ids(all))
        assertEquals(listOf(0, 500, 1000), starts)
        assertEquals(listOf(500, 1000, 1234), shown)
    }

    @Test fun `a list that fits one page, exactly or not, takes one request`() = runBlocking {
        listOf(0, 3, 10).forEach { size ->
            var requests = 0
            val all = loadAllPages(pageSize = 10) { _, _ -> requests++; Page(items(1..size), size) }
            assertEquals(size, all.size)
            assertEquals(1, requests)
        }
    }

    @Test fun `a server that returns smaller pages than asked is still read to the end`() = runBlocking {
        val server = items(1..25)
        val all = loadAllPages(pageSize = 200) { start, _ -> Page(server.drop(start).take(10), server.size) }
        assertEquals(25, all.size)
    }

    @Test fun `stops when the list shrinks while loading`() = runBlocking {
        val all = loadAllPages(pageSize = 10) { start, _ -> Page(if (start == 0) items(1..10) else emptyList(), 30) }
        assertEquals(10, all.size)
    }

    @Test fun `an item that slid onto the next page is listed once`() = runBlocking {
        val all = loadAllPages(pageSize = 3) { start, _ -> Page(if (start == 0) items(1..3) else items(3..5), 6) }
        assertEquals(listOf(1, 2, 3, 4, 5), ids(all))
    }
}
