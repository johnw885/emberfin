package com.johnw.emberfin.player

import androidx.activity.compose.BackHandler
import android.view.KeyEvent as AndroidKey
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.Player
import android.view.SurfaceView
import androidx.compose.foundation.layout.padding
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.viewinterop.AndroidView
import com.johnw.emberfin.playback.PlaybackController
import com.johnw.emberfin.EmberfinApp
import com.johnw.emberfin.playback.SegmentUi
import com.johnw.emberfin.playback.TimingRange
import com.johnw.emberfin.ui.LocalSpoilerGuard
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Which overlay control the D-pad is on. The screen keeps a single Compose focus target and tracks this itself. */
enum class PlayerFocus { SEEK_BAR, EPISODES, CHAPTERS, AUDIO_SUBS, SETTINGS, NEXT_EPISODE, PILL }

/** The overlay's bottom row, left to right: what's drawn and what the D-pad walks through. */
internal fun overlayButtons(state: PlayerUiState): List<PlayerFocus> = buildList {
    if (state.isEpisode) add(PlayerFocus.EPISODES)
    if (state.chapters.isNotEmpty()) add(PlayerFocus.CHAPTERS)
    add(PlayerFocus.AUDIO_SUBS)
    add(PlayerFocus.SETTINGS)
    if (state.nextTitle != null) add(PlayerFocus.NEXT_EPISODE)
}

/** The panels that open from the bottom row; Back returns to their button. (Episodes has its own controller.) */
private enum class PlayerMenu { TRACKS, CHAPTERS, SETTINGS }

/**
 * The player. Entry point for every "play" action:
 * `PlayerScreen(PlayerArgs(itemId, PlayerArgs.RESUME or 0), onExit = { go back })`.
 * It owns its ViewModel (cleared when the screen leaves composition, which sends the final
 * "stopped" report) and exits by itself when the app goes to the background.
 */
@Composable
fun PlayerScreen(args: PlayerArgs, onExit: () -> Unit, onOpen: (itemId: String) -> Unit = {}) {
    val app = LocalContext.current.applicationContext as EmberfinApp
    val owner = remember(args) { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }

    val exit by rememberUpdatedState(onExit)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        // Home button / input switch: stop and save the resume point.
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) exit() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
        val vm: PlayerViewModel = viewModel(factory = viewModelFactory { initializer { PlayerViewModel(app, args) } })
        PlayerContent(vm, onExit, onOpen)
    }
}

