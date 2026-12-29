package com.johnw.emberfin.player

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException as Media3Error
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import com.johnw.emberfin.EmberfinApp
import com.johnw.emberfin.data.ConnectionProblem
import com.johnw.emberfin.data.isUnreachable
import com.johnw.emberfin.data.runCatchingCancellable
import com.johnw.emberfin.diagnostics.ErrorOutcome
import com.johnw.emberfin.diagnostics.PlaybackErrorRecord
import com.johnw.emberfin.home.loadError
import com.johnw.emberfin.playback.AndroidDeviceCapabilities
import com.johnw.emberfin.playback.AudioPlaybackMode
import com.johnw.emberfin.playback.AudioTrackPolicy
import com.johnw.emberfin.playback.DeviceCapabilities
import com.johnw.emberfin.playback.DeviceProfileBuilder
import com.johnw.emberfin.playback.FallbackPolicy
import com.johnw.emberfin.playback.PlaybackController
import com.johnw.emberfin.playback.PlaybackNegotiator
import com.johnw.emberfin.playback.PlaybackRequest
import com.johnw.emberfin.playback.PlaybackSettings
import com.johnw.emberfin.playback.PlaybackTier
import com.johnw.emberfin.playback.Segment
import com.johnw.emberfin.playback.SegmentCommand
import com.johnw.emberfin.playback.SegmentController
import com.johnw.emberfin.playback.SegmentUi
import com.johnw.emberfin.playback.StillWatchingPolicy
import com.johnw.emberfin.playback.StreamPlan
import com.johnw.emberfin.playback.TrackMemory
import com.johnw.emberfin.playback.Trickplay
import com.johnw.emberfin.ui.Art
import com.johnw.emberfin.ui.ItemFormat
import com.johnw.emberfin.ui.SpoilerGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.mediaSegmentApi
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.serializer.toUUID

/**
 * How to open the player. Session 3's details page passes the item id and either [RESUME]
 * (Play/Resume: continue from the server's resume point) or 0 (Restart). A remote client's
 * "play on" may add a [queue] (containing [itemId]) and the audio/subtitle indexes it wants.
 * [shuffle]: [queue] is in random order, and playback ends with it (see [PlayQueue.shuffled]).
 */
data class PlayerArgs(
    val itemId: String,
    val startPositionMs: Long = RESUME,
    val queue: List<String> = emptyList(),
    val audioIndex: Int? = null,
    val subtitleIndex: Int? = null,
    val shuffle: Boolean = false,
) {
    companion object {
        const val RESUME = -1L
    }
}

data class TrackOption(val index: Int, val label: String, val tag: String? = null)

data class PostPlayCard(val id: String, val title: String, val meta: String?, val art: Art?)

/** "More like this" over the credits ([ended] = false) or after the end. */
data class PostPlay(val title: String, val items: List<PostPlayCard>, val ended: Boolean)

data class PlayerUiState(
    val title: String = "",
    val subtitle: String? = null,
    val loading: Boolean = true,
    val error: String? = null,
    /** Short message such as "Switched to compatibility mode". */
    val notice: String? = null,
    val segment: SegmentUi = SegmentUi.None,
    val nextTitle: String? = null,
    /** What [nextTitle] is: an episode (or anything else), or false for a film ("Next Film"). */
    val nextIsEpisode: Boolean = true,
    val audioTracks: List<TrackOption> = emptyList(),
    val subtitleTracks: List<TrackOption> = emptyList(),
    val selectedAudio: Int? = null,
    val selectedSubtitle: Int? = null,
    val trickplay: Trickplay? = null,
    val methodLabel: String = "",
    /** The player should close (movie ended, or nothing left to play). */
    val finished: Boolean = false,
    val isEpisode: Boolean = false,
    val postPlay: PostPlay? = null,
    /** "Are you still watching <this>?" is up (playback paused). */
    val stillWatching: String? = null,
    /** Bumped when a remote client changed playback, so the screen shows the overlay. */
    val remotePing: Int = 0,
)

/** The error panel's text for a player error that won't be retried. Pure, so it's unit-tested. */
object PlayerErrorText {
    private val NETWORK_ERRORS = setOf(
        Media3Error.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, Media3Error.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    )

