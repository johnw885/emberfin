package com.johnw.emberfin.diagnostics

import com.johnw.emberfin.playback.PlaybackTier
import com.johnw.emberfin.playback.StreamPlan
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.model.api.MediaStreamType
import java.io.File

/** What the player did about an error. */
enum class ErrorOutcome(val text: String) {
    SHOWN("shown"),
    TREATED_AS_END("treated as the end"),
    AUDIO_DECODED("audio decoded instead"),
    RETRIED("retried"),
}

/**
 * One playback error for the Diagnostics screen. Holds only what [DiagnosticsReport] may show:
 * never an exception's message (it can carry the stream's URL, with the server address and token),
 * nor the title or its ids. [SafeText] checks every text again when the report is written.
 */
@Serializable
data class PlaybackErrorRecord(
    val timeMs: Long,
    /** Media3's error code name, or [LOAD_FAILED]. */
    val code: String,
    /** Simple class name of the innermost cause. */
    val cause: String,
    val httpStatus: Int? = null,
    val tier: PlaybackTier? = null,
    val container: String? = null,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val outcome: ErrorOutcome,
    /** What was tried next, for [ErrorOutcome.RETRIED]. */
    val nextTier: PlaybackTier? = null,
    val nextContainer: String? = null,
) {
    companion object {
        /** The error came while asking the server for a stream, before the player had one. */
        const val LOAD_FAILED = "LOAD_FAILED"

        /** [plan]: the stream that failed, null if there was none. [audioIndex]: the audio track in use. */
        fun of(
            timeMs: Long,
            code: String,
            error: Throwable,
            plan: StreamPlan?,
            audioIndex: Int?,
            outcome: ErrorOutcome,
            nextTier: PlaybackTier? = null,
            nextContainer: String? = null,
        ) = PlaybackErrorRecord(
            timeMs = timeMs,
            code = SafeText.errorCode(code),
            cause = SafeText.errorClass(causes(error).last().javaClass.simpleName),
            httpStatus = SafeText.httpStatus(causes(error).firstNotNullOfOrNull(::statusOf)),
            tier = plan?.tier,
            container = (plan?.hlsContainer ?: plan?.container)?.let(SafeText::container),
            videoCodec = plan?.streams?.firstOrNull { it.type == MediaStreamType.VIDEO }?.codec?.let(SafeText::codec),
            audioCodec = plan?.streams?.firstOrNull { it.type == MediaStreamType.AUDIO && it.index == audioIndex }?.codec?.let(SafeText::codec),
            outcome = outcome,
            nextTier = nextTier,
            nextContainer = nextContainer?.let(SafeText::container),
        )

        /** [error] and its causes, outermost first. Bounded, because a cause chain may loop. */
        private fun causes(error: Throwable): List<Throwable> = generateSequence(error) { it.cause }.take(10).toList()

        private fun statusOf(t: Throwable): Int? = when (t) {
            is InvalidStatusException -> t.status
            is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException -> t.responseCode
            else -> null
        }
    }
}

/** The last [MAX] playback errors, in a small file on this device ([file] belongs in `noBackupFilesDir`). Blocking: call off the main thread. */
class PlaybackErrorLog(private val file: File) {
    @Synchronized
    fun add(record: PlaybackErrorRecord) {
        val kept = (recent() + record).sortedBy { it.timeMs }.takeLast(MAX)
        // Diagnostics must never break playback: a full disk only loses the entry.
        runCatching { file.writeText(json.encodeToString(serializer, kept)) }
    }

    /** Oldest first. Empty when there are none or the file can't be read. */
    @Synchronized
    fun recent(): List<PlaybackErrorRecord> =
        runCatching { json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyList()).takeLast(MAX)

    companion object {
        const val MAX = 5
        const val FILE_NAME = "playback_errors.json"
        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(PlaybackErrorRecord.serializer())
    }
}
