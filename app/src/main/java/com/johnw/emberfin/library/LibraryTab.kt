package com.johnw.emberfin.library

import com.johnw.emberfin.browse.stopHorizontalExit
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Text
import com.johnw.emberfin.browse.Billboard
import com.johnw.emberfin.browse.withoutTitle
import com.johnw.emberfin.data.without
import com.johnw.emberfin.browse.BrowseActions
import com.johnw.emberfin.browse.BrowseLayout
import com.johnw.emberfin.browse.BrowseViewModel
import com.johnw.emberfin.browse.RowStyle
import com.johnw.emberfin.browse.RawRow
import com.johnw.emberfin.browse.RowUi
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.CachedRow
import com.johnw.emberfin.data.CachedScreen
import com.johnw.emberfin.data.DailyPicks
import com.johnw.emberfin.data.LibraryQuery
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.Page
import com.johnw.emberfin.data.LibrarySort
import com.johnw.emberfin.data.RowCache
import com.johnw.emberfin.data.UserDataVersion
import com.johnw.emberfin.shell.Tab
import com.johnw.emberfin.ui.ActionButton
import com.johnw.emberfin.ui.ChoiceDialog
import com.johnw.emberfin.ui.Dimens
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinType
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind

data class Genre(val id: UUID, val name: String)

data class Library(val id: UUID, val name: String)

data class GridState(
    val query: LibraryQuery? = null,
    val items: List<BaseItemDto> = emptyList(),
    val total: Int = 0,
    val loading: Boolean = false,
    val genres: List<Genre> = emptyList(),
    /** Libraries of this kind; the header offers a choice when there are two or more. */
    val libraries: List<Library> = emptyList(),
)

/** The "All" grid's paging flags. Pure, so it's unit-tested. */
object GridPaging {
    /** Whether a next page should be asked for now. */
    fun shouldLoad(g: GridState): Boolean = g.query != null && !g.loading && !(g.total > 0 && g.items.size >= g.total)

    /** [page] added to what's there. Nothing new in it means that was all, whatever the server's total says. */
    fun append(g: GridState, page: Page): GridState {
        val items = (g.items + page.items).distinctBy { it.id }
        return g.copy(items = items, total = if (items.size == g.items.size) items.size else page.total, loading = false)
    }

    /** After [id] was deleted. */
    fun without(g: GridState, id: UUID): GridState {
        val items = g.items.without(id)
        return g.copy(items = items, total = (g.total - (g.items.size - items.size)).coerceAtLeast(0))
    }

    /** After a page failed: not loading any more, so the next near-end tries again. */
    fun failed(g: GridState): GridState = g.copy(loading = false)
}

/**
 * What a tab's "New in" row asks a library for: a mixed library holds both kinds, so Shows takes
 * only its episodes (the server groups them into series) and Movies only its movies. Null = everything.
 */
internal fun latestKinds(view: BaseItemDto, tab: Tab): List<BaseItemKind>? = when {
    !LibraryRepository.isMixed(view) -> null
    tab == Tab.Shows -> listOf(BaseItemKind.EPISODE)
    else -> LibraryRepository.MovieKinds
}

data class LibraryTabState(
    val title: String = "",
    val billboard: BaseItemDto? = null,
    val rows: List<RowUi> = emptyList(),
    val grid: GridState = GridState(),
    val loading: Boolean = true,
    val error: String? = null,
)

/**
 * Shows or Movies, across every library of that kind: a billboard, a "New in" row per library
 * and genre rows, then an "All" grid with sort and filters (and a library choice when there are
 * several) that pages in as focus nears its end.
 */