    /**
     * [fallbackExhausted]: a decoder/container error that even the server's transcode didn't fix.
     * Only then does it say the title won't play here; stream and network errors say so instead.
     * The panel itself adds "OK to try again".
     */
    fun of(errorCode: Int, codeName: String, httpStatus: Int?, serverUnreachable: Boolean, fallbackExhausted: Boolean): String = when {
        httpStatus != null -> "The server couldn't stream this file (HTTP $httpStatus). The file may be damaged or incomplete."
        serverUnreachable || errorCode in NETWORK_ERRORS -> "Lost the connection to the server."
        FallbackPolicy.isIoError(errorCode) -> "The stream from the server stopped ($codeName)."
        fallbackExhausted -> "This title won't play on this device, even in compatibility mode ($codeName)."
        else -> "Playback stopped unexpectedly ($codeName)."
    }
}

/** The error panel's text when an item couldn't be loaded; connection problems say what [loadError] says. */
internal fun playLoadError(e: Exception): String {
    val status = (e as? InvalidStatusException)?.status
    return when {
        status == 401 -> "Your sign-in has expired."
        status == 404 -> "This title is no longer on the server."
        ConnectionProblem.of(e) == ConnectionProblem.UNKNOWN && !e.isUnreachable() ->
            "Can't play this right now (${e.message ?: e.javaClass.simpleName})."
        else -> loadError("this title", e)
    }
}

/** Owns one [PlaybackController] for the life of the player screen and plays items through it. */
class PlayerViewModel(private val app: EmberfinApp, private val args: PlayerArgs) : ViewModel(), PlaybackController.Listener {
    private val session = app.sessions.require()
    val api: ApiClient = session.api
    val authorizationHeader: String = app.clients.authorizationHeader(session.account.accessToken)
    private val userId: UUID = session.userId
    private val appSettings = app.settings.snapshot(session.account.key)
    val settings: PlaybackSettings = appSettings.playback()
    val hasCustomSubtitles: Boolean = app.settings.hasCustomSubtitles(session.account.key)
    /** [settings], plus the passthrough that turned out not to work here (see [PlaybackController.decodeFailedPassthrough]). */
    private var audioSettings: PlaybackSettings = settings
    private var sessionCaps: DeviceCapabilities = refreshCapabilities(app)
    private val ffmpegAvailable: Boolean = settings.ffmpegAudioEnabled && isFfmpegLibraryAvailable()
    private var audioPolicy = AudioTrackPolicy.from(settings, sessionCaps, ffmpegAvailable = ffmpegAvailable)
    private var negotiator = newNegotiator(sessionCaps, audioPolicy)

    val controller = PlaybackController(app, app.playbackReports, api, authorizationHeader, settings, this)
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val episodesPanel = EpisodesPanelController(app.library, session, viewModelScope, SpoilerGuard(appSettings.spoilerFree)) { item }
    /** Non-null while the Episodes panel is open. */
    val episodes: StateFlow<EpisodesPanel?> = episodesPanel.panel

    private val streamInfoPanel = StreamInfoController(controller, api, viewModelScope)
    /** The stream-info panel's rows while it's open, else null. */
    val streamInfo: StateFlow<List<Pair<String, String>>?> = streamInfoPanel.rows

    /** Remote control (other clients, media keys, HDMI-CEC); set up in init, after the first load starts. */
    private val remotePlayback: RemotePlayback

    private var item: BaseItemDto? = null
    private var next: BaseItemDto? = null
    private var segments: SegmentController? = null
    private var loadJob: Job? = null
    /** Skip markers, what's next and "More like this" for the current item (see [loadExtras]). */
    private var extrasJob: Job? = null
    private var fallbackInProgress = false
    /** Set once this item's container turned out unreadable here: track changes start from this step, not from direct play again. */
    private var containerStep: FallbackPolicy.FallbackStep? = null

    /** What plays, in order. Next episodes are added as they play, so Previous works. */
    private val queue = PlayQueue(args.queue.map { it.toUUID() }, args.itemId.toUUID(), args.startPositionMs, args.shuffle)

    private val stillWatching = StillWatchingPolicy(
        enabled = appSettings.stillWatching,
        maxEpisodes = debugStillWatchingEpisodes ?: StillWatchingPolicy.DEFAULT_EPISODES,
        maxIdleMs = debugStillWatchingIdleMs ?: StillWatchingPolicy.DEFAULT_IDLE_MS,
    )

    /** Titles for the post-play panel, loaded when nothing comes next. */
    private var similar: List<BaseItemDto>? = null

