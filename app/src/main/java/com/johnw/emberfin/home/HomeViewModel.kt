package com.johnw.emberfin.home

import androidx.lifecycle.viewModelScope
import com.johnw.emberfin.browse.Billboard
import com.johnw.emberfin.browse.BrowseViewModel
import com.johnw.emberfin.browse.RowStyle
import com.johnw.emberfin.browse.RowUi
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.CachedRow
import com.johnw.emberfin.data.CachedScreen
import com.johnw.emberfin.data.DailyPicks
import com.johnw.emberfin.data.Season
import com.johnw.emberfin.data.Seasons
import com.johnw.emberfin.data.CollectionGrouping
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.Recommendations
import com.johnw.emberfin.data.SessionManager
import com.johnw.emberfin.data.ScreenCacheKeys
import com.johnw.emberfin.data.UserDataVersion
import com.johnw.emberfin.watchnext.WatchNext
import kotlinx.coroutines.flow.first
import com.johnw.emberfin.data.RowCache
import com.johnw.emberfin.data.isUnreachable
import com.johnw.emberfin.shell.LibraryViews
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import java.time.LocalDate

data class HomeState(
    val billboard: BaseItemDto? = null,
    val rows: List<RowUi> = emptyList(),
    val loading: Boolean = true,
    val fromCache: Boolean = false,
    val error: String? = null,
)

/**
 * Home: the billboard and the rows. The cached copy (if any) is shown first, then every row is
 * fetched in parallel and the screen and cache are replaced with the fresh result.
 */
