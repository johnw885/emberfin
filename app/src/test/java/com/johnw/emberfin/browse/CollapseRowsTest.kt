package com.johnw.emberfin.browse

import com.johnw.emberfin.library.latestKinds
import com.johnw.emberfin.shell.Tab
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CollapseRowsTest {
    private fun item(n: Int, kind: BaseItemKind = BaseItemKind.MOVIE) = BaseItemDto(id = UUID(0, n.toLong()), type = kind)
    private val set = item(100, BaseItemKind.BOX_SET)
    private val membership = mapOf(item(1).id to set, item(2).id to set)
    private fun raw(min: Int?, vararg items: Int) = RawRow(RowUi("k", "Row", RowStyle.Poster, items.map { item(it) }), min)
    private fun ids(rows: List<RowUi>) = rows.map { r -> r.items.map { it.id.leastSignificantBits.toInt() } }

    @Test fun `rows are shown as they came until collections are known, then grouped`() {
        val rows = listOf(raw(1, 1, 2, 3))
        assertEquals(listOf(listOf(1, 2, 3)), ids(collapseRows(rows, emptyMap())))
        assertEquals(listOf(listOf(100, 3)), ids(collapseRows(rows, membership)))
    }

    @Test fun `a title listed twice shows once, with or without collections`() {
        assertEquals(listOf(listOf(3, 4)), ids(collapseRows(listOf(raw(1, 3, 4, 3)), emptyMap())))
        assertEquals(listOf(listOf(3, 4)), ids(collapseRows(listOf(raw(1, 3, 4, 3)), membership)))
    }

    @Test fun `each row keeps its own rule`() {
        assertEquals(
            listOf(listOf(1, 2), listOf(1, 3), listOf(100)),
            ids(collapseRows(listOf(raw(null, 1, 2), raw(2, 1, 3), raw(2, 1, 2)), membership)),
        )
    }

    @Test fun `a mixed library's New in row asks only for the tab's kind`() {
        fun view(type: CollectionType?) = BaseItemDto(id = UUID(0, 1), type = BaseItemKind.COLLECTION_FOLDER, collectionType = type)
        assertEquals(listOf(BaseItemKind.EPISODE), latestKinds(view(null), Tab.Shows))
        assertEquals(listOf(BaseItemKind.MOVIE), latestKinds(view(CollectionType.UNKNOWN), Tab.Movies))
        assertNull(latestKinds(view(CollectionType.TVSHOWS), Tab.Shows))
        assertNull(latestKinds(view(CollectionType.MOVIES), Tab.Movies))
    }
}
