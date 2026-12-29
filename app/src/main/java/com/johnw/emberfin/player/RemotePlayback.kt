package com.johnw.emberfin.player

import com.johnw.emberfin.playback.PlaybackController
import com.johnw.emberfin.remote.RemoteControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.GeneralCommand
import org.jellyfin.sdk.model.api.GeneralCommandType
import org.jellyfin.sdk.model.api.PlayCommand
import org.jellyfin.sdk.model.api.PlayRequest
import org.jellyfin.sdk.model.api.PlaystateCommand
import org.jellyfin.sdk.model.api.PlaystateRequest

/**
 * Remote control of the player: another Jellyfin client (a phone) sending playstate commands,
 * track changes and "play next/last", plus the TV's media keys and HDMI-CEC play/pause. Each
 * counts as input for "Are you still watching?"; what it does to playback goes through [host].
 */
class RemotePlayback(
    remote: RemoteControl,
    private val controller: PlaybackController,
    scope: CoroutineScope,
    private val host: Host,
) {
    /** What remote control can do to the player that owns it. */
    interface Host {
        /** Any input: resets the "still watching?" counters. */
        fun onInput()
        /** The "still watching?" prompt is up. */
        val askingStillWatching: Boolean
        /** An item is loading: the player still holds the previous one, which nothing may start or seek. */
        val loading: Boolean
        /** A dialog, menu or panel is up, or nothing is playing yet: the skip keys do nothing. */
        val skipBlocked: Boolean
        fun stop()
        fun continueWatching()
        fun advance()
        fun previous()
        fun selectAudio(index: Int)
        fun selectSubtitle(index: Int?)
        /** Adds to the queue; false when nothing changed. */
        fun enqueue(itemIds: List<UUID>, next: Boolean): Boolean
        /** The queue changed: work out what comes next again. */
        fun onQueueChanged()
        /** A remote client changed playback: the screen shows the overlay. */
        fun ping()
    }

    init {
        scope.launch { remote.playstate.collect(::onPlaystate) }
        scope.launch { remote.commands.collect(::onCommand) }
        scope.launch { remote.enqueue.collect(::onEnqueue) }
    }

    private fun onPlaystate(request: PlaystateRequest) {
        host.onInput()
        if (host.loading && request.command !in WHILE_LOADING) return
        val player = controller.player
        when (request.command) {
            PlaystateCommand.STOP -> host.stop()
            PlaystateCommand.PAUSE -> controller.setPlaying(false)
            PlaystateCommand.UNPAUSE -> resume()
            PlaystateCommand.PLAY_PAUSE -> if (player.playWhenReady) controller.setPlaying(false) else resume()
            PlaystateCommand.SEEK -> request.seekPositionTicks?.let { controller.seekTo(it / 10_000) }
            PlaystateCommand.REWIND -> controller.seekTo(player.currentPosition - SKIP_MS)
            PlaystateCommand.FAST_FORWARD -> controller.seekTo(player.currentPosition + SKIP_MS)
            PlaystateCommand.NEXT_TRACK -> if (host.askingStillWatching) host.continueWatching() else host.advance()
            PlaystateCommand.PREVIOUS_TRACK -> host.previous()
        }
        host.ping()
    }

    /** Media keys and HDMI-CEC: input like any key, and Play answers "still watching?" like Continue. */
    fun onSessionPlayPause(play: Boolean): Boolean {
        host.onInput()
        if (host.loading) return true
        if (!play || !host.askingStillWatching) return false
        host.continueWatching()
        return true
    }

    /** Fast-forward and rewind keys: the same steps as a phone's, showing the overlay. */
    fun onSessionSkip(forward: Boolean) {
        host.onInput()
        if (host.skipBlocked) return
        controller.seekTo(controller.player.currentPosition + if (forward) SKIP_MS else -SKIP_MS)
        host.ping()
    }

    /** Unpause from a phone also answers a waiting "still watching?" prompt. */
    private fun resume() {
        if (host.askingStillWatching) host.continueWatching() else controller.setPlaying(true)
    }

    private fun onCommand(command: GeneralCommand) {
        host.onInput()
        val index = command.arguments.get("Index")?.toIntOrNull() ?: return
        when (command.name) {
            GeneralCommandType.SET_AUDIO_STREAM_INDEX -> host.selectAudio(index)
            GeneralCommandType.SET_SUBTITLE_STREAM_INDEX -> host.selectSubtitle(index.takeIf { it >= 0 })
            else -> return
        }
        host.ping()
    }

    /** "Play next" / "Play last" from another client while something plays. */
    private fun onEnqueue(request: PlayRequest) {
        if (!host.enqueue(request.itemIds.orEmpty(), next = request.playCommand == PlayCommand.PLAY_NEXT)) return
        host.onQueueChanged()
    }

    private companion object {
        const val SKIP_MS = 10_000L
        val WHILE_LOADING = setOf(PlaystateCommand.STOP, PlaystateCommand.NEXT_TRACK, PlaystateCommand.PREVIOUS_TRACK)
    }
}
