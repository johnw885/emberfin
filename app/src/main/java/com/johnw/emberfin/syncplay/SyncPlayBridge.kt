package com.johnw.emberfin.syncplay

import android.util.Log
import androidx.media3.common.Player
import com.johnw.emberfin.playback.PlaybackController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.api.SendCommand

/**
 * Connects one player to the SyncPlay group: applies the group's commands at the group's time,
 * sends our own play/pause/seek (from any source: the remote, media keys, a phone) to the group,
 * and reports Buffering/Ready so the group waits for this TV. Does nothing outside a group.
 */
class SyncPlayBridge(
    private val sync: SyncPlay,
    private val controller: PlaybackController,
    private val scope: CoroutineScope,
    private val onStop: () -> Unit,
) {
    private val player get() = controller.player
    /** The play state / seek we set from a group command, so its echo isn't sent back. */
    private var expectedPlaying: Boolean? = null
    private var expectedSeekMs: Long? = null
    private var scheduled: Job? = null
    private var readyWatch: Job? = null

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!sync.inGroup || reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) return
            if (playWhenReady == expectedPlaying) return
            Log.i(TAG, "Ours: ${if (playWhenReady) "play" else "pause"}")
            if (playWhenReady) {
                // Everyone starts together at the group's time, this TV too: stay paused until the group's Unpause.
                pause()
                sync.requestUnpause()
            } else {
                expectedPlaying = false
                sync.requestPause()
            }
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (!sync.inGroup || reason != Player.DISCONTINUITY_REASON_SEEK) return
            val expected = expectedSeekMs
            expectedSeekMs = null
            if (expected != null && !SyncCommands.needsSeek(newPosition.positionMs, expected, SEEK_ECHO_MS)) return
            Log.i(TAG, "Ours: seek to ${newPosition.positionMs} ms")
            sync.requestSeek(newPosition.positionMs)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // Stalled while playing: the group waits for us (Ready follows once we can play again).
            if (sync.inGroup && playbackState == Player.STATE_BUFFERING && player.playWhenReady && readyWatch?.isActive != true) {
                sync.buffering(player.currentPosition, playing = true)
                awaitReady()
            }
        }
    }

    init {
        player.addListener(listener)
        scope.launch { sync.commands.collect(::apply) }
    }

    /**
     * Loads a new item through [block] (told whether we're in a group: then it loads paused) and,
     * in a group, tells the group once it can play. The paused load is ours, not a pause to send.
     */
    fun load(block: (inGroup: Boolean) -> Unit) {
        val inGroup = sync.inGroup
        if (inGroup) expectedPlaying = false
        block(inGroup)
        if (inGroup) awaitReady()
    }

    fun release() {
        scheduled?.cancel()
        readyWatch?.cancel()
        player.removeListener(listener)
    }

    private fun apply(command: SendCommand) {
        val action = SyncCommands.plan(command.command, SyncClock.epochMs(command.`when`), command.positionTicks, System.currentTimeMillis(), sync.offsetMs)
        scheduled?.cancel()
        Log.i(TAG, "Group: $action")
        when (action) {
            is SyncAction.Play -> {
                if (SyncCommands.needsSeek(player.currentPosition, action.positionMs)) seek(action.positionMs)
                if (action.delayMs <= 0) play() else scheduled = scope.launch { delay(action.delayMs); play() }
            }
            is SyncAction.Pause -> scheduled = scope.launch {
                delay(action.delayMs)
                pause()
                if (SyncCommands.needsSeek(player.currentPosition, action.positionMs, PAUSE_TOLERANCE_MS)) seek(action.positionMs)
            }
            is SyncAction.Seek -> {
                pause()
                seek(action.positionMs)
                awaitReady()
            }
            SyncAction.Stop -> onStop()
        }
    }

    /**
     * Sends Ready once the player can play (state READY), whether or not it had to buffer, and the
     * TV isn't mid refresh-rate switch (the group would start while the screen is blank).
     */
    private fun awaitReady() {
        readyWatch?.cancel()
        readyWatch = scope.launch {
            delay(READY_POLL_MS)
            while (isActive && (player.playbackState != Player.STATE_READY || controller.holdingForDisplay.value)) delay(READY_POLL_MS)
            Log.i(TAG, "Ready at ${player.currentPosition} ms, playing=${player.playWhenReady}")
            sync.ready(player.currentPosition, player.playWhenReady)
        }
    }

    private fun play() {
        expectedPlaying = true
        controller.setPlaying(true)
    }

    private fun pause() {
        expectedPlaying = false
        controller.setPlaying(false)
    }

    private fun seek(ms: Long) {
        expectedSeekMs = ms
        controller.seekTo(ms)
    }

    private companion object {
        const val TAG = "SyncPlayBridge"
        const val READY_POLL_MS = 250L
        const val SEEK_ECHO_MS = 1_500L
        const val PAUSE_TOLERANCE_MS = 500L
    }
}
