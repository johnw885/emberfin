package com.johnw.emberfin.playback

import android.content.Context
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.SurfaceHolder
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.VideoRangeType
import java.util.IdentityHashMap
import java.util.Locale

/**
 * One ExoPlayer + Media3 [MediaSession] for the life of the player screen. Each [load] plays a
 * [StreamPlan] (a new item, or the same item after a fallback or a track change that needed a
 * new stream) and reports it to the server. The MediaSession is what makes the remote's
 * play/pause, stop, and next/previous keys and HDMI-CEC work.
 */
@OptIn(UnstableApi::class)
class PlaybackController(
    context: Context,
    /** The app's one queue for reports. It outlives the screen, so the final "stopped" report still goes out. */
    private val reports: SerialQueue,
    private val api: ApiClient,
    authorizationHeader: String,
    settings: PlaybackSettings,
    private val listener: Listener,
) {
    interface Listener {
        fun onFatalError(error: PlaybackException, plan: StreamPlan, positionMs: Long)
        fun onEnded()

        /**
         * Play or pause from the remote's media keys, HDMI-CEC or Google TV (through the
         * MediaSession). True = the screen handled it (Play on "Are you still watching?").
         */
        fun onSessionPlayPause(play: Boolean): Boolean = false

        /** Stop requested via MediaSession / HDMI-CEC (B14). */
        fun onSessionStop() {}

        /** Next item requested via MediaSession / HDMI-CEC (B14). */
        fun onSessionNext() {}

        /** Previous item requested via MediaSession / HDMI-CEC (B14). */
        fun onSessionPrevious() {}

        /** Fast-forward or rewind key, through the MediaSession. */
        fun onSessionSkip(forward: Boolean) {}

        /** The chosen subtitles take a while: the server is still reading them out of the video file. */
        fun onSubtitlesLate() {}

        /** The chosen subtitles couldn't be loaded, so they're off now. */
        fun onSubtitlesFailed() {}
    }

    private val main = CoroutineScope(Dispatchers.Main)
    /** The token goes to the server only, not to external subtitle hosts or redirects. */
    private val subtitleFiles = SubtitleFiles { url -> ServerDataSource.download(url, api.baseUrl, authorizationHeader) }
    private val dataSourceFactory = SubtitleFileDataSource.Factory(subtitleFiles, ServerDataSource.factory(api.baseUrl, authorizationHeader))
    /** Fetches [fetchingSubtitle], the chosen side-loaded subtitle's URL. */
    private var subtitleFetch: Job? = null
    private var fetchingSubtitle: String? = null

    /** True while the current stream is Dolby Vision profile 7: decode its HDR10 base layer only. */
    @Volatile private var dvBaseLayerOnly = false

    private val codecSelector = MediaCodecSelector { mimeType, secure, tunneling ->
        val mime = if (dvBaseLayerOnly && mimeType == MimeTypes.VIDEO_DOLBY_VISION) MimeTypes.VIDEO_H265 else mimeType
        MediaCodecUtil.getDecoderInfos(mime, secure, tunneling)
    }

    private val audioOutputMode = settings.audioOutputMode
    private val ffmpegAudioEnabled = settings.ffmpegAudioEnabled
    private val deviceCaps = AndroidDeviceCapabilities.read(context)
    private val audioAttributes =
        AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
    /** The audio settings in use: the user's, plus what [decodeFailedPassthrough] learned. */
    @Volatile private var audioSettings = settings
    private var audioPolicy: AudioTrackPolicy = newAudioPolicy()

    private fun newAudioPolicy() = AudioTrackPolicy.from(
        settings = audioSettings,
        caps = deviceCaps,
        ffmpegAvailable = ffmpegAudioEnabled &&
            runCatching { androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable() }.getOrDefault(false),
    )

    /** How much later the sound plays than the picture; negative = earlier. Works at once. */
    @Volatile var audioDelayMs: Int = TimingRange.AUDIO_DELAY.clean(settings.audioDelayMs)
        set(value) { field = TimingRange.AUDIO_DELAY.clean(value) }

    /** How much later subtitles show than the file says; negative = earlier. */
    @Volatile var subtitleOffsetMs: Int = 0
        private set
    private var subtitleRefresh: Job? = null

    private val burnInStyledSubtitles = settings.burnInStyledSubtitles

    private val renderersFactory = object : DefaultRenderersFactory(context) {
        override fun buildTextRenderers(
            context: Context,
            output: TextOutput,
            outputLooper: Looper,
            extensionRendererMode: Int,
            out: ArrayList<Renderer>,
        ) {
            val built = ArrayList<Renderer>()
            super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, built)
            built.mapTo(out) { OffsetTextRenderer(it) { subtitleOffsetMs } }
        }

        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean,
        ): AudioSink = DelayedAudioSink(outputSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)) { audioDelayMs }

        private fun outputSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean,
        ): AudioSink {
            if (audioOutputMode == AudioOutputMode.DECODE_PCM) {
                @Suppress("DEPRECATION")
                return DefaultAudioSink.Builder()
                    .setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .build()
            }
            if (audioOutputMode == AudioOutputMode.MANUAL) {
                // Without a context the sink takes these capabilities as they are, not the TV's.
                @Suppress("DEPRECATION")
                val sink = DefaultAudioSink.Builder()
                    .setAudioCapabilities(ManualPassthrough.capabilities(settings.passthroughCodecs, audioAttributes))
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .build()
                return ManualAudioSink(sink) { audioSettings.failedPassthrough }
            }
            return DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                .build()
        }
    }.apply {
        setEnableDecoderFallback(true)
        setMediaCodecSelector(codecSelector)
        setExtensionRendererMode(
            when {
                !ffmpegAudioEnabled -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
                audioOutputMode == AudioOutputMode.DECODE_PCM -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                else -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            },
        )
    }

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setRenderersFactory(renderersFactory)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory, EmberfinExtractorsFactory()))
        .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(10_000)
        .build()

    /**
     * What the MediaSession drives: the player, with play/pause/stop/next/previous/skip going through
     * [listener] so media keys follow the screen's rules (the refresh-rate wait, "Are you still watching?").
     * The player only ever holds one item, so it never offers next/previous itself, and Media3
     * drops the key for a command that isn't available: they're added here.
     */
    private val sessionPlayer = object : ForwardingPlayer(player) {
        override fun play() = onSessionPlayPause(play = true)
        override fun pause() = onSessionPlayPause(play = false)
        override fun setPlayWhenReady(playWhenReady: Boolean) = onSessionPlayPause(playWhenReady)
        override fun stop() = listener.onSessionStop()
        override fun seekToNext() = listener.onSessionNext()
        override fun seekToNextMediaItem() = listener.onSessionNext()
        override fun seekToPrevious() = listener.onSessionPrevious()
        override fun seekToPreviousMediaItem() = listener.onSessionPrevious()
        override fun seekForward() = listener.onSessionSkip(forward = true)
        override fun seekBack() = listener.onSessionSkip(forward = false)

        override fun getAvailableCommands(): Player.Commands = withNextPrevious(super.getAvailableCommands())
        override fun isCommandAvailable(command: Int): Boolean =
            command in NEXT_PREVIOUS_COMMANDS || super.isCommandAvailable(command)

        /** Follows each listener and corrects the commands it was just told about. */
        private val corrections = IdentityHashMap<Player.Listener, Player.Listener>()

        override fun addListener(listener: Player.Listener) {
            super.addListener(listener)
            if (listener in corrections) return
            val correction = object : Player.Listener {
                override fun onAvailableCommandsChanged(availableCommands: Player.Commands) =
                    listener.onAvailableCommandsChanged(withNextPrevious(availableCommands))
            }
            corrections[listener] = correction
            super.addListener(correction)
        }

        override fun removeListener(listener: Player.Listener) {
            super.removeListener(listener)
            corrections.remove(listener)?.let { super.removeListener(it) }
        }

        private fun withNextPrevious(commands: Player.Commands): Player.Commands =
            commands.buildUpon().addAll(*NEXT_PREVIOUS_COMMANDS).build()
    }

    private val mediaSession: MediaSession = MediaSession.Builder(context, sessionPlayer)
        .setId("emberfin-${sessionCounter++}")
        .build()

    private val _cues = MutableStateFlow<List<Cue>>(emptyList())
    val cues: StateFlow<List<Cue>> = _cues.asStateFlow()

    var plan: StreamPlan? = null
        private set
    var audioIndex: Int? = null
        private set
    var subtitleIndex: Int? = null
        private set

    private var reporter: ProgressReporter? = null
    private var started = false
    private var audioApplied = false
    private var subtitleApplied = false
    private var progressJob: Job? = null
    private var released = false
    /** The current stream's error came in its last seconds and the player treats it as the end. */
    private var errorIsEnd = false

    private val frameRateMode = settings.frameRateMode
    private var videoFrameRate: Float? = null

    private val displays = context.getSystemService(DisplayManager::class.java)
    /** Set while playback waits for the TV to finish a refresh-rate switch (see [holdForDisplaySwitch]). */
    private var displayHold: Job? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var holdTargetMode: Int = 0
    /** Whether playback starts when the hold ends: it was playing (or Play was pressed during the hold). */
    private var resumeAfterHold = false
    private val _holdingForDisplay = MutableStateFlow(false)
    /** True while playback waits for the TV's refresh-rate switch. */
    val holdingForDisplay: StateFlow<Boolean> = _holdingForDisplay.asStateFlow()

    private val _displayMode = MutableStateFlow(0)
    /**
     * ALWAYS mode: the display mode the player's window should ask for (0 = no preference). The
     * screen sets it as the window's `preferredDisplayModeId`, which switches straight away.
     * (`Surface.setFrameRate` only switched once frames were flowing, so the TV's re-sync blank
     * swallowed the first seconds of playback.)
     */
    val preferredDisplayMode: StateFlow<Int> = _displayMode.asStateFlow()

    init {
        // ALWAYS is done by us through the window (see applyFrameRate), so ExoPlayer's own switching is off.
        player.videoChangeFrameRateStrategy = when (frameRateMode) {
            FrameRateMode.SEAMLESS -> C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
            FrameRateMode.OFF, FrameRateMode.ALWAYS -> C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
        }
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
                val streamRate = plan?.streams?.firstOrNull { it.type == MediaStreamType.VIDEO }?.let { it.realFrameRate ?: it.averageFrameRate }
                videoFrameRate = FrameRatePolicy.target(format.frameRate, streamRate)
                Log.i(TAG, "Video ${format.width}x${format.height} @ ${format.frameRate} fps (stream $streamRate), mode $frameRateMode")
                applyFrameRate()
            }
        })
        val preferredMimes = when (audioOutputMode) {
            AudioOutputMode.OPTICAL_AC3 -> arrayOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3_JOC, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_AAC)
            else -> arrayOf(
                MimeTypes.AUDIO_E_AC3_JOC,
                MimeTypes.AUDIO_E_AC3,
                MimeTypes.AUDIO_TRUEHD,
                MimeTypes.AUDIO_DTS_HD,
                MimeTypes.AUDIO_DTS,
                MimeTypes.AUDIO_AC3,
                MimeTypes.AUDIO_AAC,
            )
        }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioMimeTypes(*preferredMimes)
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> if (!started) onStarted()
                    Player.STATE_ENDED -> listener.onEnded()
                    Player.STATE_IDLE, Player.STATE_BUFFERING -> Unit
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (tracks.isEmpty) return
                if (!audioApplied && tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
                    audioApplied = applyAudio(audioIndex)
                }
                if (!subtitleApplied) {
                    subtitleApplied = applySubtitle(subtitleIndex)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) = reportProgressNow()

            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) reportProgressNow()
            }

            override fun onCues(cueGroup: CueGroup) {
                _cues.value = cueGroup.cues
            }

            override fun onPlayerError(error: PlaybackException) {
                val current = plan ?: return
                listener.onFatalError(error, current, player.currentPosition)
            }
        })
    }

    /** The player screen's SurfaceView holder. */
    fun attachSurface(holder: SurfaceHolder) {
        player.setVideoSurfaceHolder(holder)
    }

    fun detachSurface(holder: SurfaceHolder) {
        player.clearVideoSurfaceHolder(holder)
    }

    private fun applyFrameRate() {
        if (frameRateMode != FrameRateMode.ALWAYS) return
        val rate = videoFrameRate ?: return
        val display = displays?.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        val current = display.mode.info()
        val target = FrameRatePolicy.pickMode(display.supportedModes.map { it.info() }, current, rate) ?: return
        if (target != current.id) holdForDisplaySwitch(target)
        _displayMode.value = target
        Log.i(TAG, "Display mode $target for $rate fps (always; display at ${current.refreshRate} Hz, mode ${current.id})")
    }

    private fun Display.Mode.info() = DisplayModeInfo(modeId, physicalWidth, physicalHeight, refreshRate)

    /**
     * A refresh-rate switch blanks the TV for a second or two (HDMI re-sync), and whatever plays
     * meanwhile is lost: the first lines of dialogue, and the receiver may miss the start of the
     * Dolby bitstream. So playback waits for the switch, then a moment for the TV, then starts.
     * Gives up waiting after [FrameRatePolicy.SWITCH_TIMEOUT_MS] (the TV may refuse the mode).
     * Runs for a paused load too: then it stays paused afterwards.
     * If [targetMode] changes mid-hold, the wait restarts for the new mode while preserving resume state (B19d).
     */
    private fun holdForDisplaySwitch(targetMode: Int) {
        if (displayHold != null) {
            if (holdTargetMode == targetMode) return
            val keepResume = resumeAfterHold || player.playWhenReady
            endDisplayHold(resume = false)
            resumeAfterHold = keepResume
        } else {
            resumeAfterHold = player.playWhenReady
        }
        val dm = displays ?: return
        holdTargetMode = targetMode
        if (player.playWhenReady) player.playWhenReady = false
        _holdingForDisplay.value = true
        val started = System.currentTimeMillis()
        var changedAt: Long? = null
        val l = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY || changedAt != null) return
                if (dm.getDisplay(displayId)?.mode?.modeId == targetMode) changedAt = System.currentTimeMillis()
            }
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
        }
        displayListener = l
        dm.registerDisplayListener(l, Handler(Looper.getMainLooper()))
        Log.i(TAG, "Holding playback for the display's refresh-rate switch (mode $targetMode)")
        displayHold = main.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                val changed = changedAt
                if (changed != null && now - changed >= FrameRatePolicy.SETTLE_MS) break
                if (changed == null && now - started >= FrameRatePolicy.SWITCH_TIMEOUT_MS) break
                delay(100)
            }
            val switched = changedAt?.let { "switched after ${it - started} ms" } ?: "didn't switch"
            Log.i(TAG, "Display $switched; ${if (resumeAfterHold) "playing" else "ready"} after ${System.currentTimeMillis() - started} ms")
            endDisplayHold(resume = resumeAfterHold)
        }
    }

    private fun endDisplayHold(resume: Boolean) {
        displayListener?.let { displays?.unregisterDisplayListener(it) }
        displayListener = null
        holdTargetMode = 0
        val hold = displayHold ?: return
        displayHold = null
        hold.cancel()
        _holdingForDisplay.value = false
        if (resume && !released) player.playWhenReady = true
    }

    /** Plays [plan] from [startMs], ending the previous stream's reporting first. */
    fun load(plan: StreamPlan, startMs: Long, title: String, subtitle: String? = null, playWhenReady: Boolean = true) {
        endDisplayHold(resume = false)
        finishReporting(failed = false)
        subtitleRefresh?.cancel()
        this.plan = plan
        dvBaseLayerOnly = DolbyVisionPolicy.decodeBaseLayerOnly(plan)
        audioIndex = plan.audioStreamIndex
        subtitleIndex = plan.subtitleStreamIndex?.takeIf { it >= 0 }
        reporter = ProgressReporter(api, plan, reports)
        started = false
        audioApplied = false
        subtitleApplied = false
        errorIsEnd = false
        _cues.value = emptyList()
        fetchSubtitle(missingSubtitleFile(subtitleIndex))

        val subtitles = plan.externalSubtitles.map { s ->
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(s.url))
                .setId(TrackMapper.sideLoadedId(s.index))
                .setMimeType(s.mimeType)
                .setLanguage(s.language)
                .setLabel(s.label)
                .build()
        }
        val item = MediaItem.Builder()
            .setUri(plan.url)
            .setMediaId(plan.itemId.toString())
            .setMimeType(if (plan.isTranscoding) MimeTypes.APPLICATION_M3U8 else null)
            .setSubtitleConfigurations(subtitles)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).build())
            .build()
        // Text stays off until our own choice is applied, so ExoPlayer never auto-picks a forced track.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverrides()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        player.setMediaItem(item, startMs)
        player.playWhenReady = playWhenReady
        player.prepare()
    }

    /**
     * The audio settings to go on with when [error] is the TV refusing a codec that MANUAL mode
     * forced through: from the next [load] it's decoded instead. Null = some other error.
     */
    fun decodeFailedPassthrough(error: PlaybackException): PlaybackSettings? {
        val mime = (error as? ExoPlaybackException)?.rendererFormat?.sampleMimeType ?: player.audioFormat?.sampleMimeType
        val failed = FallbackPolicy.failedPassthrough(error.errorCode, mime, audioSettings)
        if (failed.isEmpty()) return null
        Log.w(TAG, "Passthrough of $mime failed: decoding it instead")
        audioSettings = audioSettings.copy(failedPassthrough = audioSettings.failedPassthrough + failed)
        audioPolicy = newAudioPolicy()
        return audioSettings
    }

    /** Switches audio inside the current stream. False = the stream doesn't carry it or requires server transcode; renegotiate. */
    fun selectAudio(index: Int): Boolean {
        val current = plan ?: return false
        val stream = current.streams.firstOrNull { it.type == MediaStreamType.AUDIO && it.index == index }
        val requiresServerTranscode = stream != null && audioPolicy.playbackMode(stream) == AudioPlaybackMode.SERVER_TRANSCODE
        if (TrackMapper.audio(current, index, requiresServerTranscode) is TrackTarget.Renegotiate) return false
        // Kept only once it applies: until then the old track is what's playing.
        if (!applyAudio(index)) return false
        audioIndex = index
        reportProgressNow()
        return true
    }

    /** Switches subtitles (null = off). False = needs a new stream (burn-in or HLS). */
    fun selectSubtitle(index: Int?): Boolean {
        val current = plan ?: return false
        if (TrackMapper.subtitle(current, index, burnInStyledSubtitles) is TrackTarget.Renegotiate) return false
        if (!applySubtitle(index)) return false
        subtitleIndex = index
        reportProgressNow()
        return true
    }

    private fun applyAudio(index: Int?): Boolean {
        val current = plan ?: return false
        if (index == null) return true
        val target = TrackMapper.audio(current, index) as? TrackTarget.Embedded ?: return false
        val stream = current.streams.firstOrNull { it.type == MediaStreamType.AUDIO && it.index == index }
        val groups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        val matched = TrackMapper.matchEmbeddedGroup(
            stream, target.ordinal, groups.map { it.toTrackInfo() }, current.embeddedCount(MediaStreamType.AUDIO),
        )
        val group = matched?.let { groups.getOrNull(it) } ?: return false
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
            .build()
        return true
    }

    private fun applySubtitle(index: Int?): Boolean {
        val current = plan ?: return false
        val groups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        val group = when (val target = TrackMapper.subtitle(current, index, burnInStyledSubtitles)) {
            TrackTarget.Off, TrackTarget.BurnedIn -> null
            is TrackTarget.SideLoaded -> groups.firstOrNull { g -> g.getTrackFormat(0).id?.endsWith(target.id) == true }
            is TrackTarget.Embedded -> {
                val stream = current.streams.firstOrNull { it.type == MediaStreamType.SUBTITLE && it.index == index }
                val embeddedGroups = groups.filterNot { g -> g.getTrackFormat(0).id?.contains("jf-sub-") == true }
                val matched = TrackMapper.matchEmbeddedGroup(
                    stream, target.ordinal, embeddedGroups.map { it.toTrackInfo() }, current.embeddedCount(MediaStreamType.SUBTITLE),
                )
                matched?.let { embeddedGroups.getOrNull(it) }
            }
            TrackTarget.Renegotiate -> return false
        }
        // Not in the stream after all: leave what's showing alone.
        if (group == null && index != null && current.burnedSubtitleIndex != index) return false
        // Its file isn't here yet: off until it is (see [SubtitleFiles]), then this runs again.
        val missing = missingSubtitleFile(index)
        fetchSubtitle(missing)
        val params = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
        if (group == null || missing != null) {
            params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
        }
        player.trackSelectionParameters = params.build()
        if (group == null || missing != null) _cues.value = emptyList()
        return true
    }

    /** The side-loaded file of subtitle [index] that still has to be fetched; null when there's nothing to fetch. */
    private fun missingSubtitleFile(index: Int?): ExternalSubtitle? =
        plan?.externalSubtitles?.firstOrNull { it.index == index }?.takeIf { subtitleFiles[it.url] == null }

    /** Fetches [file] and then shows it, if it's still the one chosen. Null stops a fetch that's under way. */
    private fun fetchSubtitle(file: ExternalSubtitle?) {
        if (file != null && file.url == fetchingSubtitle && subtitleFetch?.isActive == true) return
        subtitleFetch?.cancel()
        fetchingSubtitle = file?.url
        if (file == null) return
        subtitleFetch = main.launch {
            val late = launch {
                delay(SUBTITLE_LATE_MS)
                listener.onSubtitlesLate()
            }
            val loaded = subtitleFiles.load(file.url)
            late.cancel()
            when {
                // Another stream by now, with other subtitles.
                plan?.externalSubtitles?.firstOrNull { it.index == subtitleIndex }?.url != file.url -> Unit
                // Before ExoPlayer lists the track this does nothing: onTracksChanged applies it.
                loaded -> applySubtitle(subtitleIndex)
                else -> {
                    subtitleIndex = null
                    listener.onSubtitlesFailed()
                    reportProgressNow()
                }
            }
        }
    }

    private fun StreamPlan.embeddedCount(type: MediaStreamType): Int = streams.count { it.type == type && !it.isExternal }

    private fun Tracks.Group.toTrackInfo(): ExoTrackInfo {
        val f = getTrackFormat(0)
        // Subtitles parsed while loading all say "Media3 cues"; what they were is in `codecs`.
        val mime = if (f.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) f.codecs else f.sampleMimeType
        return ExoTrackInfo(
            id = f.id,
            language = f.language,
            mimeType = mime,
            channelCount = f.channelCount.takeIf { it > 0 } ?: 0,
            label = f.label,
        )
    }

    /** Playing, or about to: also while buffering, and during the refresh-rate wait of a stream that will play. */
    val wantsToPlay: Boolean get() = if (displayHold != null) resumeAfterHold else player.playWhenReady

    fun togglePlayPause() {
        // A press during the refresh-rate wait means "play now".
        if (displayHold != null) return endDisplayHold(resume = true)
        // At the end the player still "wants to play": a press there starts over.
        setPlaying(player.playbackState == Player.STATE_ENDED || !player.playWhenReady)
    }

    private fun onSessionPlayPause(play: Boolean) {
        if (released) return
        val handled = listener.onSessionPlayPause(play)
        val action = SessionPlayPolicy.decide(play, holdingForDisplay = displayHold != null, handledByScreen = handled)
        resumeAfterHold = SessionPlayPolicy.resumeAfterHold(resumeAfterHold, action)
        when (action) {
            SessionPlayAction.HANDLED, SessionPlayAction.KEEP_WAITING -> Unit
            SessionPlayAction.CANCEL_HOLD -> endDisplayHold(resume = false)
            SessionPlayAction.PLAY -> setPlaying(true)
            SessionPlayAction.PAUSE -> setPlaying(false)
        }
    }

    fun setPlaying(playing: Boolean) {
        if (displayHold != null) endDisplayHold(resume = playing)
        if (playing && player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.playWhenReady = playing
    }

    fun seekTo(positionMs: Long) {
        val duration = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        player.seekTo(positionMs.coerceIn(0, duration))
    }

    /**
     * Shows subtitles [offsetMs] later (negative: earlier). Later also needs lines that were already
     * dropped, so once the presses stop the player seeks to where it is, which reads them again.
     */
    fun setSubtitleOffset(offsetMs: Int) {
        val offset = TimingRange.SUBTITLE_OFFSET.clean(offsetMs)
        val later = offset > subtitleOffsetMs
        subtitleOffsetMs = offset
        if (!later) return
        subtitleRefresh?.cancel()
        subtitleRefresh = main.launch {
            delay(SUBTITLE_REFRESH_MS)
            val showing = player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING
            if (!showing || subtitleIndex == null || plan?.burnedSubtitleIndex != null) return@launch
            // The sound restarts at the seek position, so go to where the sound is, not the picture.
            seekTo(player.currentPosition - audioDelayMs.coerceAtLeast(0))
        }
    }

    /** Another title comes next: its subtitles start on time. */
    fun resetSubtitleOffset() {
        subtitleRefresh?.cancel()
        subtitleOffsetMs = 0
    }

    private fun onStarted() {
        started = true
        val r = reporter ?: return
        r.start(player.currentPosition, paused = !wantsToPlay)
        progressJob?.cancel()
        progressJob = main.launch {
            while (isActive) {
                delay(ProgressReporter.PROGRESS_INTERVAL_MS)
                reportProgressNow()
            }
        }
    }

    private fun reportProgressNow() {
        val r = reporter ?: return
        if (!started || released) return
        // Buffering isn't a pause: other clients would show one that nobody asked for.
        val paused = !wantsToPlay || player.playbackState == Player.STATE_ENDED
        r.progress(player.currentPosition, paused = paused, audioIndex = audioIndex, subtitleIndex = subtitleIndex ?: -1)
    }

    private fun finishReporting(failed: Boolean, onReported: () -> Unit = {}) {
        progressJob?.cancel()
        val r = reporter ?: return
        reporter = null
        if (!started) {
            r.cancelTranscode()
            return
        }
        r.stop(player.currentPosition, failed, onReported)
    }

    /**
     * The player error that just came in was in the stream's last seconds and is being handled as
     * its end: the final report then isn't marked failed (the server skips saving watched state
     * and the resume point for a failed playback).
     */
    fun treatErrorAsEnd() {
        errorIsEnd = true
    }

    /**
     * Stops playback; the final report leaves the resume point on the server. [onReported] runs
     * once that report is done (not at all when nothing was played), so browse screens can reload
     * Continue Watching and progress.
     */
    fun release(onReported: () -> Unit = {}) {
        if (released) return
        finishReporting(failed = player.playerError != null && !errorIsEnd, onReported = onReported)
        released = true
        endDisplayHold(resume = false)
        _displayMode.value = 0
        mediaSession.release()
        player.release()
        main.cancel()
    }

    private companion object {
        const val TAG = "PlaybackController"
        /** Presses on the subtitle timing control closer together than this count as one change. */
        const val SUBTITLE_REFRESH_MS = 400L
        /** Subtitles that take longer than this to arrive are worth a word on screen. */
        const val SUBTITLE_LATE_MS = 4_000L
        var sessionCounter = 0
        val NEXT_PREVIOUS_COMMANDS = intArrayOf(
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        )
    }
}

