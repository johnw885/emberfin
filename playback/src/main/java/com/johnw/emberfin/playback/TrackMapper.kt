package com.johnw.emberfin.playback

import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import java.util.Locale

/** Plain metadata for one ExoPlayer track group so [TrackMapper] matching can be unit-tested. */
data class ExoTrackInfo(
    val id: String?,
    val language: String?,
    val mimeType: String?,
    val channelCount: Int = 0,
    val label: String? = null,
)

/** Where a Jellyfin track lives in ExoPlayer, and how a track change must be made. */
sealed interface TrackTarget {
    /** The n-th embedded track of its type, in file order (how ExoPlayer lists a direct-played file's tracks). */
    data class Embedded(val ordinal: Int) : TrackTarget
    /** A side-loaded subtitle; ExoPlayer's format id ends with [id]. */
    data class SideLoaded(val id: String) : TrackTarget
    /** Not in the current stream: ask the server again (new audio for a transcode, or a burn-in). */
    data object Renegotiate : TrackTarget
    data object Off : TrackTarget
    /** Already burned into the picture by the server: ExoPlayer's text track stays off. */
    data object BurnedIn : TrackTarget
}

/** Maps Jellyfin stream indexes to ExoPlayer tracks for a [StreamPlan]. */
object TrackMapper {
    fun sideLoadedId(index: Int) = "jf-sub-$index"

    fun audio(plan: StreamPlan, index: Int, requiresServerTranscode: Boolean = false): TrackTarget {
        if (requiresServerTranscode) return TrackTarget.Renegotiate
        if (plan.isTranscoding) return if (index == plan.audioStreamIndex) TrackTarget.Embedded(0) else TrackTarget.Renegotiate
        return embeddedOrdinal(plan.streams, MediaStreamType.AUDIO, index)?.let { TrackTarget.Embedded(it) } ?: TrackTarget.Renegotiate
    }

    /** [burnInStyled]: ASS/SSA inside the file is for the server to burn in ([PlaybackSettings.burnInStyledSubtitles]). */
    fun subtitle(plan: StreamPlan, index: Int?, burnInStyled: Boolean = false): TrackTarget {
        // A burned-in subtitle is part of the picture: any other choice, Off included, needs a new stream.
        plan.burnedSubtitleIndex?.let { burned -> return if (index == burned) TrackTarget.BurnedIn else TrackTarget.Renegotiate }
        if (index == null || index < 0) return TrackTarget.Off
        if (plan.externalSubtitles.any { it.index == index }) return TrackTarget.SideLoaded(sideLoadedId(index))
        val stream = plan.streams.firstOrNull { it.index == index } ?: return TrackTarget.Renegotiate
        // In an HLS stream only side-loaded subtitles exist; an embedded or burned-in one needs a new stream.
        if (plan.isTranscoding || stream.isExternal) return TrackTarget.Renegotiate
        if (stream.codec?.lowercase() !in DeviceProfileBuilder.embeddedSubtitles(burnInStyled)) return TrackTarget.Renegotiate
        return embeddedOrdinal(plan.streams, MediaStreamType.SUBTITLE, index)?.let { TrackTarget.Embedded(it) } ?: TrackTarget.Renegotiate
    }

    /** Position of stream [index] among the embedded streams of [type], sorted by index. */
    fun embeddedOrdinal(streams: List<MediaStream>, type: MediaStreamType, index: Int): Int? =
        streams.filter { it.type == type && !it.isExternal }.sortedBy { it.index }
            .indexOfFirst { it.index == index }.takeIf { it >= 0 }