class HomeViewModel(
    library: LibraryRepository,
    session: ActiveSession,
    private val cache: RowCache,
    private val sessions: SessionManager,
    versions: UserDataVersion,
    private val watchNext: WatchNext,
) : BrowseViewModel(library, session, versions) {
    private val _state = MutableStateFlow(HomeState())
    val state: StateFlow<HomeState> = _state.asStateFlow()
    /** Kids mode (read on every refresh, so turning it on or off in Settings applies on return). */
    private var kids = false
    private val cacheKey get() = ScreenCacheKeys.home(session.account.key, kids)

    @Volatile private var cachedMembership: Map<UUID, BaseItemDto> = emptyMap()
    private var membershipJob: Job? = null
    private var lastRawRows: List<RawRow> = emptyList()

    private data class RawRow(val row: RowUi, val groupMinMembers: Int?)

    init {
        viewModelScope.launch {
            kids = sessions.lock(session.account).first().kids
            cache.load(cacheKey)?.let { cached ->
                seedDaily(cached)
                if (_state.value.rows.isEmpty()) {
                    _state.value = HomeState(
                        billboard = cached.billboard,
                        rows = cached.rows.map { RowUi(it.key, it.title, RowStyle.fromName(it.style), it.items) },
                        loading = true, fromCache = true,
                    )
                }
            }
            refresh()
        }
    }

    fun refresh() = launchRefresh {
        val started = android.os.SystemClock.elapsedRealtime()
        val wasKids = kids
        kids = sessions.lock(session.account).first().kids
        if (kids != wasKids) {
            lastRawRows = emptyList()
            _state.value = HomeState()
        }
        val (featured, rawRows) = if (kids) loadKids() else load()
        lastRawRows = rawRows
        val membership = cachedMembership
        val rows = collapseRows(rawRows, membership)
        // Google TV's "Continue watching" row follows Home's (kids Home has no Next Up row).
        watchNext.publish(session, rows.firstOrNull { it.key == KEY_RESUME }?.items.orEmpty(), rows.firstOrNull { it.key == KEY_NEXT_UP }?.items.orEmpty())
        val pick = Billboard.pick(_state.value.billboard, featured)
        _state.value = HomeState(billboard = pick.show, rows = rows, loading = false)
        // Before/after timing of the network work on the TV: `adb logcat -s EmberfinHome`.
        android.util.Log.d(TAG, "Home refresh ${android.os.SystemClock.elapsedRealtime() - started} ms, ${rows.size} rows${if (kids) " (kids)" else ""}")
        cache.save(cacheKey, pick.next, rows.map { CachedRow(it.key, it.title.orEmpty(), it.style.name, it.items) })
    }

    private fun collapseRows(rawRows: List<RawRow>, membership: Map<UUID, BaseItemDto>): List<RowUi> =
        rawRows.map { raw ->
            val min = raw.groupMinMembers
            if (min == null || membership.isEmpty()) raw.row
            else raw.row.copy(items = CollectionGrouping.collapse(raw.row.items, membership, min))
        }

    /**
     * Kicks off collection-membership loading in [viewModelScope] and waits briefly ([MEMBERSHIP_WAIT_MS]).
     * When cached in [LibraryRepository], it returns immediately; on a cold 200-collection load,
     * Home renders right away and re-collapses in place once membership arrives.
     */
    private suspend fun ensureMembership() {
        val job = membershipJob?.takeIf { it.isActive } ?: viewModelScope.launch {
            val loaded = optional(emptyMap()) { library.collectionMembership(session) }
            if (loaded != cachedMembership) {
                cachedMembership = loaded
                val raw = lastRawRows
                if (raw.isNotEmpty() && loaded.isNotEmpty()) {
                    val grouped = collapseRows(raw, loaded)
                    _state.update { st ->
                        if (st.loading || st.rows.isEmpty()) st else st.copy(rows = grouped)
                    }
                    cache.save(
                        cacheKey,
                        _state.value.billboard,
                        grouped.map { CachedRow(it.key, it.title.orEmpty(), it.style.name, it.items) },
                    )
                }
            }
        }.also { membershipJob = it }
        if (cachedMembership.isEmpty()) {
            withTimeoutOrNull(MEMBERSHIP_WAIT_MS) { job.join() }
        }
    }

    override fun onError(e: Exception) {
        _state.update { it.copy(loading = false, error = if (it.rows.isEmpty()) loadError("your library", e) else null) }
    }

    override fun onMyListChanged() {
        // My List is a row on Home: refresh it quietly.
        launchSafely {
            val mine = library.favorites(session)
            _state.update { st ->
                val others = st.rows.filterNot { it.key == KEY_MY_LIST }
                val idx = st.rows.indexOfFirst { it.key == KEY_MY_LIST }.takeIf { it >= 0 } ?: minOf(2, others.size)
                val rows = if (mine.isEmpty()) others else others.toMutableList().apply { add(minOf(idx, size), RowUi(KEY_MY_LIST, "My List", RowStyle.Poster, mine)) }
                st.copy(rows = rows)
            }
        }
    }

    private suspend fun load(): Pair<List<BaseItemDto>, List<RawRow>> = coroutineScope {
        val s = session
        // Start membership off-scope so cold 200-collection fetching never blocks initial Home render.
        val membershipWait = async { ensureMembership() }
        // Rows that don't need the library list start first, so they don't wait for that round trip.
        val featured = async { optional(emptyList()) { library.featured(s, listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES)) } }
        val seasonal = async { seasonRows(kids = false) }
        val resume = async { row(KEY_RESUME, "Continue Watching", RowStyle.Landscape) { library.resume(s) } }
        val nextUp = async { row(KEY_NEXT_UP, "Next Up", RowStyle.Landscape) { library.nextUp(s) } }
        val myList = async { row(KEY_MY_LIST, "My List", RowStyle.Poster) { library.favorites(s) } }
        val genres = async { genreRows { true } }
        // "Because you watched…": the server's movie recommendations, and titles like the series played last.
        val recs = async {
            Recommendations.pick(optional(emptyList()) { library.movieRecommendations(s) }).map { (title, r) ->
                RowUi("rec/${r.categoryId}", title, RowStyle.Poster, r.items.orEmpty())
            }
        }
        val seriesLike = async {
            optional(null) { library.lastPlayedSeries(s) }?.let { (id, name) ->
                row("because/$id", "Because you watched $name", RowStyle.Poster) { library.similar(s, id).filter { it.id != id } }
                    ?.takeIf { it.items.size >= 3 }
            }
        }
        val collections = async { row(KEY_COLLECTIONS, "Collections", RowStyle.Poster) { library.collections(s) } }
        val playlists = async { row(KEY_PLAYLISTS, "Your Playlists", RowStyle.Poster) { library.playlists(s) } }
        val latest = library.views(s)
            .filter {
                LibraryRepository.isMovies(it) ||
                    LibraryRepository.isShows(it) ||
                    LibraryRepository.isHomeVideos(it) ||
                    LibraryViews.isMixed(it) ||
                    LibraryViews.isMusicVideos(it)
            }
            .map { v ->
                async {
                    val style = if (LibraryRepository.isHomeVideos(v) || LibraryViews.isMusicVideos(v)) RowStyle.Landscape else RowStyle.Poster
                    row("latest/${v.id}", "New in ${v.name}", style) { library.latest(s, v.id) }
                }
            }
        membershipWait.await()
        val latestRows = latest.awaitAll().filterNotNull().map { RawRow(it, 1) }
        val recRows = recs.await().map { RawRow(it, 1) }
        // Netflix-style mix: personal rows between the "New in…" rows rather than all at the end.
        val rows = buildList {
            listOfNotNull(resume.await(), nextUp.await(), myList.await()).forEach { add(RawRow(it, null)) }
            addAll(seasonal.await())
            recRows.firstOrNull()?.let(::add)
            latestRows.firstOrNull()?.let(::add)
            seriesLike.await()?.let { add(RawRow(it, 1)) }
            addAll(latestRows.drop(1))
            addAll(recRows.drop(1))
            listOfNotNull(collections.await(), playlists.await()).forEach { add(RawRow(it, null)) }
            genres.await().forEach { add(RawRow(it, 1)) }
        }
        featured.await() to rows
    }

    /**
     * Kids mode: a simpler Home with no home videos and no recommendations, and only family
     * genres. The server's parental rating limit for the user is what actually filters titles.
     */
    private suspend fun loadKids(): Pair<List<BaseItemDto>, List<RawRow>> = coroutineScope {
        val s = session
        val membershipWait = async { ensureMembership() }
        val featured = async { optional(emptyList()) { library.featured(s, listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES)) } }
        val resume = async { row(KEY_RESUME, "Continue Watching", RowStyle.Landscape) { library.resume(s) } }
        val myList = async { row(KEY_MY_LIST, "My List", RowStyle.Poster) { library.favorites(s) } }
        val genres = async { genreRows { name -> KidsGenres.any { name.contains(it, ignoreCase = true) } } }
        val seasonal = async { seasonRows(kids = true) }
        val views = library.views(s).filter { LibraryRepository.isMovies(it) || LibraryRepository.isShows(it) || LibraryViews.isMixed(it) }
        val latest = views.map { v -> async { row("latest/${v.id}", "New in ${v.name}", RowStyle.Poster) { library.latest(s, v.id) } } }
        membershipWait.await()
        val rows = buildList {
            listOfNotNull(resume.await(), myList.await()).forEach { add(RawRow(it, null)) }
            addAll(seasonal.await())
            latest.awaitAll().filterNotNull().forEach { add(RawRow(it, null)) }
            genres.await().forEach { add(RawRow(it, null)) }
        }
        featured.await() to rows
    }

    /** Three genre rows from the eight biggest genres that pass [allow], a different trio each day. */
    private suspend fun genreRows(allow: (String) -> Boolean): List<RowUi> = coroutineScope {
        val kinds = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES)
        val all = optional(emptyList()) { library.genres(session, kinds) }.filter { allow(it.name.orEmpty()) }
        val top = all.sortedByDescending { (it.movieCount ?: 0) + (it.seriesCount ?: 0) + (it.childCount ?: 0) }.take(8)
        val day = today().toEpochDay()
        top.shuffled(kotlin.random.Random(day.toInt())).take(3).map { g ->
            async {
                val key = "genre/${g.id}"
                row(key, g.name.orEmpty(), RowStyle.Poster) { library.daily(session, dailyKey(key), day) { library.byGenre(session, g.id, kinds) } }
            }
        }.awaitAll().filterNotNull()
    }

    /**
     * The seasonal rows on today's date (the TV's local date): "Christmas Movies" from November 15
     * through January 1, "Halloween Movies" in October (not on kids profiles). See [Seasons].
     */
    private suspend fun seasonRows(kids: Boolean): List<RawRow> = coroutineScope {
        Seasons.active(today(), kids).map { season -> async { seasonRow(season) } }.awaitAll().filterNotNull()
    }

    private suspend fun seasonRow(season: Season): RawRow? =
        row(season.key, season.title, RowStyle.Poster) {
            library.daily(session, dailyKey(season.key), today().toEpochDay()) { library.seasonal(session, season) }
        }?.let { RawRow(it, season.minCollectionMembers) }

    /**
     * Rows kept in the day's order (genre and seasonal rows; see [LibraryRepository.daily]), and
     * seeding those picks from a screen cached earlier today, so an app restart keeps the order too.
     */
    private fun isDaily(rowKey: String) = rowKey.startsWith("genre/") || Seasons.ALL.any { it.key == rowKey }
    private fun dailyKey(rowKey: String) = "home/$rowKey"

    private fun seedDaily(cached: CachedScreen) {
        val day = today()
        if (!DailyPicks.savedOn(day, cached.savedAt)) return
        cached.rows.filter { isDaily(it.key) }.forEach {
            library.seedDaily(session.account.key, dailyKey(it.key), day.toEpochDay(), it.items.map { item -> item.id })
        }
    }

    private suspend fun row(key: String, title: String, style: RowStyle, fetch: suspend () -> List<BaseItemDto>): RowUi? =
        optional(null) { fetch() }?.takeIf { it.isNotEmpty() }?.let { RowUi(key, title, style, it) }

    companion object {
        private const val TAG = "EmberfinHome"
        private const val MEMBERSHIP_WAIT_MS = 150L
        const val KEY_RESUME = "resume"
        const val KEY_NEXT_UP = "nextup"
        const val KEY_MY_LIST = "mylist"
        const val KEY_COLLECTIONS = "collections"
        const val KEY_PLAYLISTS = "playlists"

        /** Today's date on the TV. Debug builds can fake it (`--es today 2026-07-04`) to test seasonal rows. */
        @Volatile var debugToday: LocalDate? = null
        fun today(): LocalDate = debugToday ?: LocalDate.now()
        val KidsGenres = listOf("Animation", "Family", "Kids", "Children", "Adventure", "Fantasy", "Comedy")
    }
}

/** The message a screen shows when its first load fails. */
fun loadError(what: String, e: Exception): String =
    if (e.isUnreachable()) "Can't reach the server, so $what can't load right now."
    else "Couldn't load $what (${e.message ?: e.javaClass.simpleName})."
