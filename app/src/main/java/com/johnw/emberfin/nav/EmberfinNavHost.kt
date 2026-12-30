package com.johnw.emberfin.nav

import androidx.navigation.NavOptionsBuilder
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.johnw.emberfin.browse.PreviewPlayer
import com.johnw.emberfin.data.SessionManager
import com.johnw.emberfin.details.DetailsScreen
import com.johnw.emberfin.details.PersonScreen
import com.johnw.emberfin.details.ThemeMusic
import com.johnw.emberfin.diagnostics.DiagnosticsScreen
import com.johnw.emberfin.home.HomeRowsScreen
import com.johnw.emberfin.library.FolderScreen
import com.johnw.emberfin.player.PlayerArgs
import com.johnw.emberfin.player.PlayerScreen
import com.johnw.emberfin.profiles.AddProfileScreen
import com.johnw.emberfin.profiles.ProfilesScreen
import com.johnw.emberfin.profiles.rememberLocalNetworkRequest
import com.johnw.emberfin.shell.MainScreen
import com.johnw.emberfin.search.DeepLink
import com.johnw.emberfin.search.SearchScreen
import com.johnw.emberfin.settings.LicensesScreen
import com.johnw.emberfin.settings.SettingsScreen
import com.johnw.emberfin.settings.SettingsStore
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.LocalSpoilerGuard
import com.johnw.emberfin.ui.SpoilerGuard
import com.johnw.emberfin.ui.Wordmark
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import androidx.navigation.NavDestination.Companion.hasRoute
import com.johnw.emberfin.remote.RemoteControl
import org.jellyfin.sdk.model.api.PlayCommand

/** What screens can ask the app to do. Kept small so screens don't know about routes. */
class AppNavigator(
    private val nav: NavHostController,
    private val preview: PreviewPlayer? = null,
    private val themeMusic: ThemeMusic? = null,
) {
    fun details(itemId: String) = nav.navigate(DetailsRoute(itemId))
    fun person(personId: String) = nav.navigate(PersonRoute(personId))
    fun folder(id: String, title: String) = nav.navigate(FolderRoute(id, title))
    fun play(
        itemId: String,
        startMs: Long = PlayerArgs.RESUME,
        queue: List<String> = emptyList(),
        shuffle: Boolean = false,
        mediaSourceId: String? = null,
    ) {
        // One decoder/audio focus at a time: the billboard's trailer and theme music stop before the player opens.
        preview?.release()
        themeMusic?.stopNow()
        nav.navigate(PlayerRoute(itemId, startMs, queue, shuffle = shuffle, mediaSourceId = mediaSourceId))
    }
    fun search() = nav.navigate(SearchRoute) { launchSingleTop = true }
    fun settings() = nav.navigate(SettingsRoute) { launchSingleTop = true }
    fun homeRows() = nav.navigate(HomeRowsRoute) { launchSingleTop = true }
    fun licenses() = nav.navigate(LicensesRoute) { launchSingleTop = true }
    fun diagnostics() = nav.navigate(DiagnosticsRoute) { launchSingleTop = true }
    /** After signing a profile out: the picker, with nothing underneath. */
    fun profilesFresh() = nav.navigate(ProfilesRoute) { popUpTo(0) { inclusive = true } }
    /** No profiles left (or the last one expired): the sign-in flow as on first run. */
    fun signInFresh(expiredUser: String? = null) =
        nav.navigate(AddProfileRoute(firstRun = true, expiredUser = expiredUser)) { popUpTo(0) { inclusive = true } }
    // Main stays underneath, so Back returns to it; picking a profile rebuilds Main from scratch.
    fun profiles() = nav.navigate(ProfilesRoute) { launchSingleTop = true }
    fun addProfile() = nav.navigate(AddProfileRoute())
    fun main() = nav.navigate(MainRoute) { popUpTo(0) { inclusive = true } }
    /** Pops one screen, but never the last one (a quick double Back must not empty the stack). */
    fun back() {
        if (nav.previousBackStackEntry != null) nav.popBackStack()
    }
}