    /** Set by the screen while the user scrubs, so skip buttons don't pop up over the seek bar. */
    @Volatile var userSeeking = false

    /** Set by the screen while a dialog, menu or panel is open. */
    var dialogOpen = false

    init {
        play(queue.current, queue.startMs, args.audioIndex, args.subtitleIndex)
        viewModelScope.launch {
            while (isActive) {
                delay(TICK_MS)
                tick()
            }
        }
        remotePlayback = RemotePlayback(app.remote, controller, viewModelScope, RemoteHost())
    }

    /** What remote control may do here (see [RemotePlayback]). */
    private inner class RemoteHost : RemotePlayback.Host {
        override fun onInput() = stillWatching.onInput()
        override val askingStillWatching: Boolean get() = _state.value.stillWatching != null
        override val loading: Boolean get() = _state.value.loading
        override val skipBlocked: Boolean get() = dialogOpen || loading
        override fun stop() = _state.update { it.copy(finished = true) }
        override fun continueWatching() = this@PlayerViewModel.continueWatching()
        override fun advance() = this@PlayerViewModel.advance()
        override fun previous() = this@PlayerViewModel.previous()
        override fun selectAudio(index: Int) = this@PlayerViewModel.selectAudio(index)
        override fun selectSubtitle(index: Int?) = this@PlayerViewModel.selectSubtitle(index)
        override fun enqueue(itemIds: List<UUID>, next: Boolean): Boolean = queue.enqueue(itemIds, next)
        override fun onQueueChanged() {
            val playing = queue.current
            viewModelScope.launch {
                extrasJob?.join()
                // While an item loads there's nothing to update: its extras are looked up with the new queue.
                val item = item?.takeIf { it.id == playing } ?: return@launch
                val upcoming = findNext(item)
                if (queue.current == playing && !_state.value.loading) showNext(upcoming)
            }
        }
        override fun ping() = _state.update { it.copy(remotePing = it.remotePing + 1) }
    }

    private fun newNegotiator(caps: DeviceCapabilities, policy: AudioTrackPolicy): PlaybackNegotiator =
        PlaybackNegotiator(policy) { hlsContainer ->
            DeviceProfileBuilder.from(caps, audioSettings, ffmpegAvailable).build(settings.maxStreamingBitrate, hlsContainer)
        }

    private fun refreshSessionPolicy() {
        val caps = refreshCapabilities(app)
        sessionCaps = caps
        audioPolicy = AudioTrackPolicy.from(audioSettings, caps, ffmpegAvailable = ffmpegAvailable)
        negotiator = newNegotiator(caps, audioPolicy)
    }

