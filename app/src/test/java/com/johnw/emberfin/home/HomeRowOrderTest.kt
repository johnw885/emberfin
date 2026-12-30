package com.johnw.emberfin.home

import com.johnw.emberfin.data.Seasons
import com.johnw.emberfin.home.HomeRowGroup.Collections
import com.johnw.emberfin.home.HomeRowGroup.ContinueWatching
import com.johnw.emberfin.home.HomeRowGroup.Genres
import com.johnw.emberfin.home.HomeRowGroup.Latest
import com.johnw.emberfin.home.HomeRowGroup.MyList
import com.johnw.emberfin.home.HomeRowGroup.NextUp
import com.johnw.emberfin.home.HomeRowGroup.Recommendations
import com.johnw.emberfin.home.HomeRowGroup.Seasonal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRowOrderTest {
    /** Home's default mix, as HomeViewModel builds it. */
    private val christmas = Seasons.ALL.first().key
    private val mix = listOf(
        "resume", "nextup", "mylist", christmas, "rec/1", "latest/a", "because/x", "latest/b", "rec/2", "collections", "playlists", "genre/1", "genre/2",
    )

    private fun apply(rows: List<String>, prefs: HomeRowPrefs) = HomeRowOrder.apply(rows, prefs) { it }

    @Test fun `no saved order keeps the mix as it is`() {
        assertEquals(mix, apply(mix, HomeRowPrefs()))
    }

    @Test fun `hiding alone keeps the mix, without those rows`() {
        val prefs = HomeRowPrefs(hidden = setOf(Recommendations, Seasonal))
        assertEquals(listOf("resume", "nextup", "mylist", "latest/a", "latest/b", "collections", "playlists", "genre/1", "genre/2"), apply(mix, prefs))
    }

    @Test fun `a saved order groups the rows and keeps the order inside a group`() {
        val prefs = HomeRowPrefs().moveToTop(Genres).toggle(Collections)
        assertEquals(
            listOf("genre/1", "genre/2", "resume", "nextup", "mylist", christmas, "rec/1", "because/x", "rec/2", "latest/a", "latest/b", "playlists"),
            apply(mix, prefs),
        )
    }

    @Test fun `rows of an unknown kind go last, and stay put without a saved order`() {
        val rows = listOf("resume", "something/new", "latest/a")
        assertEquals(rows, apply(rows, HomeRowPrefs()))
        assertEquals(listOf("latest/a", "resume", "something/new"), apply(rows, HomeRowPrefs().moveToTop(Latest)))
        assertNull(HomeRowGroup.ofRow("something/new"))
    }

    @Test fun `every row key Home uses has its group`() {
        assertEquals(HomeRowGroup.entries.toSet(), mix.mapNotNull(HomeRowGroup::ofRow).toSet())
        Seasons.ALL.forEach { assertEquals(Seasonal, HomeRowGroup.ofRow(it.key)) }
    }

    @Test fun `a group missing from the saved order goes after its default neighbour`() {
        val saved = HomeRowGroup.entries.toList() - MyList - ContinueWatching
        assertEquals(HomeRowGroup.entries.toList(), HomeRowPrefs(order = saved).groups)
        // Next Up was moved down, so My List (new here) follows it there.
        val moved = HomeRowPrefs(order = listOf(ContinueWatching, Latest, NextUp)).groups
        assertEquals(moved.indexOf(NextUp) + 1, moved.indexOf(MyList))
        assertEquals(HomeRowGroup.entries.toSet(), moved.toSet())
        assertEquals(HomeRowGroup.entries.size, moved.size)
    }

    @Test fun `moving there and back is the default mix again`() {
        val down = HomeRowPrefs().moveDown(NextUp)
        assertEquals(listOf(ContinueWatching, MyList, NextUp), down.groups.take(3))
        assertFalse(down.isDefault)
        assertTrue(down.moveUp(NextUp).isDefault)
        assertEquals(mix, apply(mix, down.moveUp(NextUp)))
    }

    @Test fun `the ends don't move further`() {
        assertEquals(HomeRowPrefs(), HomeRowPrefs().moveUp(ContinueWatching))
        assertEquals(HomeRowPrefs(), HomeRowPrefs().moveDown(Genres))
    }

    @Test fun `My List changes in place, comes in where a refresh puts it, and leaves when empty`() {
        val prefs = HomeRowPrefs()
        val rows = listOf("resume", "nextup", "latest/a")
        assertEquals(listOf("resume", "nextup", "mylist", "latest/a"), HomeRowOrder.withMyList(rows, "mylist", prefs) { it })
        assertEquals(listOf("mylist", "latest/a"), HomeRowOrder.withMyList(listOf("latest/a"), "mylist", prefs) { it })
        assertEquals(rows, HomeRowOrder.withMyList(rows + "mylist", null, prefs) { it })
        val last = HomeRowPrefs().moveToTop(Latest)
        assertEquals(listOf("latest/a", "resume", "nextup", "mylist"), HomeRowOrder.withMyList(apply(rows, last), "mylist", last) { it })
    }

    @Test fun `a hidden My List never comes back`() {
        val prefs = HomeRowPrefs(hidden = setOf(MyList))
        assertEquals(listOf("resume"), HomeRowOrder.withMyList(listOf("resume"), "mylist", prefs) { it })
    }
}
