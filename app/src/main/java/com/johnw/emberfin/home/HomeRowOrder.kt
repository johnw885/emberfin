package com.johnw.emberfin.home

import com.johnw.emberfin.data.Seasons

/** The kinds of rows Home has, in their default order. [id] is what's stored, so it must not change. */
enum class HomeRowGroup(val id: String, val title: String) {
    ContinueWatching("resume", "Continue Watching"),
    NextUp("nextup", "Next Up"),
    MyList("mylist", "My List"),
    Seasonal("seasonal", "Seasonal"),
    Recommendations("recommendations", "Recommendations"),
    Latest("latest", "New in your libraries"),
    Collections("collections", "Collections"),
    Playlists("playlists", "Playlists"),
    Genres("genres", "Genres");

    companion object {
        fun fromId(id: String): HomeRowGroup? = entries.firstOrNull { it.id == id }

        /** The group a row belongs to, from its key (see HomeViewModel), or null for one this version doesn't know. */
        fun ofRow(key: String): HomeRowGroup? = when {
            key == HomeViewModel.KEY_RESUME -> ContinueWatching
            key == HomeViewModel.KEY_NEXT_UP -> NextUp
            key == HomeViewModel.KEY_MY_LIST -> MyList
            key == HomeViewModel.KEY_COLLECTIONS -> Collections
            key == HomeViewModel.KEY_PLAYLISTS -> Playlists
            key.startsWith("rec/") || key.startsWith("because/") -> Recommendations
            key.startsWith("latest/") -> Latest
            key.startsWith("genre/") -> Genres
            Seasons.ALL.any { it.key == key } -> Seasonal
            else -> null
        }
    }
}

/**
 * How a profile arranged Home. An empty [order] is the default mix, where recommendations and
 * "New in…" rows alternate; a saved one lists the groups from the top. Immutable and pure: each
 * change returns the new arrangement.
 */
data class HomeRowPrefs(val order: List<HomeRowGroup> = emptyList(), val hidden: Set<HomeRowGroup> = emptySet()) {
    val isDefault: Boolean get() = order.isEmpty() && hidden.isEmpty()

    fun shows(group: HomeRowGroup): Boolean = group !in hidden

    /** Every group from the top. One missing from [order] (added by an update) goes after its default neighbour. */
    val groups: List<HomeRowGroup>
        get() {
            val all = order.distinct().toMutableList()
            HomeRowGroup.entries.forEachIndexed { i, group ->
                if (group !in all) all.add(if (i == 0) 0 else all.indexOf(HomeRowGroup.entries[i - 1]) + 1, group)
            }
            return all
        }

    fun toggle(group: HomeRowGroup): HomeRowPrefs = copy(hidden = if (group in hidden) hidden - group else hidden + group)
    fun moveUp(group: HomeRowGroup): HomeRowPrefs = move(group, groups.indexOf(group) - 1)
    fun moveDown(group: HomeRowGroup): HomeRowPrefs = move(group, groups.indexOf(group) + 1)
    fun moveToTop(group: HomeRowGroup): HomeRowPrefs = move(group, 0)

    private fun move(group: HomeRowGroup, to: Int): HomeRowPrefs {
        val all = groups.toMutableList()
        if (to !in all.indices) return this
        all.remove(group)
        all.add(to, group)
        // Back in the default order: that's the default mix again, not a fixed order.
        return copy(order = if (all == HomeRowGroup.entries.toList()) emptyList() else all)
    }
}

/** Puts Home's rows in the profile's order. Pure, so it's unit-tested. */
object HomeRowOrder {
    /**
     * [rows] without the hidden groups, in the profile's order. Rows of one group keep the order
     * they came in, and so does everything while no order is saved. Rows of no known group go last.
     */
    fun <T> apply(rows: List<T>, prefs: HomeRowPrefs, key: (T) -> String): List<T> {
        val shown = rows.filter { row -> HomeRowGroup.ofRow(key(row))?.let(prefs::shows) ?: true }
        if (prefs.order.isEmpty()) return shown
        val place = prefs.groups.withIndex().associate { (i, group) -> group to i }
        return shown.sortedBy { row -> HomeRowGroup.ofRow(key(row))?.let(place::get) ?: Int.MAX_VALUE }
    }

    /**
     * [rows] (already arranged) after My List changed: [mine] replaces the row, or null takes it
     * away. A new row goes where a full refresh would put it, and never comes back while hidden.
     */
    fun <T> withMyList(rows: List<T>, mine: T?, prefs: HomeRowPrefs, key: (T) -> String): List<T> {
        val others = rows.filterNot { key(it) == HomeViewModel.KEY_MY_LIST }
        if (mine == null || !prefs.shows(HomeRowGroup.MyList)) return others
        val at = rows.indexOfFirst { key(it) == HomeViewModel.KEY_MY_LIST }.takeIf { it >= 0 }
            ?: (others.indexOfLast { key(it) == HomeViewModel.KEY_RESUME || key(it) == HomeViewModel.KEY_NEXT_UP } + 1)
        return apply(others.toMutableList().apply { add(at, mine) }, prefs, key)
    }
}