@Composable
private fun PlayerContent(vm: PlayerViewModel, onExit: () -> Unit, onOpen: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val episodes by vm.episodes.collectAsStateWithLifecycle()
    val streamInfo by vm.streamInfo.collectAsStateWithLifecycle()
    /** OK went down where it would play/pause: that happens on release, unless it's held (stream info). */
    var okPending by remember { mutableStateOf(false) }
    var episodesRow by remember { mutableStateOf(EpisodesRow.EPISODES) }
    var episodeFocus by remember { mutableIntStateOf(0) }
    var postFocus by remember { mutableIntStateOf(0) }
    var promptFocus by remember { mutableIntStateOf(0) }
    val cues by vm.controller.cues.collectAsStateWithLifecycle()
    val player = vm.controller.player
    val focusRequester = remember { FocusRequester() }
    val sheets = remember { TrickplaySheets() }
    val prefs = vm.settings

    var overlay by remember { mutableStateOf(true) }
    var lastInput by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var focus by remember { mutableStateOf(PlayerFocus.SEEK_BAR) }
    var nextUp by remember { mutableStateOf(NextUpChoice.PLAY_NEXT) }
    var scrubTarget by remember { mutableStateOf<Long?>(null) }
    var scrubTick by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf<PlayerMenu?>(null) }
    val menuOpen = menu != null
    var trackFocus by remember { mutableStateOf(TrackMenuFocus()) }
    var settingFocus by remember { mutableIntStateOf(0) }
    var chapterFocus by remember { mutableIntStateOf(0) }
    /** The chapter that's playing, kept up to date while the drawer is open. */
    var chapterPlaying by remember { mutableIntStateOf(0) }
    val spoilerFree = LocalSpoilerGuard.current.on
    /** Kept until the player closes, next episodes included. */
    var pictureSize by remember { mutableStateOf(PictureSize.FIT) }
    val settingLines = remember(state.versions, state.selectedVersion, state.quality, pictureSize) {
        PlayerSettingLines.of(state, pictureSize, prefs.maxStreamingBitrate)
    }
    val context = LocalContext.current
    val chapterFrames = remember(state.trickplay, state.chapters) {
        state.trickplay?.let { ChapterFrames(context, it, state.chapters, vm.api, vm.authorizationHeader, sheets) }
    }

    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var buffering by remember { mutableStateOf(true) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var firstFrame by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        playing = player.playWhenReady
        buffering = player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_IDLE
        player.duration.takeIf { it > 0 }?.let { duration = it }
        val vs = player.videoSize
        if (vs.width > 0 && vs.height > 0) aspect = vs.width * vs.pixelWidthHeightRatio / vs.height
        val l = object : Player.Listener {
            override fun onRenderedFirstFrame() { firstFrame = true }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                firstFrame = false
                duration = player.duration.takeIf { it > 0 } ?: 0L
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                playing = playWhenReady
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_IDLE
                player.duration.takeIf { it > 0 }?.let { duration = it }
            }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                player.duration.takeIf { it > 0 }?.let { duration = it }
            }
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }

    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }

    // Commit a scrub once the remote has been quiet for a moment. The target is read after the
    // wait: Back (cancel) or OK (already committed) clears it meanwhile, and then nothing seeks.
    LaunchedEffect(scrubTick) {
        if (scrubTarget == null) return@LaunchedEffect
        delay(SCRUB_COMMIT_MS)
        val target = scrubTarget ?: return@LaunchedEffect
        vm.controller.seekTo(target)
        scrubTarget = null
        vm.userSeeking = false
    }

    // Paused from elsewhere (a phone, the remote's pause key), the controls show too, so the D-pad must be on them.
    LaunchedEffect(playing) { if (!playing) overlay = true }

    // Auto-hide the overlay while playing.
    LaunchedEffect(lastInput, overlay, playing, menuOpen, scrubTarget, episodes == null) {
        if (overlay && playing && !menuOpen && scrubTarget == null && episodes == null) {
            delay(OVERLAY_HIDE_MS)
            overlay = false
            if (focus != PlayerFocus.PILL) focus = PlayerFocus.SEEK_BAR
        }
    }

    // The skip button / next-up buttons take focus when they appear, unless the user is scrubbing, in
    // the menus or on a button; then it does once they're done. Keyed on which of them it is, not on
    // the countdown, or every tick would take the focus back.
    val pill: Any? = when (val s = state.segment) {
        is SegmentUi.SkipButton -> s.segment
        is SegmentUi.NextUp -> SegmentUi.NextUp::class
        SegmentUi.Credits, SegmentUi.None -> null
    }
    LaunchedEffect(pill, state.loading) { nextUp = NextUpChoice.PLAY_NEXT }
    LaunchedEffect(pill, menuOpen) {
        if (pill != null && scrubTarget == null && !menuOpen && !(overlay && focus != PlayerFocus.SEEK_BAR)) focus = PlayerFocus.PILL
        if (pill == null && focus == PlayerFocus.PILL) focus = PlayerFocus.SEEK_BAR
    }
    LaunchedEffect(overlay) { if (!overlay && pill != null && scrubTarget == null && !menuOpen) focus = PlayerFocus.PILL }

    // A new item is loading: what was being done belonged to the previous one.
    LaunchedEffect(state.loading) {
        if (!state.loading) return@LaunchedEffect
        scrubTarget = null
        menu = null
        okPending = false
        focus = PlayerFocus.SEEK_BAR
    }

    // These take the D-pad, so a menu can't stay open under them.
    LaunchedEffect(state.postPlay == null, state.stillWatching == null, state.error == null) {
        if (state.postPlay != null || state.stillWatching != null || state.error != null) menu = null
    }
    // Another version may have no chapters.
    LaunchedEffect(state.chapters.isEmpty()) {
        if (state.chapters.isNotEmpty()) return@LaunchedEffect
        if (menu == PlayerMenu.CHAPTERS) menu = null
        if (focus == PlayerFocus.CHAPTERS) focus = PlayerFocus.SEEK_BAR
    }
    LaunchedEffect(menu, state.chapters) {
        while (menu == PlayerMenu.CHAPTERS) {
            chapterPlaying = ChapterNav.indexAt(state.chapters, player.currentPosition)
            delay(CHAPTER_POLL_MS)
        }
    }

    LaunchedEffect(state.finished) { if (state.finished) onExit() }

    // Episodes panel: start on the episode that's playing.
    val panelEpisodes = episodes?.episodes
    LaunchedEffect(panelEpisodes) {
        val list = panelEpisodes ?: return@LaunchedEffect
        episodeFocus = list.indexOfFirst { it.current }.coerceAtLeast(0)
    }
    LaunchedEffect(episodes == null) { if (episodes != null) episodesRow = EpisodesRow.EPISODES }
    // Over the credits "Watch Credits" starts focused, so a stray OK goes back to the film.
    LaunchedEffect(state.postPlay?.ended, state.postPlay == null) { postFocus = if (state.postPlay?.ended == false) WATCH_CREDITS else 0 }
    LaunchedEffect(state.stillWatching) { promptFocus = 0 }
    // Clear any in-flight OK long-press state whenever a modal opens (B14).
    val anyModalOpen = streamInfo != null || menuOpen || episodes != null || state.postPlay != null || state.stillWatching != null || state.error != null
    LaunchedEffect(anyModalOpen) { if (anyModalOpen) okPending = false }
    SideEffect { vm.dialogOpen = anyModalOpen }
    // A phone paused, seeked or changed a track: show where things are.
    LaunchedEffect(state.remotePing) {
        if (state.remotePing > 0) {
            overlay = true
            lastInput = System.currentTimeMillis()
        }
    }
    LaunchedEffect(state.notice) {
        if (state.notice != null) {
            delay(5_000)
            vm.clearNotice()
        }
    }

    fun showOverlay() {
        overlay = true
        lastInput = System.currentTimeMillis()
    }

    fun scrub(forward: Boolean, repeat: Int) {
        val step = when {
            repeat < 10 -> 10_000L
            repeat < 30 -> 30_000L
            else -> 60_000L
        }
        val base = scrubTarget ?: player.currentPosition
        val max = player.duration.takeIf { it > 0 } ?: duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        scrubTarget = (base + if (forward) step else -step).coerceIn(0, max)
        vm.userSeeking = true
        focus = PlayerFocus.SEEK_BAR
        scrubTick++
        showOverlay()
    }

    fun commitScrub() {
        scrubTarget?.let { vm.controller.seekTo(it) }
        scrubTarget = null
        vm.userSeeking = false
    }

    /** Opens Audio & Subtitles on the audio (0) or subtitles (1) column. */
    fun openTracks(column: Int) {
        menu = PlayerMenu.TRACKS
        trackFocus = TrackMenuFocus.on(column, state)
    }

    fun openChapters() {
        chapterPlaying = ChapterNav.indexAt(state.chapters, player.currentPosition)
        chapterFocus = chapterPlaying
        menu = PlayerMenu.CHAPTERS
    }

    fun openSettings() {
        settingFocus = PlayerSettingLines.start(settingLines)
        menu = PlayerMenu.SETTINGS
    }

    /** Goes straight to [positionMs], dropping a scrub that's under way. */
    fun jumpTo(positionMs: Long) {
        scrubTarget = null
        vm.userSeeking = false
        vm.controller.seekTo(positionMs)
        showOverlay()
    }

    /** Keys while a menu is open. */
    fun onMenuKey(open: PlayerMenu, code: Int, repeat: Int) {
        // OK counts once: held down, it would pick what it just opened.
        if (code in OK_KEYS && repeat > 0) return
        when (open) {
            PlayerMenu.TRACKS -> onTrackMenuKey(
                code, repeat, state, trackFocus,
                onMove = { trackFocus = it },
                onPick = {
                    val row = trackFocus.row
                    if (trackFocus.column == 0) state.audioTracks.getOrNull(row)?.let { vm.selectAudio(it.index) }
                    else if (row in state.subtitleOptions.indices) vm.selectSubtitle(state.subtitleOptions[row]?.index)
                    menu = null
                },
                onTiming = { range, ms -> if (range == TimingRange.AUDIO_DELAY) vm.setAudioDelay(ms) else vm.setSubtitleOffset(ms) },
            )
            PlayerMenu.CHAPTERS -> onChaptersKey(
                code, chapterFocus, state.chapters.size,
                onMove = { chapterFocus = it },
                onPick = { i ->
                    menu = null
                    focus = PlayerFocus.SEEK_BAR
                    state.chapters.getOrNull(i)?.let { jumpTo(it.startMs) }
                },
            )
            PlayerMenu.SETTINGS -> onSettingsKey(
                code, settingLines, settingFocus,
                onMove = { settingFocus = it },
                onPick = { setting ->
                    when (setting) {
                        // Stays open, to compare the sizes.
                        is PlayerSetting.Picture -> pictureSize = setting.size
                        is PlayerSetting.Version -> { vm.setVersion(setting.id); menu = null }
                        is PlayerSetting.Quality -> { vm.setQuality(setting.bitrate); menu = null }
                    }
                },
            )
        }
    }

    /** Keys while "Are you still watching?" is up. */
    fun onPromptKey(code: Int) {
        when (code) {
            AndroidKey.KEYCODE_DPAD_LEFT -> promptFocus = 0
            AndroidKey.KEYCODE_DPAD_RIGHT -> promptFocus = 1
            in OK_KEYS -> if (promptFocus == 0) vm.continueWatching() else onExit()
        }
    }

    /** Keys while the Episodes panel is open. */
    fun onEpisodesKey(code: Int, panel: EpisodesPanel) {
        when (code) {
            AndroidKey.KEYCODE_DPAD_UP -> if (panel.seasons.size > 1) episodesRow = EpisodesRow.SEASONS
            AndroidKey.KEYCODE_DPAD_DOWN -> episodesRow = EpisodesRow.EPISODES
            AndroidKey.KEYCODE_DPAD_LEFT, AndroidKey.KEYCODE_DPAD_RIGHT -> {
                val step = if (code == AndroidKey.KEYCODE_DPAD_RIGHT) 1 else -1
                if (episodesRow == EpisodesRow.SEASONS) vm.showSeason((panel.season + step).coerceIn(0, panel.seasons.lastIndex.coerceAtLeast(0)))
                else episodeFocus = (episodeFocus + step).coerceIn(0, (panel.episodes.size - 1).coerceAtLeast(0))
            }
            in OK_KEYS -> when (episodesRow) {
                EpisodesRow.SEASONS -> episodesRow = EpisodesRow.EPISODES
                EpisodesRow.EPISODES -> panel.episodes.getOrNull(episodeFocus)?.let {
                    vm.playEpisode(it.id)
                    overlay = false
                    focus = PlayerFocus.SEEK_BAR
                }
            }
        }
    }

    /** Keys while "More like this" is up. */
    fun onPostPlayKey(code: Int, post: PostPlay) {
        val onButton = postFocus == WATCH_CREDITS
        when (code) {
            AndroidKey.KEYCODE_DPAD_UP -> if (!post.ended) postFocus = WATCH_CREDITS
            AndroidKey.KEYCODE_DPAD_DOWN -> if (onButton) postFocus = 0
            AndroidKey.KEYCODE_DPAD_LEFT -> if (!onButton) postFocus = (postFocus - 1).coerceAtLeast(0)
            AndroidKey.KEYCODE_DPAD_RIGHT -> postFocus = if (onButton) 0 else (postFocus + 1).coerceAtMost(post.items.lastIndex)
            in OK_KEYS -> if (onButton) vm.dismissSegment() else post.items.getOrNull(postFocus)?.let { onOpen(it.id) }
        }
    }

    fun onBack() {
        val post = state.postPlay
        when {
            streamInfo != null -> vm.closeStreamInfo()
            state.error != null -> onExit()
            state.stillWatching != null -> onExit()
            menuOpen -> menu = null
            episodes != null -> vm.closeEpisodes()
            post != null && post.ended -> onExit()
            post != null -> vm.dismissSegment()
            scrubTarget != null -> { scrubTarget = null; vm.userSeeking = false }
            focus == PlayerFocus.PILL && state.segment != SegmentUi.None -> { vm.dismissSegment(); focus = PlayerFocus.SEEK_BAR }
            overlay && playing -> { overlay = false; focus = PlayerFocus.SEEK_BAR }
            else -> onExit()
        }
    }

    // Android 16 and later don't send apps the Back key, only this.
    BackHandler {
        lastInput = System.currentTimeMillis()
        vm.onUserInput()
        onBack()
    }

    fun onKey(ev: KeyEvent): Boolean {
        val native = ev.nativeKeyEvent
        val code = native.keyCode
        val handled = code in HANDLED_KEYS
        if (ev.type == KeyEventType.KeyUp && code in OK_KEYS) {
            val shouldToggle = okPending &&
                streamInfo == null && !menuOpen && episodes == null &&
                state.postPlay == null && state.stillWatching == null && state.error == null && !state.loading
            okPending = false
            if (shouldToggle) {
                vm.controller.togglePlayPause()
                showOverlay()
                return true
            }
            return handled
        }
        if (ev.type != KeyEventType.KeyDown) return handled
        lastInput = System.currentTimeMillis()
        vm.onUserInput()

        val panel = episodes
        val post = state.postPlay
        if (code == AndroidKey.KEYCODE_BACK) {
            onBack()
            return true
        }
        if (code == AndroidKey.KEYCODE_INFO) {
            okPending = false
            vm.toggleStreamInfo()
            return true
        }
        // Block D-pad and OK pass-through while StreamInfoPanel is open (B14).
        if (streamInfo != null) return handled
        if (state.error != null) {
            if (code in OK_KEYS) vm.retry()
            return handled
        }
        // The player still holds the previous item, which mustn't start or seek again.
        if (!handled || state.loading) return handled

        if (state.stillWatching != null) return true.also { onPromptKey(code) }
        if (panel != null) return true.also { onEpisodesKey(code, panel) }
        if (post != null) return true.also { onPostPlayKey(code, post) }

        if (code == AndroidKey.KEYCODE_CAPTIONS) {
            // Opens the menu on subtitles; there already, the same key closes it.
            if (native.repeatCount == 0) {
                if (menu == PlayerMenu.TRACKS && trackFocus.column == 1) menu = null else openTracks(1)
            }
            return true
        }

        menu?.let { return true.also { _ -> onMenuKey(it, code, native.repeatCount) } }

        if (code in CHANNEL_KEYS) {
            ChapterNav.jump(code, state.chapters, scrubTarget ?: player.currentPosition)?.let(::jumpTo)
            return true
        }

        val onNextUp = focus == PlayerFocus.PILL && state.segment is SegmentUi.NextUp
        if (onNextUp && onNextUpKey(
                code, nextUp,
                onMove = { nextUp = it },
                onWatchCredits = {
                    vm.dismissSegment()
                    focus = PlayerFocus.SEEK_BAR
                },
                onPlayNext = vm::playNext,
            )
        ) return true

        val buttons = overlayButtons(state)
        val onButtons = overlay && focus in buttons
        when (code) {
            AndroidKey.KEYCODE_DPAD_LEFT, AndroidKey.KEYCODE_DPAD_RIGHT -> {
                val forward = code == AndroidKey.KEYCODE_DPAD_RIGHT
                if (onButtons) {
                    val i = (buttons.indexOf(focus) + if (forward) 1 else -1).coerceIn(0, buttons.lastIndex)
                    focus = buttons[i]
                    showOverlay()
                } else {
                    scrub(forward, native.repeatCount)
                }
            }
            AndroidKey.KEYCODE_DPAD_UP -> {
                // Bottom to top: the buttons, the seek bar, the skip or next-up buttons.
                val toPill = pill != null && (focus == PlayerFocus.PILL || (overlay && focus == PlayerFocus.SEEK_BAR))
                focus = if (toPill) PlayerFocus.PILL else PlayerFocus.SEEK_BAR
                showOverlay()
            }
            AndroidKey.KEYCODE_DPAD_DOWN -> {
                if (overlay && focus == PlayerFocus.SEEK_BAR && scrubTarget == null) focus = buttons.first()
                else if (!overlay || focus == PlayerFocus.PILL) focus = PlayerFocus.SEEK_BAR
                showOverlay()
            }
            else -> when { // OK / Enter
                focus == PlayerFocus.PILL && state.segment is SegmentUi.SkipButton -> vm.skipSegment()
                scrubTarget != null -> commitScrub()
                // Still held from the pick that closed a menu: that mustn't open it again.
                onButtons && native.repeatCount > 0 -> Unit
                onButtons && focus == PlayerFocus.AUDIO_SUBS -> openTracks(0)
                onButtons && focus == PlayerFocus.CHAPTERS -> openChapters()
                onButtons && focus == PlayerFocus.SETTINGS -> openSettings()
                onButtons && focus == PlayerFocus.NEXT_EPISODE -> vm.playNext()
                onButtons && focus == PlayerFocus.EPISODES -> vm.openEpisodes()
                // Play/pause on release; held down, it opens the stream info panel instead.
                native.repeatCount == 0 -> okPending = true
                okPending -> {
                    okPending = false
                    vm.toggleStreamInfo()
                }
            }
        }
        return true
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusRequester)
            .focusable()
            .onKeyEvent(::onKey),
    ) {
        val panel = episodes
        val post = state.postPlay
        VideoSurface(vm.controller, aspect, pictureSize, firstFrame, mini = post != null && !post.ended)
        val prompt = state.stillWatching
        // Something covers the bottom of the screen, or all of it.
        val covered = panel != null || post != null || prompt != null || menu == PlayerMenu.CHAPTERS
        val overlayVisible = (overlay || !playing) && !state.loading && state.error == null && !covered
        if (overlayVisible) PlayerScrims()
        // Subtitles would draw through the panels, so they pause while one is up. The thumbnail covers them while scrubbing.
        if (!covered && scrubTarget == null) {
            SubtitleLayer(
                cues = cues,
                videoAspect = aspect,
                scale = prefs.subtitleScale,
                background = prefs.subtitleBackground,
                liftForOverlay = overlayVisible,
                hasCustomSubtitles = vm.hasCustomSubtitles,
                pictureSize = pictureSize,
            )
        }

        if (overlayVisible) {
            PlayerOverlayHost(
                player = player,
                state = state,
                durationMs = duration,
                // "Buffering" takes the paused mark's place.
                playing = playing || buffering,
                scrubTarget = scrubTarget,
                focus = focus,
                spoilerFree = spoilerFree,
                trickplay = { pos ->
                    state.trickplay?.let { TrickplayThumb(it, pos, vm.api, vm.authorizationHeader, sheets) }
                },
            )
        }
        // A notice takes the clock's corner.
        if (overlayVisible && state.notice == null) PlayerClock()
        // Not over the error panel: next-up buttons there would sit frozen (the countdown runs on playback position).
        if (!covered && state.error == null) {
            SegmentPills(state, focused = focus == PlayerFocus.PILL, nextUp = nextUp, overlayVisible = overlayVisible)
        }
        panel?.let { EpisodesPanelView(it, episodesRow, episodeFocus) }
        post?.let { PostPlayView(it, postFocus) }
        prompt?.let { StillWatchingView(it, promptFocus) }
        if (state.loading || (buffering && state.error == null && post?.ended != true && prompt == null)) LoadingBadge(state.loading)
        state.notice?.let { Notice(it) }
        state.error?.let { ErrorPanel(it) }
        when (menu) {
            PlayerMenu.TRACKS -> TrackMenu(state, trackFocus)
            PlayerMenu.CHAPTERS -> ChaptersPanelView(state.chapters, chapterFocus, chapterPlaying, spoilerFree, chapterFrames)
            PlayerMenu.SETTINGS -> SettingsPanelView(settingLines, settingFocus)
            null -> Unit
        }
        streamInfo?.let { StreamInfoPanel(it) }
    }
}