class LibraryTabViewModel(
    library: LibraryRepository,
    session: ActiveSession,
    private val cache: RowCache,
    versions: UserDataVersion,
    val tab: Tab,
) : BrowseViewModel(library, session, versions) {
    private val _state = MutableStateFlow(LibraryTabState(title = tab.label))
    val state: StateFlow<LibraryTabState> = _state.asStateFlow()
    private val kinds = if (tab == Tab.Shows) LibraryRepository.ShowKinds else LibraryRepository.MovieKinds
    private val cacheKey = com.johnw.emberfin.data.ScreenCacheKeys.tab(tab.name, session.account.key)
    private var pageJob: Job? = null
    /** The billboard cached for the next launch (see [Billboard]). */
    private var nextBillboard: BaseItemDto? = null

    init {
        viewModelScope.launch {
            cache.load(cacheKey)?.let { c ->
                seedDaily(c)
                _state.update {
                    if (it.rows.isNotEmpty()) it
                    else it.copy(billboard = c.billboard, rows = c.rows.map { r -> RowUi(r.key, r.title, RowStyle.fromName(r.style), r.items) })
                }
            }
            refresh()
        }
    }

    fun refresh() = launchRefresh {
        // Every library of this kind: one "New in" row
        // each; the billboard, genres and the "All" grid span them all.
        val views = library.views(session).filter {
            if (tab == Tab.Shows) LibraryRepository.isShows(it) || LibraryRepository.isMixed(it)
            else LibraryRepository.isMovies(it) || LibraryRepository.isMixed(it)
        }
        val libraries = views.map { Library(it.id, it.name.orEmpty()) }
        val parent = views.singleOrNull()?.id
        coroutineScope {
            val featured = async { optional(emptyList()) { library.featured(session, kinds, parent) } }
            // Collection data never holds the tab up: rows show without it and group when it arrives.
            val membershipWait = async { ensureMembership() }
            val latest = views.map { v ->
                async {
                    optional(null) { library.latest(session, v.id, kinds = latestKinds(v, tab)) }?.takeIf { it.isNotEmpty() }
                        ?.let { RowUi("latest/${v.id}", "New in ${v.name ?: tab.label}", RowStyle.Poster, it) }
                }
            }
            val genres = optional(emptyList()) { library.genres(session, kinds, parent) }
            val genreList = genres.mapNotNull { g -> g.name?.let { Genre(g.id, it) } }
            val top = genres.sortedByDescending { (it.movieCount ?: 0) + (it.seriesCount ?: 0) + (it.childCount ?: 0) }.take(6)
            val day = com.johnw.emberfin.home.HomeViewModel.today().toEpochDay()
            val genreRows = top.map { g ->
                async {
                    optional(null) { library.daily(session, dailyKey("genre/${g.id}"), day) { library.byGenre(session, g.id, kinds, parent) } }
                        ?.takeIf { it.size >= 3 }?.let { RowUi("genre/${g.id}", g.name.orEmpty(), RowStyle.Poster, it) }
                }
            }
            // A collection shows as one tile (the "All" grid asks the server to do the same).
            membershipWait.await()
            val rawRows = (latest.awaitAll().filterNotNull() + genreRows.awaitAll().filterNotNull()).map { RawRow(it, 1) }
            val pick = Billboard.pick(_state.value.billboard, featured.await())
            nextBillboard = pick.next
            val rows = groupRows(rawRows)
            var resolvedQuery: LibraryQuery? = null
            var preservedCount = 0
            _state.update {
                val old = it.grid.query
                // Keep the viewer's sort and filters; a library choice that no longer exists falls back to all.
                val q = old?.copy(parentId = old.parentId.takeIf { id -> id != null && libraries.size > 1 && libraries.any { l -> l.id == id } } ?: parent)
                    ?: LibraryQuery(parentId = parent, kinds = kinds)
                resolvedQuery = q
                preservedCount = it.grid.items.size
                it.copy(
                    billboard = pick.show, rows = rows, loading = false, error = null,
                    grid = it.grid.copy(query = q, genres = genreList, libraries = libraries),
                )
            }
            saveRows(rows)
            val q = resolvedQuery
            if (q != null && preservedCount > 0) {
                refreshPreservingGrid(q, preservedCount)
            } else {
                reloadGrid()
            }
        }
    }

    override suspend fun onRegrouped(rows: List<RowUi>) {
        _state.update { if (it.loading || it.rows.isEmpty()) it else it.copy(rows = rows) }
        saveRows(rows)
    }

    private suspend fun saveRows(rows: List<RowUi>) =
        cache.save(cacheKey, nextBillboard, rows.map { CachedRow(it.key, it.title.orEmpty(), it.style.name, it.items) })

    /** Genre rows keep the day's order (see [LibraryRepository.daily]); the tab is in the key, as Shows and Movies ask for different kinds. */
    private fun dailyKey(rowKey: String) = "tab/${tab.name}/$rowKey"

    /** Today's genre picks from a screen cached earlier today, so an app restart keeps the order. */
    private fun seedDaily(cached: CachedScreen) {
        val day = com.johnw.emberfin.home.HomeViewModel.today()
        if (!DailyPicks.savedOn(day, cached.savedAt)) return
        cached.rows.filter { it.key.startsWith("genre/") }.forEach {
            library.seedDaily(session.account.key, dailyKey(it.key), day.toEpochDay(), it.items.map { item -> item.id })
        }
    }

    override fun onDeleted(id: UUID) = _state.update { st ->
        val rows = st.rows.withoutTitle(id)
        st.copy(rows = rows, billboard = Billboard.afterDelete(st.billboard, id, rows), grid = GridPaging.without(st.grid, id))
    }

    override fun onError(e: Exception) {
        // A failed page clears the grid's loading flag too, or loadMore() would skip forever;
        // the next time focus nears the end it tries again.
        _state.update {
            it.copy(
                loading = false, error = if (it.rows.isEmpty()) com.johnw.emberfin.home.loadError(tab.label, e) else null,
                grid = GridPaging.failed(it.grid),
            )
        }
    }

    fun setSort(sort: LibrarySort) = updateQuery { it.copy(sort = sort) }
    fun setUnwatched(on: Boolean) = updateQuery { it.copy(unwatchedOnly = on) }
    fun setGenre(genre: Genre?) = updateQuery { it.copy(genreId = genre?.id) }
    /** Null = every library of this kind. */
    fun setLibrary(library: Library?) = updateQuery { it.copy(parentId = library?.id) }

    private fun updateQuery(change: (LibraryQuery) -> LibraryQuery) {
        val q = _state.value.grid.query ?: return
        _state.update { it.copy(grid = it.grid.copy(query = change(q), items = emptyList(), total = 0)) }
        reloadGrid()
    }

    private fun reloadGrid() {
        pageJob?.cancel()
        // A page cancelled mid-load never clears its loading flag: clear it here, or loadMore()
        // would skip forever and the grid stay empty (two refreshes in a row did that).
        _state.update { it.copy(grid = it.grid.copy(items = emptyList(), total = 0, loading = false)) }
        loadMore()
    }

    /** Refreshes the already-loaded grid pages in place without wiping scroll position or focus. */
    private fun refreshPreservingGrid(q: LibraryQuery, loadedCount: Int) {
        pageJob?.cancel()
        val pageCount = ((loadedCount - 1) / PAGE + 1).coerceAtLeast(1)
        _state.update { it.copy(grid = it.grid.copy(loading = true)) }
        pageJob = launchSafely {
            val pages = coroutineScope {
                (0 until pageCount).map { pageIndex ->
                    async { library.page(session, q, start = pageIndex * PAGE, limit = PAGE) }
                }.awaitAll()
            }
            val merged = pages.flatMap { it.items }.distinctBy { it.id }
            val total = pages.firstOrNull()?.total ?: merged.size
            _state.update { st ->
                if (st.grid.query != q) st
                else st.copy(grid = st.grid.copy(items = merged, total = total, loading = false))
            }
        }
    }

    /** Next page of the "All" grid (no-op while one is loading or when everything is in). */
    fun loadMore() {
        val g = _state.value.grid
        if (!GridPaging.shouldLoad(g)) return
        val q = g.query ?: return
        _state.update { it.copy(grid = it.grid.copy(loading = true)) }
        pageJob = launchSafely {
            val page = library.page(session, q, start = g.items.size, limit = PAGE)
            _state.update { st ->
                if (st.grid.query != q) st
                else st.copy(grid = GridPaging.append(st.grid, page))
            }
        }
    }

    companion object {
        const val PAGE = 70
        const val COLUMNS = 7
    }
}

