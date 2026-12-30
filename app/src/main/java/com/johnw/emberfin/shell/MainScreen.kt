package com.johnw.emberfin.shell

import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.johnw.emberfin.data.ApiHealth
import com.johnw.emberfin.data.ConnectionProblem
import com.johnw.emberfin.profiles.rememberLocalNetworkFix
import com.johnw.emberfin.ui.ActionButton
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinType
import org.koin.compose.koinInject
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.johnw.emberfin.browse.BrowseActions
import com.johnw.emberfin.browse.LocalAutoFocus
import com.johnw.emberfin.browse.RefreshOnUserData
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.ImageUrls
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.UserDataVersion
import com.johnw.emberfin.data.runCatchingCancellable
import com.johnw.emberfin.home.HomeScreen
import com.johnw.emberfin.home.HomeViewModel
import com.johnw.emberfin.library.GridKind
import com.johnw.emberfin.library.GridScreen
import com.johnw.emberfin.library.GridViewModel
import com.johnw.emberfin.library.LibraryTabScreen
import com.johnw.emberfin.library.LibraryTabViewModel
import com.johnw.emberfin.nav.AppNavigator
import com.johnw.emberfin.ui.Art
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import com.johnw.emberfin.data.SessionManager
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.CollectionType
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/** Which tabs the libraries call for. */
internal object LibraryViews {
    fun isMusicVideos(view: BaseItemDto): Boolean = view.collectionType == CollectionType.MUSICVIDEOS

    fun tabsFor(views: List<BaseItemDto>): List<Tab> = buildList {
        add(Tab.Home)
        if (views.any { LibraryRepository.isShows(it) || LibraryRepository.isMixed(it) }) add(Tab.Shows)
        if (views.any { LibraryRepository.isMovies(it) || LibraryRepository.isMixed(it) }) add(Tab.Movies)
        add(Tab.MyList)
        if (views.any(LibraryRepository::isHomeVideos)) add(Tab.HomeVideos)
        if (views.any(::isMusicVideos)) add(Tab.MusicVideos)
        if (views.any(LibraryRepository::isFolders)) add(Tab.Folders)
    }

    /** Kids profiles don't get these tabs. */
    fun forKids(tabs: List<Tab>): List<Tab> = tabs - Tab.HomeVideos - Tab.MusicVideos - Tab.Folders
}

/** Which tabs exist depends on the libraries the profile can see. */
class MainViewModel(private val library: LibraryRepository, val session: ActiveSession, sessions: SessionManager) : ViewModel() {
    private val _tabs = MutableStateFlow(listOf(Tab.Home, Tab.Shows, Tab.Movies, Tab.MyList))
    /** Kids profiles get a simpler shell: no Home Videos / Music Videos / Folders tabs and no Settings. */
    val kids: StateFlow<Boolean> = sessions.lock(session.account).map { it.kids }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val tabs: StateFlow<List<Tab>> = combine(_tabs, kids) { t, k -> if (k) LibraryViews.forKids(t) else t }
        .stateIn(viewModelScope, SharingStarted.Eagerly, _tabs.value)

    val profileName: String = session.account.userName.ifBlank { "Profile" }
    val profileArt: Art? = ImageUrls.user(session.api, session.userId, session.account.imageTag)?.let { Art(it.url) }

    @Volatile private var viewsLoaded = false
    private var viewsJob: Job? = null

    init {
        refreshViews()
    }

    fun refreshViews(force: Boolean = false) {
        if (viewsLoaded && !force) return
        if (viewsJob?.isActive == true) return
        viewsJob = viewModelScope.launch {
            val views = runCatchingCancellable { library.views(session) }.getOrNull() ?: return@launch
            viewsLoaded = true
            _tabs.value = LibraryViews.tabsFor(views)
        }
    }
}

/**
 * The signed-in shell: top nav over the current tab. Each tab keeps its ViewModel, scroll and
 * focus while you move between tabs. Back from content goes to the nav; Back on another tab
 * goes Home; Back on Home's nav leaves the app.
 */