private const val SCRUB_COMMIT_MS = 800L
private const val OVERLAY_HIDE_MS = 5_000L
private const val CHAPTER_POLL_MS = 500L

/** Next and previous chapter (see [ChapterNav.jump]). */
private val CHANNEL_KEYS = setOf(AndroidKey.KEYCODE_CHANNEL_UP, AndroidKey.KEYCODE_CHANNEL_DOWN)

private val HANDLED_KEYS = setOf(
    AndroidKey.KEYCODE_DPAD_LEFT, AndroidKey.KEYCODE_DPAD_RIGHT, AndroidKey.KEYCODE_DPAD_UP, AndroidKey.KEYCODE_DPAD_DOWN,
    AndroidKey.KEYCODE_DPAD_CENTER, AndroidKey.KEYCODE_ENTER, AndroidKey.KEYCODE_NUMPAD_ENTER, AndroidKey.KEYCODE_BACK,
    AndroidKey.KEYCODE_INFO, AndroidKey.KEYCODE_CAPTIONS,
) + CHANNEL_KEYS

/**
 * The video: a SurfaceView (needed for HDR/Dolby Vision) sized to the picture (see [PictureSizing]), black
 * until the first frame is drawn. The frame-rate "Always" mode sets the window's preferred display
 * mode while the player is open. The screen stays on while the video plays (see [rememberKeepScreenOn]).
 * [mini]: over the credits the film shrinks into the top-right corner, whole, and keeps playing.
 */