@Composable
fun LibraryTabScreen(vm: LibraryTabViewModel, actions: BrowseActions) {
    val state by vm.state.collectAsStateWithLifecycle()
    val grid = state.grid
    val gridRows = remember(grid.items) {
        grid.items.chunked(LibraryTabViewModel.COLUMNS).mapIndexed { i, chunk -> RowUi("grid/$i", null, RowStyle.Poster, chunk) }
    }
    BrowseLayout(
        api = vm.session.api,
        billboard = state.billboard,
        rows = state.rows,
        focus = vm.focus,
        actions = actions,
        details = vm::details,
        inMyList = vm::inMyList,
        emptyText = state.error,
        gridHeader = { GridHeader(vm, state) },
        gridRows = gridRows,
        onNearGridEnd = vm::loadMore,
        trailerUrl = vm::trailerUrl,
    )
}

@Composable
private fun GridHeader(vm: LibraryTabViewModel, state: LibraryTabState) {
    val q = state.grid.query ?: return
    var dialog by remember { mutableStateOf<String?>(null) }
    Row(
        Modifier.fillMaxWidth().padding(start = Dimens.ScreenPadding, top = 18.dp, bottom = 4.dp).stopHorizontalExit(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("All ${state.title}", style = EmberfinType.title, color = Emberfin.colors.onBackground)
        val count = state.grid.total
        if (count > 0) Text("$count", style = EmberfinType.meta, color = Emberfin.colors.faint)
        Spacer(Modifier.width(12.dp))
        ActionButton("Sort: ${q.sort.label}", onClick = { dialog = "sort" })
        ActionButton(if (q.unwatchedOnly) "Unwatched" else "All titles", onClick = { vm.setUnwatched(!q.unwatchedOnly) })
        val genreName = state.grid.genres.firstOrNull { it.id == q.genreId }?.name ?: "All genres"
        ActionButton(genreName, onClick = { dialog = "genre" })
        val libraries = state.grid.libraries
        if (libraries.size >= 2) {
            val libraryName = libraries.firstOrNull { it.id == q.parentId }?.name ?: "All"
            ActionButton("Library: $libraryName", onClick = { dialog = "library" })
        }
    }
    when (dialog) {
        "sort" -> ChoiceDialog(
            title = "Sort by",
            options = LibrarySort.entries.map { it.label },
            selected = q.sort.ordinal,
            onPick = { vm.setSort(LibrarySort.entries[it]); dialog = null },
            onDismiss = { dialog = null },
        )
        "genre" -> {
            val genres = state.grid.genres
            ChoiceDialog(
                title = "Genre",
                options = listOf("All genres") + genres.map { it.name },
                selected = genres.indexOfFirst { it.id == q.genreId } + 1,
                onPick = { vm.setGenre(if (it == 0) null else genres[it - 1]); dialog = null },
                onDismiss = { dialog = null },
            )
        }
        "library" -> {
            val libraries = state.grid.libraries
            ChoiceDialog(
                title = "Library",
                options = listOf("All") + libraries.map { it.name },
                selected = libraries.indexOfFirst { it.id == q.parentId } + 1,
                onPick = { vm.setLibrary(if (it == 0) null else libraries[it - 1]); dialog = null },
                onDismiss = { dialog = null },
            )
        }
    }
}
