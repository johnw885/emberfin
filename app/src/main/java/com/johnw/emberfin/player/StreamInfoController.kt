package com.johnw.emberfin.player

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import com.johnw.emberfin.playback.PlaybackController
import com.johnw.emberfin.playback.StreamFacts
import com.johnw.emberfin.playback.StreamInfoText
import com.johnw.emberfin.playback.StreamPlan
import com.johnw.emberfin.playback.StreamStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.sessionApi
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.TranscodingInfo

/**
 * The player's stream-info panel (long-press OK or Info): what plays and how, from the plan, the
 * player and (while transcoding) the server's own view. Refreshed every second only while open.
 */
class StreamInfoController(
    private val controller: PlaybackController,
    private val api: ApiClient,
    private val scope: CoroutineScope,
) {
    private val _rows = MutableStateFlow<List<Pair<String, String>>?>(null)
    /** The panel's rows while it's open, else null. */
    val rows: StateFlow<List<Pair<String, String>>?> = _rows.asStateFlow()
    private val streamStats = StreamStats().also { it.attachTo(controller.player) }
    private var job: Job? = null
    @Volatile private var sessionsForbidden = false

    fun toggle() = if (job != null) close() else open()

    fun resetStats() {
        streamStats.reset()
    }

    private fun open() {
        job = scope.launch {
            var server: TranscodingInfo? = null
            var shown: StreamPlan? = null
            var tick = 0
            while (isActive) {
                val plan = controller.plan
                if (plan !== shown) {
                    // Another stream: what the server said was about the last one.
                    shown = plan
                    server = null
                    tick = 0
                }
                // The server's view of our transcode (copy or encode, and why), every 5 s.
                if (plan?.isTranscoding == true && !sessionsForbidden && tick % 5 == 0) {
                    server = serverTranscode() ?: server
                }
                if (plan?.isTranscoding != true) server = null
                _rows.value = plan?.let { StreamInfoText.rows(streamFacts(it, server)) } ?: listOf("Play method" to "Loading…")
                tick++
                delay(1_000)
            }
        }
    }

    fun close() {
        job?.cancel()
        job = null
        _rows.value = null
    }

    private suspend fun serverTranscode(): TranscodingInfo? = try {
        withContext(Dispatchers.IO) {
            api.sessionApi.getSessions(deviceId = api.deviceInfo.id).content.firstOrNull()?.transcodingInfo
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: InvalidStatusException) {
        if (e.status == 403 || e.status == 401) {
            sessionsForbidden = true
            Log.d(TAG, "Session info unavailable (HTTP ${e.status})")
        } else {
            Log.w(TAG, "No session info (HTTP ${e.status})", e)
        }
        null
    } catch (e: Exception) {
        Log.w(TAG, "No session info", e)
        null
    }

    @OptIn(UnstableApi::class)
    private fun streamFacts(plan: StreamPlan, server: TranscodingInfo?): StreamFacts {
        val player = controller.player
        val video = player.videoFormat
        val audio = player.audioFormat
        val dropped = player.videoDecoderCounters?.let { it.ensureUpdated(); it.droppedBufferCount } ?: 0
        val track = streamStats.audioTrack
        return StreamFacts(
            playMethod = plan.playMethod,
            tier = plan.tier,
            sourceContainer = plan.container,
            sourceBitrate = plan.sourceBitrate,
            transcodeUrl = plan.url.takeIf { plan.isTranscoding },
            serverTranscode = server,
            sourceVideo = plan.streams.firstOrNull { it.type == MediaStreamType.VIDEO },
            sourceAudio = plan.streams.firstOrNull { it.type == MediaStreamType.AUDIO && it.index == controller.audioIndex },
            videoMime = video?.sampleMimeType,
            width = video?.width?.takeIf { it > 0 } ?: 0,
            height = video?.height?.takeIf { it > 0 } ?: 0,
            frameRate = video?.frameRate?.takeIf { it > 0 } ?: 0f,
            colorTransfer = video?.colorInfo?.colorTransfer?.takeIf { it != Format.NO_VALUE },
            videoDecoder = streamStats.videoDecoder,
            audioMime = audio?.sampleMimeType,
            audioChannels = audio?.channelCount?.takeIf { it > 0 } ?: 0,
            audioOutputEncoding = track?.encoding,
            audioOutputChannels = track?.channelConfig?.let { Integer.bitCount(it) }?.takeIf { it > 0 },
            audioDecoder = streamStats.audioDecoder,
            droppedFrames = dropped,
            bandwidthBps = streamStats.bandwidthBps,
        )
    }

    private companion object {
        const val TAG = "PlayerViewModel"
    }
}