@Composable
private fun VideoSurface(controller: PlaybackController, aspect: Float, pictureSize: PictureSize, firstFrame: Boolean, mini: Boolean) {
    val window = LocalActivity.current?.window
    val mode by controller.preferredDisplayMode.collectAsStateWithLifecycle()
    LaunchedEffect(window, mode) { window?.setPreferredDisplayMode(mode) }
    // Leaving the player gives the display back to the system (the home screen's own mode).
    DisposableEffect(window) { onDispose { window?.setPreferredDisplayMode(0) } }
    val t by animateFloatAsState(if (mini) 1f else 0f, tween(450), label = "mini")
    Box(
        Modifier.fillMaxSize().padding(top = CreditsVideoTop * t, end = CreditsVideoEnd * t),
        contentAlignment = BiasAlignment(horizontalBias = t, verticalBias = -t),
    ) {
        Box(Modifier.fillMaxSize(1f - (1f - CREDITS_VIDEO_FRACTION) * t), contentAlignment = Alignment.Center) {
            VideoView(controller, aspect, pictureSize, mini = t, firstFrame)
        }
    }
}

@Composable
private fun VideoView(controller: PlaybackController, aspect: Float, pictureSize: PictureSize, mini: Float, firstFrame: Boolean) {
    val keepScreenOn = rememberKeepScreenOn(controller.player)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).also { view -> controller.attachSurface(view.holder) }
            },
            // Holds off the system screensaver while the film plays (the view's window gets
            // FLAG_KEEP_SCREEN_ON); dropped with the view when the player closes.
            update = { view -> view.keepScreenOn = keepScreenOn },
            onRelease = { view -> controller.detachSurface(view.holder) },
            modifier = Modifier.pictureSize(pictureSize, aspect, mini),
        )
        if (!firstFrame) Box(Modifier.fillMaxSize().background(Color.Black))
    }
}

