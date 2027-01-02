package com.johnw.emberfin.library

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.delay
import androidx.compose.ui.focus.onFocusChanged
import com.johnw.emberfin.browse.stopHorizontalExit
import com.johnw.emberfin.browse.RowsFocusWatch
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.johnw.emberfin.browse.BrowseViewModel
import com.johnw.emberfin.browse.ItemMenuHost
import com.johnw.emberfin.browse.LocalAutoFocus
import com.johnw.emberfin.browse.RefreshOnUserData
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.LibraryQuery
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.LibrarySort
import com.johnw.emberfin.data.loadAllPages
import com.johnw.emberfin.data.without
import com.johnw.emberfin.nav.AppNavigator
import com.johnw.emberfin.nav.FolderRoute
import com.johnw.emberfin.ui.Art
import com.johnw.emberfin.ui.Dimens
import com.johnw.emberfin.ui.ItemFormat
import com.johnw.emberfin.ui.LandscapeTile
import com.johnw.emberfin.ui.LocalSpoilerGuard
import com.johnw.emberfin.ui.PosterTile
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinType
import com.johnw.emberfin.data.UserDataVersion
import com.johnw.emberfin.shell.LibraryViews
import com.johnw.emberfin.shell.isFolderKind
import com.johnw.emberfin.shell.openInfo
import com.johnw.emberfin.shell.openItem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

enum class GridKind(val title: String) { MyList("My List"), HomeVideos("Home Videos"), MusicVideos("Music Videos"), Folders("Folders") }

data class SimpleGridState(val items: List<BaseItemDto> = emptyList(), val loading: Boolean = true, val error: String? = null)

/**
 * My List (favourites, posters), Home Videos or Music Videos (every such library, newest first,
 * 16:9 stills), or what's inside a folder: [folder], or the Folders tab itself when null.
 */
class GridViewModel(
    library: LibraryRepository,
    session: ActiveSession,
    versions: UserDataVersion,
    val kind: GridKind,
    private val folder: FolderRoute? = null,
) : BrowseViewModel(library, session, versions) {
    private val _state = MutableStateFlow(SimpleGridState())
    val state: StateFlow<SimpleGridState> = _state.asStateFlow()
    val title: String = folder?.title ?: kind.title
    var lastFocused = 0

    init { refresh() }

    fun refresh() = launchRefresh {
        // On a first load the pages show as they arrive; a refresh keeps the full list on screen until it's done.
        val firstLoad = _state.value.items.isEmpty()
        val showSoFar: (List<BaseItemDto>) -> Unit = { if (firstLoad && it.isNotEmpty()) _state.value = SimpleGridState(it, loading = true) }
        val items = when (kind) {
            GridKind.MyList -> loadAllPages(onPage = showSoFar) { start, limit -> library.favoritesPage(session, start, limit) }
            GridKind.HomeVideos -> videos(LibraryRepository.HomeVideoKinds, showSoFar, LibraryRepository::isHomeVideos)
            GridKind.MusicVideos -> videos(listOf(BaseItemKind.MUSIC_VIDEO, BaseItemKind.VIDEO), showSoFar, LibraryViews::isMusicVideos)
            GridKind.Folders -> {
                // The tab itself lists the server's Folders view, which holds the libraries.
                val id = folder?.let { UUID.fromString(it.id) } ?: library.views(session).firstOrNull(LibraryRepository::isFolders)?.id
                if (id == null) emptyList()
                else loadAllPages(onPage = { showSoFar(it.filter(LibraryRepository::showsInFolder)) }) { start, limit ->
                    library.folderPage(session, id, start, limit)
                }.filter(LibraryRepository::showsInFolder)
            }
        }
        _state.value = SimpleGridState(items, loading = false)
    }

    /** Everything in the libraries that match [isKind], newest first. */
    private suspend fun videos(
        kinds: List<BaseItemKind>,
        showSoFar: (List<BaseItemDto>) -> Unit,
        isKind: (BaseItemDto) -> Boolean,
    ): List<BaseItemDto> = coroutineScope {
        val views = library.views(session).filter(isKind)
        views.map { view ->
            async {
                val q = LibraryQuery(parentId = view.id, kinds = kinds, sort = LibrarySort.Released)
                // Several libraries are merged by date, so theirs show once all are in.
                loadAllPages(onPage = if (views.size == 1) showSoFar else ({ })) { start, limit -> library.page(session, q, start, limit) }
            }
        }.awaitAll().let(::newestFirst)
    }

    override fun onDeleted(id: UUID) = _state.update { it.copy(items = it.items.without(id)) }

    override fun onError(e: Exception) {
        _state.update { it.copy(loading = false, error = com.johnw.emberfin.home.loadError(title.ifEmpty { "this folder" }, e)) }
    }
}

/** Home videos from several libraries in one list: newest first, undated ones last. Pure, so it's unit-tested. */
internal fun newestFirst(libraries: List<List<BaseItemDto>>): List<BaseItemDto> =
    libraries.flatten().distinctBy { it.id }.sortedWith(compareByDescending(nullsFirst()) { it.premiereDate })