/** Dolby Vision streams the player decodes as plain HEVC (their HDR10 base layer). Pure, so it's unit-tested. */
object DolbyVisionPolicy {
    private val VIDEO_TRANSCODE_REASONS = setOf(
        "videocodecnotsupported",
        "videoresolutionnotsupported",
        "videobitratenotsupported",
        "videoframeratenotsupported",
        "videolevelnotsupported",
        "videoprofilenotsupported",
        "videorangetypenotsupported",
        "videorangenotsupported",
        "containerbitrateexceedslimit",
        "anamorphicvideonotsupported",
        "interlacedvideonotsupported",
        "refframesnotsupported",
        "subtitlecodecnotsupported",
    )

    /**
     * Profile 7 (dual layer). No TV decoder handles its enhancement layer properly, and the server
     * can only get rid of it with a full software transcode, so we direct-play (or copy video in a
     * direct-stream remux) and let the HEVC decoder skip the enhancement-layer NAL units: the
     * picture is the HDR10 base layer.
     */
    fun decodeBaseLayerOnly(range: VideoRangeType?): Boolean =
        range == VideoRangeType.DOVI_WITH_EL || range == VideoRangeType.DOVI_WITH_ELHDR10_PLUS

    /**
     * True when [plan] plays a Profile 7 stream whose video track is NOT re-encoded (covers both
     * Direct Play and Direct Stream video-copy remuxes — B2).
     */
    fun decodeBaseLayerOnly(plan: StreamPlan): Boolean {
        val range = plan.streams.firstOrNull { it.type == MediaStreamType.VIDEO }?.videoRangeType
        if (!decodeBaseLayerOnly(range)) return false
        return !isVideoReencoded(plan)
    }