/**
 * Centres the view at its [PictureSizing] size, which for Zoom sticks out of the screen on purpose.
 * Shrinking into the corner ([mini] 0…1) ends at the whole picture, so nothing spills out of there.
 */
private fun Modifier.pictureSize(size: PictureSize, aspect: Float, mini: Float): Modifier = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    fun of(size: PictureSize) = PictureSizing.of(size, aspect, width.toFloat(), height.toFloat())
    val picture = lerp(of(size), of(PictureSize.FIT), mini)
    val view = measurable.measure(Constraints.fixed(picture.width.roundToInt(), picture.height.roundToInt()))
    layout(width, height) { view.place((width - view.width) / 2, (height - view.height) / 2) }
}

private fun android.view.Window.setPreferredDisplayMode(id: Int) {
    if (attributes.preferredDisplayModeId == id) return
    attributes = attributes.also { it.preferredDisplayModeId = id }
}

/** Polls [player]'s playback position only while the overlay is visible. */
@Composable
private fun BoxScope.PlayerOverlayHost(
    player: Player,
    state: PlayerUiState,
    durationMs: Long,
    playing: Boolean,
    scrubTarget: Long?,
    focus: PlayerFocus,
    spoilerFree: Boolean,
    trickplay: @Composable (Long) -> Unit,
) {
    var position by remember(player) { mutableLongStateOf(player.currentPosition) }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            delay(200)
        }
    }
    PlayerOverlay(
        state = state,
        positionMs = scrubTarget ?: position,
        durationMs = durationMs,
        playing = playing,
        scrubbing = scrubTarget != null,
        focus = focus,
        chapterName = scrubTarget?.let {
            ChapterNav.name(state.chapters, ChapterNav.indexAt(state.chapters, it), ChapterNav.indexAt(state.chapters, position), spoilerFree)
        },
        trickplay = trickplay,
    )
}
