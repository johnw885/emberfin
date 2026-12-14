package com.johnw.emberfin.data

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import java.time.LocalDate
import java.time.Month

/**
 * Collections (box sets) shown as one tile, the way Jellyfin's "group movies into collections"
 * option works: a row's members of a collection are replaced by the collection, at the first
 * member's place. Titles outside any collection are left alone.
 */
object CollectionGrouping {
    /**
     * [membership] maps a title's id to the collection it belongs to. A collection replaces its
     * members only when at least [minMembers] of them are in [items]; otherwise they stay as they
     * are. Duplicates (a collection reached twice, or a title listed twice) are dropped.
     */
    fun collapse(items: List<BaseItemDto>, membership: Map<UUID, BaseItemDto>, minMembers: Int = 1): List<BaseItemDto> {
        if (membership.isEmpty()) return items.distinctBy { it.id }
        val counts = items.distinctBy { it.id }.mapNotNull { membership[it.id]?.id }.groupingBy { it }.eachCount()
        val seen = HashSet<UUID>()
        return items.mapNotNull { item ->
            val set = membership[item.id]
            val shown = if (set != null && (counts[set.id] ?: 0) >= minMembers) set else item
            shown.takeIf { seen.add(it.id) }
        }
    }
}

/**
 * The seasonal "Christmas Movies" row on Home.
 *
 * When: November 15 through January 1, inclusive, by the TV's local date.
 *
 * What: movies and series tagged `christmas` (Jellyfin stores TMDB keywords as tags, and TMDB
 * gives real Christmas films that keyword) or with a "Christmas" genre (other metadata sources,
 * or a tag/genre added by hand in Jellyfin's metadata editor to include a title TMDB misses).
 * Both matches are case-insensitive on the server.
 *
 * Collections: a collection shows as one tile only when at least two of its members are
 * Christmas titles; a lone Christmas title from a franchise (one Christmas sequel, say) shows on
 * its own, so the row doesn't pull in the franchise's other films.
 */
object ChristmasSeason {
    const val TITLE = "Christmas Movies"
    const val TAG = "christmas"
    const val GENRE = "Christmas"
    const val MIN_COLLECTION_MEMBERS = 2

    fun isOn(date: LocalDate): Boolean = when (date.month) {
        Month.NOVEMBER -> date.dayOfMonth >= 15
        Month.DECEMBER -> true
        Month.JANUARY -> date.dayOfMonth == 1
        else -> false
    }
}

/**
 * A seasonal Home row: when it shows (the TV's local date), what goes in it, and its title.
 * Titles match a tag (TMDB keywords arrive as tags) and/or a genre, case-insensitively on the server.
 */
data class Season(
    /** Row key, also the row cache's key. */
    val key: String,
    val title: String,
    val tag: String,
    val genre: String,
    /** false: tagged titles and the genre together. true: the genre only when nothing has the tag. */
    val genreOnlyAsFallback: Boolean,
    /** Whether the row also shows on kids profiles. */
    val forKids: Boolean,
    val minCollectionMembers: Int,
    val isOn: (LocalDate) -> Boolean,
) {
    /** The row's titles from the tag and genre queries, without duplicates. */
    fun <T> combine(byTag: List<T>, byGenre: List<T>, id: (T) -> Any): List<T> =
        if (genreOnlyAsFallback) byTag.ifEmpty { byGenre }.distinctBy(id) else (byTag + byGenre).distinctBy(id)
}

/** The seasonal rows. Christmas as it always was, plus Halloween through October (never for kids). */
object Seasons {
    val CHRISTMAS = Season(
        key = "christmas", title = ChristmasSeason.TITLE, tag = ChristmasSeason.TAG, genre = ChristmasSeason.GENRE,
        genreOnlyAsFallback = false, forKids = true, minCollectionMembers = ChristmasSeason.MIN_COLLECTION_MEMBERS,
        isOn = ChristmasSeason::isOn,
    )
    val HALLOWEEN = Season(
        key = "halloween", title = "Halloween Movies", tag = "halloween", genre = "Horror",
        genreOnlyAsFallback = true, forKids = false, minCollectionMembers = 2,
        isOn = { it.month == Month.OCTOBER },
    )
    val ALL = listOf(CHRISTMAS, HALLOWEEN)

    fun active(date: LocalDate, kids: Boolean): List<Season> = ALL.filter { it.isOn(date) && (it.forKids || !kids) }
}

/**
 * Movie collections play on: the film after another in its collection (box set), by release.
 * Only films count (a set may also hold series or episodes). Films without a release date or
 * year go after the dated ones, in the order they came; a tie keeps the given order.
 */
object CollectionOrder {
    fun next(children: List<BaseItemDto>, id: UUID): BaseItemDto? {
        val films = children.filter { it.type == BaseItemKind.MOVIE }.distinctBy { it.id }
            .sortedWith(compareBy(nullsLast()) { releaseKey(it) })
        val at = films.indexOfFirst { it.id == id }
        return if (at < 0) null else films.getOrNull(at + 1)
    }

    /** Release date, else 1 January of the production year, else null (unknown). */
    private fun releaseKey(item: BaseItemDto): LocalDate? =
        item.premiereDate?.toLocalDate() ?: item.productionYear?.let { LocalDate.of(it, 1, 1) }
}