@Composable
fun EmberfinNavHost(
    nav: NavHostController,
    debugPlay: Flow<PlayerRoute>,
    deepLinks: Flow<DeepLink> = emptyFlow(),
) {
    val sessions: SessionManager = koinInject()
    val preview: PreviewPlayer = koinInject()
    val themeMusic: ThemeMusic = koinInject()
    val app = remember(nav, preview, themeMusic) { AppNavigator(nav, preview, themeMusic) }

    // The server stopped accepting this profile's sign-in (token revoked or expired): sign in again.
    LaunchedEffect(Unit) {
        sessions.expired.collect { account ->
            sessions.clearExpired()
            val others = sessions.accounts.first().isNotEmpty()
            if (others) app.profilesFresh() else app.signInFresh(account.userName)
        }
    }

    // "Play on <this Streamer>" from another Jellyfin client.
    val remote: RemoteControl = koinInject()
    LaunchedEffect(Unit) {
        remote.play.collect { request ->
            if (sessions.current.value == null) return@collect // Profile picker or sign-in on screen.
            val ids = request.itemIds.orEmpty().map { it.toString() }
            if (ids.isEmpty()) return@collect
            val onPlayer = nav.currentBackStackEntry?.destination?.hasRoute<PlayerRoute>() == true
            val queueing = request.playCommand == PlayCommand.PLAY_NEXT || request.playCommand == PlayCommand.PLAY_LAST
            if (queueing && onPlayer) {
                remote.forward(request)
                return@collect
            }
            val start = (request.startIndex ?: 0).coerceIn(0, ids.lastIndex)
            val route = PlayerRoute(
                itemId = ids[start],
                // The sender says where to start (0 = from the beginning); no position = resume.
                startMs = request.startPositionTicks?.let { it / 10_000 } ?: -1,
                queue = if (ids.size > 1) ids else emptyList(),
                audio = request.audioStreamIndex ?: PlayerRoute.NO_INDEX,
                subtitle = request.subtitleStreamIndex ?: PlayerRoute.NO_INDEX,
            )
            preview.release()
            themeMusic.stopNow()
            nav.navigate(route) { if (onPlayer) popUpTo<PlayerRoute> { inclusive = true } }
        }
    }

    // Debug builds: `am start --es play_item_id …` plays an item once a profile is active.
    LaunchedEffect(Unit) {
        debugPlay.collect { route ->
            sessions.current.first { it != null }
            nav.currentBackStackEntryFlow.first { entry ->
                !entry.destination.hasRoute<StartRoute>() &&
                    !entry.destination.hasRoute<ProfilesRoute>() &&
                    !entry.destination.hasRoute<AddProfileRoute>()
            }
            preview.release()
            themeMusic.stopNow()
            val onPlayer = nav.currentBackStackEntry?.destination?.hasRoute<PlayerRoute>() == true
            nav.navigate(route) { if (onPlayer) popUpTo<PlayerRoute> { inclusive = true } }
        }
    }

    // Google TV search and "Continue watching": open the title's page, the search screen or the player, once a profile is active
    // (after the picker, when there are several profiles).
    LaunchedEffect(Unit) {
        deepLinks.collect { link ->
            sessions.current.first { it != null }
            nav.currentBackStackEntryFlow.first { entry ->
                !entry.destination.hasRoute<StartRoute>() &&
                    !entry.destination.hasRoute<ProfilesRoute>() &&
                    !entry.destination.hasRoute<AddProfileRoute>()
            }
            preview.release()
            // Whatever opens replaces the player: it stops now, and Back mustn't start it again.
            val onPlayer = nav.currentBackStackEntry?.destination?.hasRoute<PlayerRoute>() == true
            val replacePlayer: NavOptionsBuilder.() -> Unit = { if (onPlayer) popUpTo<PlayerRoute> { inclusive = true } }
            when (link) {
                is DeepLink.Details -> nav.navigate(DetailsRoute(link.itemId), replacePlayer)
                is DeepLink.Search -> nav.navigate(VoiceSearchRoute(link.query), replacePlayer)
                is DeepLink.Play -> {
                    themeMusic.stopNow()
                    nav.navigate(PlayerRoute(link.itemId, PlayerArgs.RESUME), replacePlayer)
                }
            }
        }
    }

    CompositionLocalProvider(LocalSpoilerGuard provides rememberSpoilerGuard(sessions)) {
    NavHost(
        navController = nav,
        startDestination = StartRoute,
        modifier = Modifier.fillMaxSize().background(Color(0xFF0E0F11)),
        enterTransition = { fadeIn(tween(220)) },
        exitTransition = { fadeOut(tween(160)) },
        popEnterTransition = { fadeIn(tween(220)) },
        popExitTransition = { fadeOut(tween(160)) },
    ) {
        composable<StartRoute> {
            Splash()
            val scope = rememberCoroutineScope()
            val open = {
                scope.launch {
                    val accounts = sessions.restore()
                    when {
                        accounts.isEmpty() -> nav.navigate(AddProfileRoute(firstRun = true)) { popUpTo(0) { inclusive = true } }
                        sessions.current.value != null -> app.main()
                        else -> nav.navigate(ProfilesRoute) { popUpTo(0) { inclusive = true } }
                    }
                }
                Unit
            }
            // Once per launch, before a saved profile's server is contacted. With no profile yet, "Add a profile" asks.
            val askThenOpen = rememberLocalNetworkRequest(onAnswer = open)
            LaunchedEffect(Unit) { if (sessions.accounts.first().isEmpty()) open() else askThenOpen() }
        }
        composable<ProfilesRoute> { ProfilesScreen(onOpen = app::main, onAdd = app::addProfile) }
        composable<AddProfileRoute> { entry ->
            val r = entry.toRoute<AddProfileRoute>()
            AddProfileScreen(firstRun = r.firstRun, expiredUser = r.expiredUser, onDone = app::main, onBack = { if (!r.firstRun) app.back() })
        }
        composable<MainRoute> { MainScreen(app) }
        composable<DetailsRoute> { entry -> DetailsScreen(entry.toRoute<DetailsRoute>().itemId, app) }
        composable<PersonRoute> { entry -> PersonScreen(entry.toRoute<PersonRoute>().personId, app) }
        composable<FolderRoute> { entry -> FolderScreen(entry.toRoute<FolderRoute>(), app) }
        composable<PlayerRoute>(
            enterTransition = { fadeIn(tween(120)) },
            exitTransition = { fadeOut(tween(120)) },
        ) { entry ->
            val r = entry.toRoute<PlayerRoute>()
            // The player may report "exit" more than once (Back, then ON_STOP or end of media):
            // only pop while this entry is still on top, or Main gets popped too.
            val onTop = { nav.currentBackStackEntry?.id == entry.id }
            PlayerScreen(
                PlayerArgs(
                    itemId = r.itemId,
                    startPositionMs = r.startMs,
                    queue = r.queue,
                    audioIndex = r.audio.takeIf { it != PlayerRoute.NO_INDEX },
                    subtitleIndex = r.subtitle.takeIf { it != PlayerRoute.NO_INDEX },
                    mediaSourceId = r.mediaSourceId,
                    shuffle = r.shuffle,
                ),
                onExit = { if (onTop()) nav.popBackStack() },
                // Post-play "More like this": the title's page replaces the player.
                onOpen = { id -> if (onTop()) nav.navigate(DetailsRoute(id)) { popUpTo<PlayerRoute> { inclusive = true } } },
            )
        }
        composable<SearchRoute> { SearchScreen(app) }
        composable<VoiceSearchRoute> { entry -> SearchScreen(app, initialQuery = entry.toRoute<VoiceSearchRoute>().query) }
        composable<SettingsRoute> { SettingsScreen(app) }
        composable<HomeRowsRoute> { HomeRowsScreen(app) }
        composable<LicensesRoute> { LicensesScreen(app) }
        composable<DiagnosticsRoute> { DiagnosticsScreen(app) }
    }
    }
}

/** The active profile's spoiler-free mode, following the setting and the profile. */
@Composable
private fun rememberSpoilerGuard(sessions: SessionManager): SpoilerGuard {
    val settings: SettingsStore = koinInject()
    val session by sessions.current.collectAsState()
    val profile = session?.account?.key ?: return SpoilerGuard()
    // Keyed, so one profile's choice never shows for a moment on another's screens.
    return key(profile) {
        val on by remember { settings.settings(profile).map { it.spoilerFree } }.collectAsState(settings.snapshot(profile).spoilerFree)
        SpoilerGuard(on)
    }
}

@Composable
private fun Splash() {
    Box(Modifier.fillMaxSize().background(Emberfin.colors.background), contentAlignment = Alignment.Center) {
        Wordmark(size = 44)
    }
}
