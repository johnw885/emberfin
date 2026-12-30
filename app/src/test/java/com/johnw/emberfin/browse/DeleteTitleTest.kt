package com.johnw.emberfin.browse

import com.johnw.emberfin.details.DetailsKeys
import com.johnw.emberfin.details.DetailsState
import com.johnw.emberfin.library.GridPaging
import com.johnw.emberfin.library.GridState
import com.johnw.emberfin.search.focusAfterDelete
import com.johnw.emberfin.ui.ItemFormat
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeleteTitleTest {
    private fun uuid(n: Long) = UUID(0, n)
    private fun movie(n: Long) = BaseItemDto(id = uuid(n), type = BaseItemKind.MOVIE, name = "Film $n", backdropImageTags = listOf("t"))
    private val show = BaseItemDto(id = uuid(100), type = BaseItemKind.SERIES, name = "Show")
    private fun season(n: Int) = BaseItemDto(id = uuid(100L + n), type = BaseItemKind.SEASON, name = "Season $n", seriesName = "Show", seriesId = show.id, indexNumber = n)
    private fun episode(s: Int, e: Int) = BaseItemDto(
        id = uuid(1000L * s + e), type = BaseItemKind.EPISODE, name = "Part $e", seriesName = "Show",
        seriesId = show.id, seasonId = season(s).id, parentIndexNumber = s, indexNumber = e,
    )

    @Test fun `only titles can be deleted, never lists or folders`() {
        val yes = setOf(BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.SEASON, BaseItemKind.EPISODE, BaseItemKind.VIDEO)
        BaseItemKind.entries.forEach { assertEquals(it.name, it in yes, ItemFormat.canDelete(BaseItemDto(id = uuid(1), type = it))) }
    }

    @Test fun `the question names the title`() {
        assertEquals("Delete Film 1 (2019)?", ItemFormat.deleteQuestion(movie(1).copy(productionYear = 2019)))
        assertEquals("Delete the whole show Show?", ItemFormat.deleteQuestion(show))
        assertEquals("Delete Show · Season 2?", ItemFormat.deleteQuestion(season(2)))
        assertEquals("Delete Show · S2:E5 · Part 5?", ItemFormat.deleteQuestion(episode(2, 5)))
    }

    @Test fun `the message says how much goes`() {
        val end = " from the server for good. It can't be undone."
        assertEquals("This removes the files$end", ItemFormat.deleteMessage(movie(1)))
        assertEquals("This removes all 12 episodes$end", ItemFormat.deleteMessage(show.copy(recursiveItemCount = 12)))
        assertEquals("This removes 1 episode$end", ItemFormat.deleteMessage(season(1).copy(recursiveItemCount = 1)))
        assertEquals("This removes every file in it$end", ItemFormat.deleteMessage(show))
    }

    @Test fun `a season without a folder gets its own explanation`() {
        assertTrue("no folder" in ItemFormat.deleteRefused(season(1)))
        assertFalse("no folder" in ItemFormat.deleteRefused(season(1).copy(path = "/x")))
        assertFalse("no folder" in ItemFormat.deleteRefused(movie(1)))
    }

    @Test fun `rows drop the title, and a row left empty goes too`() {
        val rows = listOf(RowUi("a", "A", RowStyle.Poster, listOf(movie(1), movie(2))), RowUi("b", "B", RowStyle.Poster, listOf(movie(1))))
        val left = rows.withoutTitle(uuid(1))
        assertEquals(listOf("a"), left.map { it.key })
        assertEquals(listOf(uuid(2)), left[0].items.map { it.id })
    }

    @Test fun `the billboard moves on only when its own title was deleted`() {
        val rows = listOf(RowUi("a", "A", RowStyle.Poster, listOf(movie(1), episode(1, 1), movie(2))))
        assertEquals(uuid(5), Billboard.afterDelete(movie(5), uuid(1), rows)?.id)
        assertEquals(uuid(2), Billboard.afterDelete(movie(1), uuid(1), rows)?.id)
        assertNull(Billboard.afterDelete(movie(1), uuid(1), emptyList()))
    }

    @Test fun `the grid's total follows`() {
        val g = GridPaging.without(GridState(items = listOf(movie(1), movie(2)), total = 10), uuid(1))
        assertEquals(1, g.items.size)
        assertEquals(9, g.total)
        assertEquals(10, GridPaging.without(GridState(items = listOf(movie(2)), total = 10), uuid(1)).total)
    }

    @Test fun `search focus moves to the tile that took its place`() {
        val before = listOf(movie(1), movie(2), movie(3))
        assertEquals(uuid(3).toString(), focusAfterDelete(before, listOf(movie(1), movie(3)), uuid(2).toString()))
        assertEquals(uuid(2).toString(), focusAfterDelete(before, listOf(movie(1), movie(2)), uuid(3).toString()))
        assertNull(focusAfterDelete(before, listOf(movie(1), movie(3)), uuid(1).toString()))
        assertNull(focusAfterDelete(listOf(movie(1)), emptyList(), uuid(1).toString()))
    }

    private val page = DetailsState(
        title = show, playTarget = episode(2, 1), seasons = listOf(season(1), season(2), season(3)), seasonIndex = 1,
        episodes = listOf(episode(2, 1), episode(2, 2), episode(2, 3)), similar = listOf(movie(1), movie(2)),
    )

    @Test fun `the page closes when its own title is deleted`() {
        assertTrue(page.without(show.id).deleted)
        assertFalse(page.without(uuid(1)).deleted)
    }

    @Test fun `a deleted season leaves with its episodes and the play target`() {
        val left = page.without(season(2).id)
        assertNull(left.playTarget)
        assertTrue(left.episodes.isEmpty())
        assertEquals(listOf(season(1).id, season(3).id), left.seasons.map { it.id })
        assertEquals(1, left.seasonIndex)
        // Another season's delete keeps the open tab.
        val other = page.without(season(1).id)
        assertEquals(season(2).id, other.seasons[other.seasonIndex].id)
        assertEquals(page.playTarget, other.playTarget)
    }

    @Test fun `focus goes to the neighbour of a deleted tile, or to Play`() {
        fun after(id: UUID, focused: String, from: DetailsState = page) = DetailsKeys.afterDelete(from, from.without(id), focused, id)
        val (e1, e2, e3) = page.episodes
        assertEquals(DetailsKeys.episode(e3), after(e2.id, DetailsKeys.episode(e2)))
        assertEquals(DetailsKeys.episode(e2), after(e3.id, DetailsKeys.episode(e3)))
        assertNull(after(e1.id, DetailsKeys.episode(e2)))
        assertNull(after(e1.id, "delete"))
        assertEquals("play", after(e1.id, DetailsKeys.episode(e1), page.copy(episodes = listOf(e1))))
        val list = DetailsState(children = listOf(movie(1), movie(2), movie(3)))
        assertEquals(DetailsKeys.child(movie(3), 1), after(uuid(2), DetailsKeys.child(movie(2), 1), list))
    }
}