    private fun play(itemId: UUID, startMs: Long, audioIndex: Int? = null, subtitleIndex: Int? = null) {
        loadJob?.cancel()
        extrasJob?.cancel()
        streamInfoPanel.resetStats()
        segments = null
        next = null
        similar = null
        containerStep = null
        userSeeking = false
        episodesPanel.close()
        episodesPanel.forget() // Watched state changes as episodes play.
        refreshSessionPolicy()
        if (controller.plan != null) controller.player.playWhenReady = false
        _state.update { PlayerUiState(loading = true, remotePing = it.remotePing) }
        loadJob = viewModelScope.launch {
            try {
                val item = app.library.item(api, userId, itemId)
                this@PlayerViewModel.item = item
                val start = if (startMs == PlayerArgs.RESUME) resumePosition(item) else startMs
                // A series remembers the audio/subtitle choice made in any of its episodes.
                val remembered = item.seriesId?.takeIf { item.type == BaseItemKind.EPISODE }?.let { seriesId ->
                    runCatching { app.seriesTracks.get(session.account.key, seriesId.toString()) }.getOrNull()
                }
                val plan = negotiator.plan(
                    api,
                    PlaybackRequest(
                        itemId = itemId,
                        userId = userId,
                        maxBitrate = settings.maxStreamingBitrate,
                        startPositionMs = start,
                        audioStreamIndex = audioIndex?.takeIf { allowedAudio(item, it) },
                        subtitleStreamIndex = subtitleIndex,
                        trackPreference = remembered,
                    ),
                )
                val (title, subtitle) = titles(item)
                controller.load(plan, start, title, subtitle)
                _state.update {
                    it.copy(
                        title = title,
                        subtitle = subtitle,
                        loading = false,
                        trickplay = Trickplay.from(item, plan.mediaSourceId),
                        isEpisode = item.type == BaseItemKind.EPISODE,
                    ).withTracks(plan)
                }
                extrasJob = viewModelScope.launch { loadExtras(item, plan) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Can't play $itemId", e)
                logError(PlaybackErrorRecord.LOAD_FAILED, e, plan = null, ErrorOutcome.SHOWN)
                _state.update { it.copy(loading = false, error = playLoadError(e), segment = SegmentUi.None) }
            }
        }
    }

    /**
     * Skip markers and what plays next (looked up side by side: a film's next can take a while),
     * then "More like this" when nothing does. A job of its own, because a fallback or a track
     * change right after the start cancels [loadJob], and these belong to the item, not the stream.
     */
    private suspend fun loadExtras(item: BaseItemDto, plan: StreamPlan) = coroutineScope {
        val upcoming = async { findNext(item) }
        // The SDK reads response bodies on the calling thread: never call it from Main.
        val markers = runCatchingCancellable {
            withContext(Dispatchers.IO) { api.mediaSegmentApi.getItemSegments(item.id).content.items.map(Segment::from) }
        }.onFailure { Log.w(TAG, "No media segments", it) }.getOrDefault(emptyList())
        val durationMs = (item.runTimeTicks ?: plan.runTimeTicks ?: 0L) / 10_000
        segments = SegmentController(markers, durationMs, hasNext = null, settings)
        showNext(upcoming.await())
        if (next == null) {
            // Similar to this title (to the series, for a last episode).
            val source = item.seriesId?.takeIf { item.type == BaseItemKind.EPISODE } ?: item.id
            similar = runCatchingCancellable { app.library.similar(session, source, limit = 12) }.getOrDefault(emptyList())
        }
    }

    private fun showNext(upcoming: BaseItemDto?) {
        next = upcoming
        segments?.hasNext = upcoming != null
        _state.update { it.copy(nextTitle = nextTitle(), nextIsEpisode = nextIsEpisode()) }
    }

    /** Validates an audio stream index requested by a remote client against the item's audio streams. */
    private fun allowedAudio(item: BaseItemDto, index: Int, mediaSourceId: String? = controller.plan?.mediaSourceId): Boolean =
        hasAudioStream(item, index, mediaSourceId)

    /**
     * The next thing to play: the queue's next item, else (for an episode) the series' next
     * episode, else (for a film) the next film in its collection. Plays from its resume point.
     * A shuffled queue just ends.
     */
    private suspend fun findNext(item: BaseItemDto): BaseItemDto? {
        queue.peekNext?.let { id -> return runCatchingCancellable { app.library.item(api, userId, id) }.getOrNull() }
        if (queue.shuffled) return null
        if (item.type == BaseItemKind.MOVIE) {
            return runCatchingCancellable { app.library.nextInCollection(session, item) }
                .onFailure { Log.w(TAG, "No next film in the collection", it) }.getOrNull()
        }
        return runCatchingCancellable { app.library.nextEpisode(api, userId, item) }.getOrNull()
    }

    private fun nextTitle(): String? = next?.let { n -> titles(n).let { (t, s) -> s ?: t } }

    private fun nextIsEpisode(): Boolean = next?.type != BaseItemKind.MOVIE

    private fun PlayerUiState.withTracks(plan: StreamPlan): PlayerUiState = copy(
        audioTracks = audioPolicy.menuTrackEntries(plan.streams).map { entry ->
            TrackOption(
                index = entry.stream.index,
                label = entry.stream.displayTitle ?: entry.stream.codec ?: "Track ${entry.stream.index}",
                tag = audioPlaybackTag(entry.mode),
            )
        },
        subtitleTracks = plan.streams.filter { it.type == MediaStreamType.SUBTITLE }.sortedBy { it.index }
            .map { TrackOption(it.index, it.displayTitle ?: it.language ?: "Subtitle ${it.index}") },
        selectedAudio = controller.audioIndex,
        selectedSubtitle = controller.subtitleIndex,
        methodLabel = when (plan.tier) {
            PlaybackTier.DIRECT_PLAY -> "Direct play"
            PlaybackTier.DIRECT_STREAM -> "Direct stream"
            PlaybackTier.TRANSCODE -> "Transcode"
        },
    )

    private fun tick() {
        val seg = segments ?: return
        val player = controller.player
        if (_state.value.loading || player.playbackState == androidx.media3.common.Player.STATE_IDLE) return
        if (_state.value.stillWatching != null) return
        val command = seg.update(player.currentPosition, userSeeking)
        if (_state.value.segment != seg.ui) _state.update { it.copy(segment = seg.ui) }
        // The credits of a title with nothing after it: "More like this".
        val post = _state.value.postPlay
        if (seg.ui == SegmentUi.Credits && post == null) showPostPlay(ended = false)
        if (seg.ui != SegmentUi.Credits && post != null && !post.ended) _state.update { it.copy(postPlay = null) }
        command?.let { run(it, auto = true) }
    }

    private fun run(command: SegmentCommand, auto: Boolean) {
        when (command) {
            is SegmentCommand.SeekTo -> controller.seekTo(command.positionMs)
            SegmentCommand.PlayNext -> if (auto) autoplayNext() else advance()
        }
    }

    /** The countdown ran out or the episode ended: play the next one, unless it's time to ask "still watching?". */
    private fun autoplayNext() {
        val upcoming = next ?: return
        if (stillWatching.shouldAskBeforeAutoplay()) {
            controller.setPlaying(false)
            val name = upcoming.seriesName ?: titles(upcoming).first
            _state.update { it.copy(stillWatching = name, segment = SegmentUi.None) }
            return
        }
        advance()
    }

    /** Plays [next], keeping the queue in order (so Previous goes back). */
    private fun advance() {
        val upcoming = next ?: return
        play(queue.advanceTo(upcoming.id), queue.startMs)
    }

    /** Previous: the queue's previous item near the start, otherwise back to the start of this one. */
    private fun previous() {
        // While an item loads, the player still holds the one before it.
        val loading = _state.value.loading
        if (queue.hasPrevious && (loading || controller.player.currentPosition < PREVIOUS_WINDOW_MS)) {
            queue.previous()?.let { play(it, queue.startMs) }
        } else if (!loading) {
            controller.seekTo(0)
        }
    }

    /** Any key from the remote (commands from other clients count too). */
    fun onUserInput() = stillWatching.onInput()

    /** "Continue watching" on the still-watching prompt. */
    fun continueWatching() {
        stillWatching.onInput()
        _state.update { it.copy(stillWatching = null) }
        advance()
    }

    fun skipSegment() {
        segments?.onSkipPressed()?.let { run(it, auto = false) }
        _state.update { it.copy(segment = segments?.ui ?: SegmentUi.None) }
    }

    fun playNext() {
        val seg = segments
        if (seg != null) seg.onPlayNextPressed()?.let { run(it, auto = false) } else advance()
    }

    /** Back while a skip button, the countdown or the credits panel shows. Returns true if it hid something. */
    fun dismissSegment(): Boolean {
        val handled = segments?.onBack() == true
        if (handled) _state.update { it.copy(segment = SegmentUi.None, postPlay = null) }
        return handled
    }

    private fun showPostPlay(ended: Boolean) {
        val items = similar.orEmpty()
        if (items.isEmpty()) {
            if (ended) _state.update { it.copy(finished = true) }
            return
        }
        val cards = items.map { i ->
            PostPlayCard(
                id = i.id.toString(),
                title = i.name.orEmpty(),
                meta = listOfNotNull(i.productionYear?.toString(), ItemFormat.runtime(i.runTimeTicks)).joinToString("  ·  ").ifEmpty { null },
                art = ItemFormat.landscape(api, i),
            )
        }
        _state.update { it.copy(postPlay = PostPlay(title = it.title, items = cards, ended = ended)) }
    }

    fun selectAudio(index: Int) {
        if (_state.value.audioTracks.none { it.index == index }) return
        // The track that's already playing: nothing to switch, and asking the server would only restart the stream.
        if (index == _state.value.selectedAudio) return rememberTracks(audio = index)
        if (controller.selectAudio(index)) {
            cancelTrackChange()
            _state.update { it.copy(selectedAudio = index) }
            rememberTracks(audio = index)
        } else {
            _state.update { it.copy(selectedAudio = index) }
            renegotiate(
                tier = containerStep?.tier ?: PlaybackTier.DIRECT_PLAY,
                hlsContainer = containerStep?.hlsContainer ?: DeviceProfileBuilder.DEFAULT_HLS_CONTAINER,
                audio = index,
                rememberAudio = index,
            )
        }
    }

    fun selectSubtitle(index: Int?) {
        if (index != null && _state.value.subtitleTracks.none { it.index == index }) return
        if (index == _state.value.selectedSubtitle) return rememberTracks(subtitle = index ?: -1)
        if (controller.selectSubtitle(index)) {
            cancelTrackChange()
            _state.update { it.copy(selectedSubtitle = index) }
            rememberTracks(subtitle = index ?: -1)
        } else {
            _state.update { it.copy(selectedSubtitle = index) }
            renegotiate(
                tier = containerStep?.tier ?: PlaybackTier.DIRECT_PLAY,
                hlsContainer = containerStep?.hlsContainer ?: DeviceProfileBuilder.DEFAULT_HLS_CONTAINER,
                subtitle = index ?: -1,
                rememberSubtitle = index ?: -1,
            )
        }
    }

    /** A pick the current stream carries replaces one that's still waiting for the server. */
    private fun cancelTrackChange() {
        if (!fallbackInProgress) loadJob?.cancel()
    }

    /** Saves the user's track choice for the series, so its other episodes start the same way. */
    private fun rememberTracks(audio: Int? = null, subtitle: Int? = null) {
        val item = item?.takeIf { it.type == BaseItemKind.EPISODE } ?: return
        val seriesId = item.seriesId?.toString() ?: return
        val streams = controller.plan?.streams ?: return
        val key = session.account.key
        app.appScope.launch {
            runCatching {
                audio?.let { TrackMemory.audioFrom(streams, it) }?.let { app.seriesTracks.saveAudio(key, seriesId, it) }
                subtitle?.let { TrackMemory.subtitleFrom(streams, it.takeIf { i -> i >= 0 }) }?.let { app.seriesTracks.saveSubtitle(key, seriesId, it) }
            }.onFailure { Log.w(TAG, "Couldn't save the series' track choice", it) }
        }
    }

    /** OK on an episode in the panel: play it (from its resume point) as a fresh queue. */
    fun playEpisode(id: String) {
        episodesPanel.close()
        val target = id.toUUID()
        if (target == item?.id) return
        play(queue.replaceWith(target), queue.startMs)
    }

    fun openEpisodes() = episodesPanel.open()
    fun closeEpisodes() = episodesPanel.close()
    fun showSeason(index: Int) = episodesPanel.showSeason(index)

    fun toggleStreamInfo() = streamInfoPanel.toggle()
    fun closeStreamInfo() = streamInfoPanel.close()

    /** Media keys and HDMI-CEC (see [RemotePlayback.onSessionPlayPause] and B14). */
    override fun onSessionPlayPause(play: Boolean): Boolean = remotePlayback.onSessionPlayPause(play)

    override fun onSessionSkip(forward: Boolean) = remotePlayback.onSessionSkip(forward)

    override fun onSessionStop() {
        onUserInput()
        _state.update { it.copy(finished = true) }
    }

    override fun onSessionNext() {
        onUserInput()
        if (_state.value.stillWatching != null) continueWatching() else playNext()
    }

    override fun onSessionPrevious() {
        onUserInput()
        previous()
    }

    fun clearNotice() = _state.update { it.copy(notice = null) }

    /**
     * OK on the error panel: try the current item again, from where it stopped if it got as far
     * as the player (an item that failed to load still has the previous item's stream there).
     */
    fun retry() {
        val (itemId, position) = queue.retryTarget(controller.plan?.itemId, controller.player.currentPosition)
        fallbackInProgress = false
        // The same audio and subtitles as before the error (an item that never loaded has none yet).
        val tracks = _state.value.takeIf { controller.plan?.itemId == itemId && it.audioTracks.isNotEmpty() }
        play(itemId, position, tracks?.selectedAudio, tracks?.let { it.selectedSubtitle ?: -1 })
    }

    /** False while a new item loads, or after it failed to: the loaded stream is someone else's then. */
    private fun streamIsCurrent(plan: StreamPlan?): Boolean =
        !_state.value.loading && plan != null && plan.itemId == queue.current && plan.itemId == controller.plan?.itemId

    /** Asks the server for a new stream of the same item at the current position. */
    private fun renegotiate(
        tier: PlaybackTier? = null,
        hlsContainer: String? = null,
        audio: Int? = controller.audioIndex,
        subtitle: Int? = controller.subtitleIndex ?: -1,
        notice: String? = null,
        rememberAudio: Int? = null,
        rememberSubtitle: Int? = null,
    ) {
        val current = controller.plan ?: return
        // A late track change or error for the previous item must not cancel the next one's load.
        if (!streamIsCurrent(current)) return
        val item = item?.takeIf { it.id == current.itemId } ?: return
        val position = controller.player.currentPosition
        val prevAudio = controller.audioIndex
        val prevSubtitle = controller.subtitleIndex
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                val plan = negotiator.plan(
                    api,
                    PlaybackRequest(
                        itemId = current.itemId,
                        userId = userId,
                        maxBitrate = settings.maxStreamingBitrate,
                        tier = tier ?: current.tier,
                        mediaSourceId = current.mediaSourceId,
                        audioStreamIndex = audio,
                        subtitleStreamIndex = subtitle,
                        startPositionMs = position,
                        hlsContainer = hlsContainer ?: current.hlsContainer ?: DeviceProfileBuilder.DEFAULT_HLS_CONTAINER,
                    ),
                )
                val (title, sub) = titles(item)
                controller.load(plan, position, title, sub, playWhenReady = controller.wantsToPlay)
                _state.update { it.copy(notice = notice ?: it.notice, error = null).withTracks(plan) }
                if (rememberAudio != null || rememberSubtitle != null) {
                    rememberTracks(audio = rememberAudio, subtitle = rememberSubtitle)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError(PlaybackErrorRecord.LOAD_FAILED, e, current, ErrorOutcome.SHOWN)
                _state.update { it.copy(selectedAudio = prevAudio, selectedSubtitle = prevSubtitle) }
                if (controller.player.playerError == null) {
                    // A track change that didn't go through: the stream it would have replaced still plays.
                    _state.update { it.copy(notice = "Couldn't change the track") }
                } else {
                    _state.update { it.copy(error = playLoadError(e), segment = SegmentUi.None) }
                }
            } finally {
                fallbackInProgress = false
            }
        }
    }