@Composable
fun MainScreen(nav: AppNavigator, vm: MainViewModel = koinViewModel()) {
    val tabs by vm.tabs.collectAsStateWithLifecycle()
    val kids by vm.kids.collectAsStateWithLifecycle()
    var current by rememberSaveable { mutableStateOf(Tab.Home) }
    // Kids mode turned on while on a tab it hides.
    LaunchedEffect(tabs) { if (current !in tabs) current = Tab.Home }
    val navFocused = remember { mutableStateOf(false) }
    // No key pressed since this screen appeared: the nav only has the focus because nothing else
    // had loaded yet, so what loads may take it.
    val untouched = remember { mutableStateOf(true) }
    val autoFocus = remember { { !navFocused.value || untouched.value } }
    val navRequester = remember { FocusRequester() }
    val holder = rememberSaveableStateHolder()
    val activity = LocalActivity.current
    val health: ApiHealth = koinInject()
    val unreachable by health.unreachable.collectAsStateWithLifecycle()
    // Bumped to make the visible tab reload (Retry, the server coming back, a change from the
    // tile menu). Changes to watched state, resume points or My List (here, in the player or on
    // another client) reload a tab through RefreshOnUserData instead.
    // Saved like what [ReloadOn] has seen, or after another screen it would count up from 0 again.
    val reload = rememberSaveable { mutableIntStateOf(0) }
    val bumpReload = remember { { vm.refreshViews(); reload.intValue += 1 } }
    LaunchedEffect(unreachable) {
        if (unreachable) {
            // Keep trying quietly; any answer from the server clears the banner.
            while (true) {
                delay(RETRY_MS)
                bumpReload()
            }
        }
    }
    var wasUnreachable by remember { mutableStateOf(false) }
    LaunchedEffect(unreachable) {
        if (wasUnreachable && !unreachable) {
            vm.refreshViews(force = true)
            reload.intValue += 1
        }
        wasUnreachable = unreachable
    }

    BackHandler {
        when {
            !navFocused.value -> runCatching { navRequester.requestFocus() }
            current != Tab.Home -> current = Tab.Home
            else -> activity?.finish()
        }
    }

    val actions = remember(nav) {
        BrowseActions(
            open = { item -> openItem(nav, item) },
            play = { item -> playItem(nav, item) },
            toggleList = {},
            info = { item -> openInfo(nav, item) },
        )
    }

    val contentFocused = remember { mutableStateOf(false) }
    // A quick fade-in when switching tabs (the first tab just appears).
    val tabAlpha = remember { Animatable(1f) }
    var shownTab by remember { mutableStateOf(current) }
    LaunchedEffect(current) {
        if (current != shownTab) {
            shownTab = current
            tabAlpha.snapTo(0f)
            tabAlpha.animateTo(1f, tween(260))
        }
    }
    val loadedRef = remember { LoadedRef() }
    Box(Modifier.fillMaxSize().onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) untouched.value = false; false }) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = tabAlpha.value }.onFocusChanged { contentFocused.value = it.hasFocus }) {
        CompositionLocalProvider(LocalAutoFocus provides autoFocus) {
        com.johnw.emberfin.browse.ItemMenuHost(vm.session, onInfo = actions.info, onChanged = bumpReload, loaded = { loadedRef.current }) {
        holder.SaveableStateProvider(current.name) {
            when (current) {
                Tab.Home -> {
                    val home: HomeViewModel = koinViewModel(key = "home")
                    loadedRef.current = home.loaded
                    val homeActions = remember(actions, home) { actions.withList(home::toggleMyList) }
                    RefreshOnUserData(home.loaded, home::refresh)
                    ReloadOn(reload.intValue, home::refresh)
                    HomeScreen(home, homeActions)
                }
                Tab.Shows, Tab.Movies -> {
                    val lib: LibraryTabViewModel = koinViewModel(key = current.name) { parametersOf(current) }
                    loadedRef.current = lib.loaded
                    val libActions = remember(actions, lib) { actions.withList(lib::toggleMyList) }
                    RefreshOnUserData(lib.loaded, lib::refresh)
                    ReloadOn(reload.intValue, lib::refresh)
                    LibraryTabScreen(lib, libActions)
                }
                Tab.MyList, Tab.HomeVideos, Tab.MusicVideos, Tab.Folders -> {
                    val kind = when (current) {
                        Tab.MyList -> GridKind.MyList
                        Tab.HomeVideos -> GridKind.HomeVideos
                        Tab.Folders -> GridKind.Folders
                        else -> GridKind.MusicVideos
                    }
                    val grid: GridViewModel = koinViewModel(key = kind.name) { parametersOf(kind) }
                    loadedRef.current = grid.loaded
                    RefreshOnUserData(grid.loaded, grid::refresh)
                    ReloadOn(reload.intValue, grid::refresh)
                    GridScreen(grid, onOpen = actions.open, onPlay = actions.play)
                }
            }
        }
        }
        }
        }
        TopNav(
            current = current,
            tabs = tabs,
            profileName = vm.profileName,
            profileArt = vm.profileArt,
            onTab = { current = it },
            onSearch = nav::search,
            onProfile = nav::profiles,
            onSettings = nav::settings.takeUnless { kids },
            kids = kids,
            currentTabRequester = navRequester,
            modifier = Modifier.onFocusChanged { navFocused.value = it.hasFocus },
        )
        if (unreachable) {
            val problem by health.lastProblem.collectAsStateWithLifecycle()
            OfflineBanner(vm.session.account.serverName, problem, onRetry = bumpReload, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }
    // Back switched to Home: the highlight goes along, instead of staying on the tab it left.
    LaunchedEffect(current) { if (navFocused.value) runCatching { navRequester.requestFocus() } }
    // Nothing focusable yet (still loading, or an empty tab): park focus on the nav. What loads
    // after that may still take it, unless a key was pressed.
    LaunchedEffect(current) {
        delay(700)
        if (!navFocused.value && !contentFocused.value) runCatching { navRequester.requestFocus() }
    }
}

