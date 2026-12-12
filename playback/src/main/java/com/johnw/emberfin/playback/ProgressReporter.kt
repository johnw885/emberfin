package com.johnw.emberfin.playback

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.HttpMethod
import org.jellyfin.sdk.api.client.extensions.sessionApi
import org.jellyfin.sdk.model.api.PlaybackOrder
import org.jellyfin.sdk.model.api.PlaybackProgressInfo
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.jellyfin.sdk.model.api.RepeatMode

/**
 * Runs jobs one at a time, in the order [submit] was called (from one thread). Reports used to be
 * one `launch` each on a multi-threaded dispatcher, so a progress report could overtake "start" or
 * land after "stopped" (the server then shows the session as playing again).
 */
class SerialQueue(private val scope: CoroutineScope, private val dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private val lock = Mutex()

    /**
     * [block] runs once everything submitted before it has finished. UNDISPATCHED takes the lock (or
     * its first-come-first-served place in line) right here on the caller's thread, which is what
     * keeps the order.
     */
    fun submit(block: suspend () -> Unit): Job =
        scope.launch(start = CoroutineStart.UNDISPATCHED) { lock.withLock { withContext(dispatcher) { block() } } }
}

/**
 * Reports `Sessions/Playing`, `/Progress` and `/Stopped` for one stream, in order, and ends the
 * server's transcode when a transcoded stream stops. Failures are logged and swallowed: a
 * reporting hiccup must never stop playback. Calls return at once; the requests run in [scope],
 * which outlives the player so the final "stopped" still goes out.
 */
class ProgressReporter(private val api: ApiClient, private val plan: StreamPlan, scope: CoroutineScope) {
    private val queue = SerialQueue(scope)

    /** Set by [stop]: later progress reports are dropped. */
    @Volatile private var stopped = false

    fun start(positionMs: Long, paused: Boolean) {
        queue.submit {
            report("start") {
                api.sessionApi.reportPlaybackStart(
                    PlaybackStartInfo(
                        canSeek = true,
                        itemId = plan.itemId,
                        mediaSourceId = plan.mediaSourceId,
                        playSessionId = plan.playSessionId,
                        audioStreamIndex = plan.audioStreamIndex,
                        subtitleStreamIndex = plan.subtitleStreamIndex,
                        isPaused = paused,
                        isMuted = false,
                        positionTicks = positionMs.toTicks(),
                        playMethod = plan.playMethod,
                        repeatMode = RepeatMode.REPEAT_NONE,
                        playbackOrder = PlaybackOrder.DEFAULT,
                    ),
                )
            }
        }
    }

    fun progress(positionMs: Long, paused: Boolean, audioIndex: Int?, subtitleIndex: Int?) {
        if (stopped) return
        queue.submit {
            report("progress") {
                api.sessionApi.reportPlaybackProgress(
                    PlaybackProgressInfo(
                        canSeek = true,
                        itemId = plan.itemId,
                        mediaSourceId = plan.mediaSourceId,
                        playSessionId = plan.playSessionId,
                        audioStreamIndex = audioIndex,
                        subtitleStreamIndex = subtitleIndex,
                        isPaused = paused,
                        isMuted = false,
                        positionTicks = positionMs.toTicks(),
                        playMethod = plan.playMethod,
                        repeatMode = RepeatMode.REPEAT_NONE,
                        playbackOrder = PlaybackOrder.DEFAULT,
                    ),
                )
            }
        }
    }

    /** The last report for this stream. [onDone] runs after it (and the encoding stop) finished, success or not. */
    fun stop(positionMs: Long, failed: Boolean = false, onDone: () -> Unit = {}) {
        stopped = true
        queue.submit {
            try {
                report("stop") {
                    api.sessionApi.reportPlaybackStopped(
                        PlaybackStopInfo(
                            itemId = plan.itemId,
                            mediaSourceId = plan.mediaSourceId,
                            playSessionId = plan.playSessionId,
                            positionTicks = positionMs.toTicks(),
                            failed = failed,
                        ),
                    )
                }
                if (plan.isTranscoding) stopEncoding()
            } finally {
                onDone()
            }
        }
    }

    /** `DELETE /Videos/ActiveEncodings` isn't in SDK 1.9.4's generated API, so it's a raw call. */
    private suspend fun stopEncoding() = report("stop-encoding") {
        api.request(
            method = HttpMethod.DELETE,
            pathTemplate = "/Videos/ActiveEncodings",
            pathParameters = emptyMap(),
            queryParameters = mapOf("deviceId" to api.deviceInfo.id, "playSessionId" to plan.playSessionId),
            requestBody = null,
        )
    }

    /** Runs on the queue's IO thread already. */
    private suspend fun report(what: String, block: suspend () -> Unit) {
        runCatching { block() }.onFailure { Log.w(TAG, "Playback $what report failed", it) }
    }

    companion object {
        private const val TAG = "ProgressReporter"
        const val PROGRESS_INTERVAL_MS = 10_000L

        /** Jellyfin ticks are 100 ns. */
        fun Long.toTicks(): Long = this * 10_000
    }
}
