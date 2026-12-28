package com.johnw.emberfin.library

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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.johnw.emberfin.browse.BrowseViewModel
import com.johnw.emberfin.browse.LocalAutoFocus
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.LibraryQuery
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.LibrarySort
import com.johnw.emberfin.ui.Dimens
import com.johnw.emberfin.ui.ItemFormat
import com.johnw.emberfin.ui.LandscapeTile
import com.johnw.emberfin.ui.PosterTile
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinType
import com.johnw.emberfin.data.UserDataVersion
import com.johnw.emberfin.shell.LibraryViews
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind

enum class GridKind(val title: String) { MyList("My List"), HomeVideos("Home Videos"), MusicVideos("Music Videos") }

data class SimpleGridState(val items: List<BaseItemDto> = emptyList(), val loading: Boolean = true, val error: String? = null)

/** My List (favourites, posters) or Home Videos (every home-video library, newest first, 16:9 stills). */
class GridViewModel(
    library: LibraryRepository,
    session: ActiveSession,
    versions: UserDataVersion,
    val kind: GridKind,
) : BrowseViewModel(library, session, versions) {
    private val _state = MutableStateFlow(SimpleGridState())
    val state: StateFlow<SimpleGridState> = _state.asStateFlow()
    var lastFocused = 0

    init { refresh() }

    fun refresh() = launchRefresh {
        val items = when (kind) {
            GridKind.MyList -> library.favorites(session, limit = 300)
            GridKind.HomeVideos -> coroutineScope {
                library.views(session).filter(LibraryRepository::isHomeVideos).map { view ->
                    async {
                        library.page(
                            session,
                            LibraryQuery(parentId = view.id, kinds = LibraryRepository.HomeVideoKinds, sort = LibrarySort.Released),
                            start = 0, limit = 500,
                        ).items
                    }
                }.awaitAll().let(::newestFirst)
            }
            GridKind.MusicVideos -> coroutineScope {
                val kinds = listOf(BaseItemKind.MUSIC_VIDEO, BaseItemKind.VIDEO)
                library.views(session).filter(LibraryViews::isMusicVideos).map { view ->
                    async {
                        library.page(
                            session,
                            LibraryQuery(parentId = view.id, kinds = kinds, sort = LibrarySort.Released),
                            start = 0, limit = 500,
                        ).items
                    }
                }.awaitAll().let(::newestFirst)
            }
        }
        _state.value = SimpleGridState(items, loading = false)
    }

    override fun onError(e: Exception) {
        _state.update { it.copy(loading = false, error = com.johnw.emberfin.home.loadError(kind.title, e)) }
    }
}

/** Home videos from several libraries in one list: newest first, undated ones last. Pure, so it's unit-tested. */
internal fun newestFirst(libraries: List<List<BaseItemDto>>): List<BaseItemDto> =
    libraries.flatten().distinctBy { it.id }.sortedWith(compareByDescending(nullsFirst()) { it.premiereDate })

@Composable
fun GridScreen(vm: GridViewModel, onOpen: (BaseItemDto) -> Unit, onPlay: (BaseItemDto) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val landscape = vm.kind == GridKind.HomeVideos || vm.kind == GridKind.MusicVideos
    val restore = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    val autoFocus = LocalAutoFocus.current
    LaunchedEffect(state.items.isNotEmpty()) {
        if (state.items.isNotEmpty() && autoFocus()) runCatching { restore.requestFocus() }
    }
    Column(Modifier.fillMaxSize().padding(top = 86.dp)) {
        Text(vm.kind.title, style = EmberfinType.headline, color = Emberfin.colors.onBackground, modifier = Modifier.padding(start = Dimens.ScreenPadding))
        when {
            state.error != null -> Message(state.error!!)
            !state.loading && state.items.isEmpty() -> Message(
                when (vm.kind) {
                    GridKind.MyList -> "Nothing in My List yet. Add titles with the + My List button."
                    GridKind.HomeVideos -> "No home videos yet."
                    GridKind.MusicVideos -> "No music videos yet."
                },
            )
        }
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(if (landscape) 4 else 7),
            contentPadding = PaddingValues(start = Dimens.ScreenPadding, end = Dimens.ScreenPadding, top = 14.dp, bottom = 60.dp),
            horizontalArrangement = Arrangement.spacedBy(Dimens.TileGap),
            verticalArrangement = Arrangement.spacedBy(if (landscape) 14.dp else 16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(state.items, key = { _, it -> it.id.toString() }) { i, item ->
                val m = if (i == vm.lastFocused.coerceAtMost(state.items.lastIndex)) Modifier.focusRequester(restore) else Modifier
                if (landscape) {
                    LandscapeTile(
                        art = ItemFormat.landscape(vm.session.api, item), title = item.name.orEmpty(),
                        subtitle = ItemFormat.resumeLine(item) ?: item.premiereDate?.toLocalDate()?.toString(), progress = ItemFormat.progress(item),
                        played = ItemFormat.played(item), onLongClick = com.johnw.emberfin.browse.itemMenuAction(item, vm::inMyList),
                        onClick = { onPlay(item) }, onFocus = { vm.lastFocused = i }, modifier = m,
                    )
                } else {
                    PosterTile(
                        art = ItemFormat.poster(vm.session.api, item), title = ItemFormat.title(item),
                        progress = ItemFormat.progress(item), played = ItemFormat.played(item), showCaption = true,
                        onLongClick = com.johnw.emberfin.browse.itemMenuAction(item, vm::inMyList),
                        onClick = { onOpen(item) }, onFocus = { vm.lastFocused = i }, modifier = m,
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
