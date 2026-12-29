package com.johnw.emberfin.playback

import com.johnw.emberfin.data.runCatchingCancellable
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
import java.util.concurrent.atomic.AtomicReference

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
 * Keeps only the newest value while one is waiting to be handled. [offer] says whether the caller
 * must schedule a job (none is pending); that job's [take] gets the newest value offered so far.
 * So a slow server sees one progress report per free slot, never a backlog of stale ones.
 */
class Latest<T : Any> {
    private val pending = AtomicReference<T?>(null)

    /** Stores [value] in place of any older one; true when no job is pending for it yet. */
    fun offer(value: T): Boolean = pending.getAndSet(value) == null

    /** The newest value, which is then gone (null when there's none). */
    fun take(): T? = pending.getAndSet(null)
}

/**
 * Reports `Sessions/Playing`, `/Progress` and `/Stopped` for one stream, in order, and ends the
 * server's transcode when a transcoded stream stops. Failures are logged and swallowed: a
 * reporting hiccup must never stop playback. Calls return at once; the requests run on [queue],
 * whose scope outlives the player so the final "stopped" still goes out. All streams share one
 * queue: with one each, "stopped" for the old stream (slow, as the server ends its transcode) landed
 * after "start" for the new one, and the server showed nothing playing until the next progress report.
 */
class ProgressReporter(private val api: ApiClient, private val plan: StreamPlan, private val queue: SerialQueue) {
    /** Set by [stop]: later progress reports are dropped. */
    @Volatile private var stopped = false

    private data class Progress(val positionMs: Long, val paused: Boolean, val audioIndex: Int?, val subtitleIndex: Int?)
    /** Progress waiting for its queue job: while one waits (the server is slow), newer reports replace it. */
    private val progress = Latest<Progress>()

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
        if (!progress.offer(Progress(positionMs, paused, audioIndex, subtitleIndex))) return
        queue.submit {
            // The newest position by now, not necessarily this call's.
            val p = progress.take() ?: return@submit
            report("progress") {
                api.sessionApi.reportPlaybackProgress(
                    PlaybackProgressInfo(
                        canSeek = true,
                        itemId = plan.itemId,
                        mediaSourceId = plan.mediaSourceId,
                        playSessionId = plan.playSessionId,
                        audioStreamIndex = p.audioIndex,
                        subtitleStreamIndex = p.subtitleIndex,
                        isPaused = p.paused,
                        isMuted = false,
                        positionTicks = p.positionMs.toTicks(),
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

    /** Cancels an active server transcode when playback tears down before [start] was ever reached. */
    fun cancelTranscode() {
        stopped = true
        if (!plan.isTranscoding) return
        queue.submit {
            stopEncoding()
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
        runCatchingCancellable { block() }.onFailure { Log.w(TAG, "Playback $what report failed", it) }
    }

    companion object {
        private const val TAG = "ProgressReporter"
        const val PROGRESS_INTERVAL_MS = 10_000L

        /** Jellyfin ticks are 100 ns. */
        fun Long.toTicks(): Long = this * 10_000
    }
}