    /** Keeps an error for Settings → About → Diagnostics (see [PlaybackErrorRecord] for what's left out). */
    private fun logError(
        code: String,
        error: Throwable,
        plan: StreamPlan?,
        outcome: ErrorOutcome,
        nextTier: PlaybackTier? = null,
        nextContainer: String? = null,
    ) {
        val record = PlaybackErrorRecord.of(
            System.currentTimeMillis(), code, error, plan, controller.audioIndex, outcome, nextTier, nextContainer,
        )
        app.appScope.launch(Dispatchers.IO) { app.playbackErrors.add(record) }
    }

    override fun onFatalError(error: Media3Error, plan: StreamPlan, positionMs: Long) {
        Log.w(TAG, "Player error ${error.errorCodeName} at ${plan.tier} (${plan.hlsContainer})", error)
        if (!streamIsCurrent(plan)) return
        // Broke in its last seconds (seen: Media3's fMP4 extractor on an HLS stream's final segment):
        // finish it as if it ended, so the next episode or "More like this" follows.
        val durationMs = controller.player.duration.takeIf { it > 0 } ?: ((plan.runTimeTicks ?: 0L) / 10_000)
        if (FallbackPolicy.isNearEnd(positionMs, durationMs)) {
            Log.w(TAG, "Error ${positionMs}ms into ${durationMs}ms: treated as the end")
            logError(error.errorCodeName, error, plan, ErrorOutcome.TREATED_AS_END)
            controller.treatErrorAsEnd()
            onEnded()
            return
        }
        // The TV refused a codec that manual mode forced through: same stream, decoded instead.
        if (!fallbackInProgress) {
            controller.decodeFailedPassthrough(error)?.let { decoding ->
                logError(error.errorCodeName, error, plan, ErrorOutcome.AUDIO_DECODED)
                audioSettings = decoding
                refreshSessionPolicy()
                fallbackInProgress = true
                renegotiate(notice = "Passthrough didn't work, so this audio is decoded instead")
                return
            }
        }
        val currentContainer = plan.hlsContainer ?: DeviceProfileBuilder.DEFAULT_HLS_CONTAINER
        val step = FallbackPolicy.onError(error.errorCode, plan.tier, currentContainer)
        if (step == null || fallbackInProgress) {
            logError(error.errorCodeName, error, plan, ErrorOutcome.SHOWN)
            val text = PlayerErrorText.of(
                errorCode = error.errorCode,
                codeName = error.errorCodeName,
                httpStatus = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode,
                serverUnreachable = app.health.unreachable.value,
                fallbackExhausted = FallbackPolicy.qualifies(error.errorCode),
            )
            _state.update { it.copy(error = text, segment = SegmentUi.None) }
            return
        }
        fallbackInProgress = true
        if (FallbackPolicy.isContainerError(error.errorCode)) containerStep = step
        logError(error.errorCodeName, error, plan, ErrorOutcome.RETRIED, step.tier, step.hlsContainer)
        val notice = if (step.tier == plan.tier && step.hlsContainer != plan.hlsContainer) {
            "Switched stream format"
        } else {
            "Switched to compatibility mode"
        }
        renegotiate(tier = step.tier, hlsContainer = step.hlsContainer, notice = notice)
    }