/** A folder opened from the Folders tab (or from another folder): the same grid on its own screen. */
@Composable
fun FolderScreen(
    route: FolderRoute,
    nav: AppNavigator,
    vm: GridViewModel = koinViewModel(key = "folder/${route.id}") { parametersOf(GridKind.Folders, route) },
) {
    BackHandler { nav.back() }
    RefreshOnUserData(vm.loaded, vm::refresh)
    Box(Modifier.fillMaxSize().background(Emberfin.colors.background)) {
        ItemMenuHost(vm.session, onInfo = { openInfo(nav, it) }, onChanged = { vm.refresh() }, loaded = { vm.loaded }) {
            GridScreen(vm, onOpen = { openItem(nav, it) }, onPlay = { openItem(nav, it) }, top = 36.dp)
        }
    }
}

/** Under the nav bar, and low enough for two whole poster rows with their titles above the TV-safe edge. */
internal val GridTop = 76.dp
internal val GridContentTop = 10.dp
internal val PosterRowGap = 16.dp

/** [top]: room above the title (the tabs leave space for the nav bar). */
@Composable
fun GridScreen(vm: GridViewModel, onOpen: (BaseItemDto) -> Unit, onPlay: (BaseItemDto) -> Unit, top: Dp = GridTop) {
    val state by vm.state.collectAsStateWithLifecycle()
    val spoilers = LocalSpoilerGuard.current
    GridContent(
        kind = vm.kind, title = vm.title, state = state, lastFocused = vm.lastFocused, onFocused = { vm.lastFocused = it },
        art = { item, landscape -> if (landscape) spoilers.landscape(vm.session.api, item) else spoilers.poster(vm.session.api, item) },
        inMyList = vm::inMyList, onOpen = onOpen, onPlay = onPlay, top = top,
    )
}

/** The grid itself, without a ViewModel or server (so the D-pad tests can show it). */
@Composable
internal fun GridContent(
    kind: GridKind,
    title: String,
    state: SimpleGridState,
    lastFocused: Int,
    onFocused: (Int) -> Unit,
    art: (item: BaseItemDto, landscape: Boolean) -> Art?,
    inMyList: (BaseItemDto) -> Boolean,
    onOpen: (BaseItemDto) -> Unit,
    onPlay: (BaseItemDto) -> Unit,
    top: Dp = GridTop,
) {
    val landscape = kind == GridKind.HomeVideos || kind == GridKind.MusicVideos
    val restore = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    val autoFocus = LocalAutoFocus.current
    LaunchedEffect(state.items.isNotEmpty()) {
        if (state.items.isNotEmpty() && autoFocus()) runCatching { restore.requestFocus() }
    }
    // The focused tile left the list (removed from My List): the one that took its place gets the
    // focus, instead of the nav.
    val gridFocus = remember { RowsFocusWatch() }
    val focusedId = remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.items) {
        if (state.items.isEmpty() || gridFocus.focused || !gridFocus.lostRecently()) return@LaunchedEffect
        if (state.items.any { it.id.toString() == focusedId.value }) return@LaunchedEffect
        delay(48)
        runCatching { restore.requestFocus() }
    }
    Column(Modifier.fillMaxSize().padding(top = top)) {
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = EmberfinType.title, color = Emberfin.colors.onBackground, modifier = Modifier.padding(horizontal = Dimens.ScreenPadding))
        when {
            state.error != null -> Message(state.error!!)
            !state.loading && state.items.isEmpty() -> Message(
                when (kind) {
                    GridKind.MyList -> "Nothing in My List yet. Add titles with the + My List button."
                    GridKind.HomeVideos -> "No home videos yet."
                    GridKind.MusicVideos -> "No music videos yet."
                    GridKind.Folders -> "Nothing to watch in here."
                },
            )
        }
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(if (landscape) 4 else 7),
            contentPadding = PaddingValues(start = Dimens.ScreenPadding, end = Dimens.ScreenPadding, top = GridContentTop, bottom = 60.dp),
            horizontalArrangement = Arrangement.spacedBy(Dimens.TileGap),
            verticalArrangement = Arrangement.spacedBy(if (landscape) 14.dp else PosterRowGap),
            modifier = Modifier.fillMaxSize().onFocusChanged { gridFocus.update(it.hasFocus) }.stopHorizontalExit(),
        ) {
            itemsIndexed(state.items, key = { _, it -> it.id.toString() }) { i, item ->
                val m = if (i == lastFocused.coerceAtMost(state.items.lastIndex)) Modifier.focusRequester(restore) else Modifier
                if (landscape) {
                    LandscapeTile(
                        art = art(item, true), title = item.name.orEmpty(),
                        subtitle = ItemFormat.resumeLine(item) ?: item.premiereDate?.toLocalDate()?.toString(), progress = ItemFormat.progress(item),
                        played = ItemFormat.played(item), onLongClick = com.johnw.emberfin.browse.itemMenuAction(item, inMyList),
                        onClick = { onPlay(item) }, onFocus = { onFocused(i); focusedId.value = item.id.toString() }, modifier = m,
                    )
                } else {
                    PosterTile(
                        art = art(item, false), title = ItemFormat.title(item),
                        progress = ItemFormat.progress(item), played = ItemFormat.played(item), showCaption = true,
                        // A folder can't be watched or shown in My List, so it has no menu.
                        onLongClick = if (isFolderKind(item.type)) null else com.johnw.emberfin.browse.itemMenuAction(item, inMyList),
                        onClick = { onOpen(item) }, onFocus = { onFocused(i); focusedId.value = item.id.toString() }, modifier = m,
                    )
                }
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Box(Modifier.padding(start = Dimens.ScreenPadding, top = 16.dp)) {
        Text(text, style = EmberfinType.body, color = Emberfin.colors.muted)
    }
}