    /**
     * Matches an embedded [TrackTarget.Embedded] against ExoPlayer's [groups] by language,
     * codec/MIME, channel count, label, track number and position (B12).
     *
     * ExoPlayer lists a file's tracks in file order but leaves out those it can't read. So when it
     * has as many as the server does ([embeddedCount]), [expectedOrdinal] is the answer unless
     * language and codec both disagree. That matters for tracks nothing else tells apart, such as
     * two English subtitles with the same (or no) title.
     */
    fun matchEmbeddedGroup(
        stream: MediaStream?,
        expectedOrdinal: Int,
        groups: List<ExoTrackInfo>,
        embeddedCount: Int? = null,
    ): Int? {
        if (groups.isEmpty()) return null
        if (stream == null) return expectedOrdinal.takeIf { it in groups.indices }

        val targetLang = AudioTrackPolicy.normalizeLanguage(stream.language)
        val targetCodec = stream.codec?.lowercase(Locale.ROOT)?.trim()
        val targetChannels = stream.channels ?: 0
        // Matroska and MP4 number their tracks from 1, Jellyfin its streams from 0.
        val targetTrackNumber = stream.index + 1
        val ordinalScore = if (embeddedCount == groups.size) 6 else 1

        var bestIdx: Int? = null
        var bestScore = Int.MIN_VALUE

        for (i in groups.indices) {
            val g = groups[i]
            var score = 0

            val gLang = AudioTrackPolicy.normalizeLanguage(g.language)
            if (targetLang != null && gLang != null) {
                score += if (targetLang == gLang) 4 else -4
            }

            val codecMatch = codecMatchesMime(targetCodec, g.mimeType)
            if (codecMatch != null) {
                score += if (codecMatch) 4 else -4
            }

            if (targetChannels > 0 && g.channelCount > 0) {
                score += if (targetChannels == g.channelCount) 2 else -2
            }

            val gLabel = g.label?.trim()?.takeIf { it.isNotEmpty() }
            if (gLabel != null) {
                val matchesLabel = stream.title?.equals(gLabel, ignoreCase = true) == true ||
                    stream.displayTitle?.equals(gLabel, ignoreCase = true) == true
                if (matchesLabel) score += 3
            }

            if (trackNumber(g.id) == targetTrackNumber) score += 2
            if (i == expectedOrdinal) score += ordinalScore

            if (score > bestScore) {
                bestScore = score
                bestIdx = i
            }
        }

        return bestIdx ?: expectedOrdinal.takeIf { it in groups.indices }
    }

    /** The file's track number in an ExoPlayer format id: "3", or "0:3" next to side-loaded subtitles. */
    internal fun trackNumber(id: String?): Int? = id?.substringAfterLast(':')?.toIntOrNull()

    internal fun codecMatchesMime(codec: String?, mime: String?): Boolean? {
        val c = codec?.lowercase(Locale.ROOT)?.trim() ?: return null
        val m = mime?.lowercase(Locale.ROOT)?.trim() ?: return null
        return when (c) {
            "ac3" -> m == "audio/ac3"
            "eac3" -> m == "audio/eac3" || m == "audio/eac3-joc"
            "truehd", "mlp" -> m == "audio/true-hd"
            "dts", "dca", "dts-hd" -> m.startsWith("audio/vnd.dts")
            "aac" -> m == "audio/mp4a-latm" || m == "audio/aac"
            "flac" -> m == "audio/flac"
            "alac" -> m == "audio/alac"
            "opus" -> m == "audio/opus"
            "vorbis" -> m == "audio/vorbis"
            "mp3" -> m == "audio/mpeg"
            "pcm_s16le", "pcm_s24le", "pcm_s32le", "pcm_f32le" -> m == "audio/raw"
            "srt", "subrip" -> m == "application/x-subrip" || m.contains("subrip")
            "ass", "ssa" -> m == "text/x-ssa"
            "pgs", "pgssub" -> m == "application/pgs"
            "dvdsub", "vobsub" -> m == "application/vobsub"
            "dvbsub" -> m == "application/dvbsubs"
            "vtt", "webvtt" -> m == "text/vtt" || m == "application/x-mp4-vtt"
            "mov_text" -> m == "application/x-quicktime-tx3g" || m == "text/vtt"
            else -> null
        }
    }
}