    override fun onEnded() {
        // Ended before we know what's next (resumed right at the end, say): decide once we do.
        val extras = extrasJob?.takeIf { it.isActive }
        if (extras == null) return afterEnd()
        viewModelScope.launch {
            extras.join()
            if (extrasJob === extras) afterEnd()
        }
    }

    private fun afterEnd() {
        val command = segments?.onEnded()
        when {
            command != null -> run(command, auto = true)
            next == null -> showPostPlay(ended = true)
            else -> _state.update { it.copy(finished = true) }
        }
    }

    override fun onCleared() {
        // Browse screens reload progress and Continue Watching once the server has the stop.
        controller.release(onReported = { app.userData.bump() })
    }

    private fun resumePosition(item: BaseItemDto): Long {
        val ticks = item.userData?.playbackPositionTicks ?: 0L
        val runtime = item.runTimeTicks ?: 0L
        // Nearly finished counts as watched: start over.
        if (runtime > 0 && ticks > runtime * 95 / 100) return 0
        return ticks / 10_000
    }

    companion object {
        private const val TAG = "PlayerViewModel"
        private const val TICK_MS = 250L
        /** Previous within this much of the start goes to the previous item; later, it restarts this one. */
        private const val PREVIOUS_WINDOW_MS = 10_000L

        /** Debug builds: ask "still watching?" sooner (MainActivity's debug intent sets these). */
        @Volatile var debugStillWatchingEpisodes: Int? = null
        @Volatile var debugStillWatchingIdleMs: Long? = null

        @Volatile private var baseCaps: DeviceCapabilities? = null

        /**
         * Reads [DeviceCapabilities] on first use and refreshes live audio sink + HDR display
         * capabilities per playback session without re-scanning `MediaCodecList` (B11).
         */
        fun refreshCapabilities(context: Context): DeviceCapabilities {
            val prev = baseCaps
            val caps = if (prev == null) AndroidDeviceCapabilities.read(context)
            else AndroidDeviceCapabilities.refreshAudioAndHdr(context, prev)
            baseCaps = caps
            Log.i(TAG, "Device capabilities: $caps")
            return caps
        }

        @OptIn(UnstableApi::class)
        internal fun isFfmpegLibraryAvailable(): Boolean = runCatching { FfmpegLibrary.isAvailable() }.getOrDefault(false)

        internal fun audioPlaybackTag(mode: AudioPlaybackMode): String = when (mode) {
            AudioPlaybackMode.DIRECT -> "Direct"
            AudioPlaybackMode.DECODE_ON_TV -> "Decode on TV"
            AudioPlaybackMode.SERVER_TRANSCODE -> "Server transcode"
        }

        internal fun hasAudioStream(item: BaseItemDto, index: Int, mediaSourceId: String? = null): Boolean {
            val sources = item.mediaSources
            if (!sources.isNullOrEmpty()) {
                val matchingSources = if (mediaSourceId != null) {
                    sources.filter { it.id == mediaSourceId }.ifEmpty { sources }
                } else {
                    sources
                }
                return matchingSources.any { src ->
                    src.mediaStreams?.any { it.type == MediaStreamType.AUDIO && it.index == index } == true
                }
            }
            return item.mediaStreams?.any { it.type == MediaStreamType.AUDIO && it.index == index } == true
        }

        /** Title line and the episode line under it. */
        fun titles(item: BaseItemDto): Pair<String, String?> {
            if (item.type != BaseItemKind.EPISODE || item.seriesName == null) return (item.name ?: "") to null
            val s = item.parentIndexNumber
            val e = item.indexNumber
            val code = if (s != null && e != null) "S$s:E$e  " else ""
            return item.seriesName!! to "$code${item.name ?: ""}"
        }
    }
}