    fun isVideoReencoded(plan: StreamPlan): Boolean {
        if (plan.playMethod != PlayMethod.TRANSCODE) return false
        if (plan.tier == PlaybackTier.TRANSCODE) return true
        if (plan.burnedSubtitleIndex != null) return true
        val reasons = StreamInfoText.queryParam(plan.url, "TranscodeReasons")
            ?.split(',')
            ?.map { it.trim().lowercase(Locale.ROOT) }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        return reasons.any { it in VIDEO_TRANSCODE_REASONS }
    }
}

/** Which refresh rate to ask the display for. Pure, so it's unit-tested. */
object FrameRatePolicy {
    /**
     * The decoder's [formatRate] when the container states one, otherwise the server's [streamRate]
     * (Jellyfin's RealFrameRate). Null when neither is known or the value is implausible.
     */
    fun target(formatRate: Float, streamRate: Float?): Float? =
        formatRate.takeIf { it in 1f..240f } ?: streamRate?.takeIf { it in 1f..240f }

    /**
     * The display mode for a [videoRate] fps video: one at the current resolution whose refresh
     * rate is the video's or a whole multiple of it. Keeps the [current] mode when it already fits
     * (30 fps on 60 Hz: no blank); otherwise the highest fitting rate up to the current one
     * (59.94 Hz for 29.97 fps, 23.976 Hz for film). Null = no mode fits, leave the display alone.
     */
    fun pickMode(modes: List<DisplayModeInfo>, current: DisplayModeInfo, videoRate: Float): Int? {
        if (videoRate <= 0f) return null
        val fitting = modes.filter { it.width == current.width && it.height == current.height && fits(it.refreshRate, videoRate) }
        if (fitting.isEmpty()) return null
        if (fitting.any { it.id == current.id }) return current.id
        return (fitting.filter { it.refreshRate <= current.refreshRate + 0.01f }.maxByOrNull { it.refreshRate }
            ?: fitting.minBy { it.refreshRate }).id
    }

    private fun fits(displayRate: Float, videoRate: Float): Boolean {
        val ratio = displayRate / videoRate
        val whole = kotlin.math.round(ratio)
        return whole >= 1f && kotlin.math.abs(ratio - whole) / whole <= 0.0005f
    }

    /** After the display reports the new mode, the TV still needs this long to show a picture. */
    const val SETTLE_MS = 1_500L
    /** No mode change by then: the TV refused the mode, so play anyway. */
    const val SWITCH_TIMEOUT_MS = 4_000L
}

/** A display mode, as plain data so [FrameRatePolicy] can be unit-tested. */
data class DisplayModeInfo(val id: Int, val width: Int, val height: Int, val refreshRate: Float)