/** Things that only hold other things: they open as a folder and never reach the player. */
private val FolderKinds = setOf(
    org.jellyfin.sdk.model.api.BaseItemKind.FOLDER,
    org.jellyfin.sdk.model.api.BaseItemKind.COLLECTION_FOLDER,
    org.jellyfin.sdk.model.api.BaseItemKind.USER_VIEW,
    org.jellyfin.sdk.model.api.BaseItemKind.PHOTO_ALBUM,
    org.jellyfin.sdk.model.api.BaseItemKind.AGGREGATE_FOLDER,
    org.jellyfin.sdk.model.api.BaseItemKind.BASE_PLUGIN_FOLDER,
    org.jellyfin.sdk.model.api.BaseItemKind.CHANNEL,
    org.jellyfin.sdk.model.api.BaseItemKind.CHANNEL_FOLDER_ITEM,
    org.jellyfin.sdk.model.api.BaseItemKind.MANUAL_PLAYLISTS_FOLDER,
    org.jellyfin.sdk.model.api.BaseItemKind.PLAYLISTS_FOLDER,
    org.jellyfin.sdk.model.api.BaseItemKind.USER_ROOT_FOLDER,
)

internal fun isFolderKind(kind: org.jellyfin.sdk.model.api.BaseItemKind): Boolean = kind in FolderKinds

/** Things with nothing to play directly: their page (or folder) picks what to play. */
private val ContainerKinds = setOf(
    org.jellyfin.sdk.model.api.BaseItemKind.SERIES,
    org.jellyfin.sdk.model.api.BaseItemKind.SEASON,
    org.jellyfin.sdk.model.api.BaseItemKind.BOX_SET,
    org.jellyfin.sdk.model.api.BaseItemKind.PLAYLIST,
) + FolderKinds

internal fun isContainerKind(kind: org.jellyfin.sdk.model.api.BaseItemKind): Boolean = kind in ContainerKinds

/** Whether clicking an item opens its Details page instead of playing it straight away. */
internal fun opensDetails(kind: org.jellyfin.sdk.model.api.BaseItemKind): Boolean = when (kind) {
    org.jellyfin.sdk.model.api.BaseItemKind.MOVIE,
    org.jellyfin.sdk.model.api.BaseItemKind.SERIES,
    org.jellyfin.sdk.model.api.BaseItemKind.SEASON,
    org.jellyfin.sdk.model.api.BaseItemKind.EPISODE,
    org.jellyfin.sdk.model.api.BaseItemKind.BOX_SET,
    org.jellyfin.sdk.model.api.BaseItemKind.PLAYLIST -> true
    else -> false
}

internal enum class OpenTarget { Details, Folder, Player }

/** Where clicking an item goes. Pure, so it's unit-tested. */
internal fun openTarget(item: BaseItemDto): OpenTarget = when {
    opensDetails(item.type) -> OpenTarget.Details
    // Also any other kind the server calls a folder.
    isFolderKind(item.type) || item.isFolder == true -> OpenTarget.Folder
    else -> OpenTarget.Player
}

/** Where playing an item goes: containers have nothing to play directly, so they open instead. */
internal fun playTarget(item: BaseItemDto): OpenTarget =
    openTarget(item).takeIf { it == OpenTarget.Folder || isContainerKind(item.type) } ?: OpenTarget.Player

/** Movies, series, seasons, episodes and collections open Details, folders open; home videos play straight away. */
fun openItem(nav: AppNavigator, item: BaseItemDto) = go(nav, item, openTarget(item))

/** Where "More info" goes: the item's page, also for what would play straight away. */
internal fun infoTarget(item: BaseItemDto): OpenTarget = openTarget(item).takeIf { it != OpenTarget.Player } ?: OpenTarget.Details

fun openInfo(nav: AppNavigator, item: BaseItemDto) = go(nav, item, infoTarget(item))

private fun playItem(nav: AppNavigator, item: BaseItemDto) = go(nav, item, playTarget(item))

private fun go(nav: AppNavigator, item: BaseItemDto, target: OpenTarget) {
    val id = item.id.toString()
    when (target) {
        OpenTarget.Details -> nav.details(id)
        OpenTarget.Folder -> nav.folder(id, item.name.orEmpty())
        OpenTarget.Player -> nav.play(id)
    }
}

private fun BrowseActions.withList(toggle: (BaseItemDto) -> Unit) = copy(toggleList = toggle)

/** Runs [refresh] once for each new [tick], not again every time its tab is shown. */
@Composable
private fun ReloadOn(tick: Int, refresh: () -> Unit) {
    var seen by rememberSaveable { mutableIntStateOf(tick) }
    LaunchedEffect(tick) {
        if (tick > seen) refresh()
        seen = tick
    }
}

private class LoadedRef {
    var current: UserDataVersion.Loaded? = null
}

/** "Can't reach the server" and why, with a Retry (or "Allow access") button; the rows already on screen (or cached) stay usable. */
@Composable
private fun OfflineBanner(server: String, problem: ConnectionProblem?, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .padding(bottom = 28.dp)
            .background(Color(0xF01B1D22), RoundedCornerShape(10.dp))
            .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(Emberfin.colors.error, CircleShape))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.widthIn(max = 640.dp)) {
            Text("Can't reach $server. Showing what's saved; retrying…", style = EmberfinType.bodyStrong, color = Emberfin.colors.onBackground)
            if (problem != null && problem != ConnectionProblem.UNKNOWN) {
                Text(problem.savedServerMessage, style = EmberfinType.meta, color = Emberfin.colors.muted)
            }
        }
        Spacer(Modifier.width(14.dp))
        if (problem == ConnectionProblem.LOCAL_NETWORK_NOT_ALLOWED) {
            ActionButton("Allow access", onClick = rememberLocalNetworkFix(onAllowed = onRetry))
        } else {
            ActionButton("Retry", onClick = onRetry)
        }
    }
}

private const val RETRY_MS = 15_000L
