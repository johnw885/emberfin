package com.johnw.emberfin.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.TranscodingInfo
import org.jellyfin.sdk.model.api.VideoRangeType
import java.util.Locale

/**
 * Everything the stream info panel shows, gathered from the plan, ExoPlayer and (for a
 * transcode) the server's session. Plain values, so [StreamInfoText] is unit-tested.
 */
data class StreamFacts(
    val playMethod: PlayMethod,
    val tier: PlaybackTier,
    val sourceContainer: String? = null,
    /** The file's bitrate (bits/s). */
    val sourceBitrate: Int? = null,
    /** The server's HLS URL while transcoding (it carries `TranscodeReasons`), else null. */
    val transcodeUrl: String? = null,
    /** Our session's transcode as the server reports it; null until fetched or when not transcoding. */
    val serverTranscode: TranscodingInfo? = null,
    val sourceVideo: MediaStream? = null,
    val sourceAudio: MediaStream? = null,
    val videoMime: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Float = 0f,
    /** `C.COLOR_TRANSFER_*` of the decoded stream, or null when unknown. */
    val colorTransfer: Int? = null,
    val videoDecoder: String? = null,
    val audioMime: String? = null,
    val audioChannels: Int = 0,
    /** The AudioTrack's encoding: PCM = decoded here, anything else = passed through to the TV/receiver. */
    val audioOutputEncoding: Int? = null,
    val audioOutputChannels: Int? = null,
    val audioDecoder: String? = null,
    val droppedFrames: Int = 0,
    val bandwidthBps: Long? = null,
)

/** The stream info panel's rows (label to value). Pure. */
@OptIn(UnstableApi::class)
object StreamInfoText {
    fun rows(f: StreamFacts): List<Pair<String, String>> = buildList {
        add("Play method" to method(f))
        reasons(f).takeIf { it.isNotEmpty() }?.let { add("Why" to it.joinToString(", ")) }
        add("Container" to container(f))
        add("Video" to video(f))
        add("Range" to range(f))
        add("Audio" to audio(f))
        bitrate(f)?.let { add("Bitrate" to it) }
        add("Video decoder" to (f.videoDecoder ?: "—"))
        if (!isPassthrough(f.audioOutputEncoding)) f.audioDecoder?.let { add("Audio decoder" to it) }
        add("Dropped frames" to f.droppedFrames.toString())
        f.bandwidthBps?.takeIf { it > 0 }?.let { add("Network" to mbps(it)) }
    }

    fun method(f: StreamFacts): String {
        if (f.playMethod != PlayMethod.TRANSCODE) return "Direct play"
        val si = f.serverTranscode ?: return if (f.tier == PlaybackTier.TRANSCODE) "Transcode" else "Direct stream"
        val hw = si.hardwareAccelerationType?.serialName?.takeUnless { it.equals("none", true) }?.let { " ($it)" }.orEmpty()
        return when {
            si.isVideoDirect && si.isAudioDirect -> "Remux (video and audio copied)"
            si.isVideoDirect -> "Direct stream (audio transcoded)"
            si.isAudioDirect -> "Transcode (video)$hw"
            else -> "Transcode (video and audio)$hw"
        }
    }

    /** Why the server isn't direct-playing: its session's reasons, else the HLS URL's `TranscodeReasons`. */
    fun reasons(f: StreamFacts): List<String> {
        if (f.playMethod != PlayMethod.TRANSCODE) return emptyList()
        val raw = f.serverTranscode?.transcodeReasons?.map { it.name }?.takeIf { it.isNotEmpty() }
            ?: queryParam(f.transcodeUrl, "TranscodeReasons")?.split(',')?.filter { it.isNotBlank() }
            ?: emptyList()
        return raw.map(::reasonText).distinct()
    }

    /** "CONTAINER_NOT_SUPPORTED" or "ContainerNotSupported" -> "Container not supported". */
    fun reasonText(raw: String): String {
        val words = if (raw.contains('_')) raw.lowercase(Locale.ROOT).split('_')
        else raw.split(Regex("(?<=[a-z])(?=[A-Z])")).map { it.lowercase(Locale.ROOT) }
        return words.filter { it.isNotEmpty() }.joinToString(" ").replaceFirstChar { it.titlecase(Locale.ROOT) }
    }

    fun container(f: StreamFacts): String {
        val source = f.sourceContainer?.substringBefore(',')?.uppercase(Locale.ROOT)
        if (f.playMethod != PlayMethod.TRANSCODE) return source ?: "—"
        val hls = when (queryParam(f.transcodeUrl, "SegmentContainer")?.lowercase(Locale.ROOT)) {
            "mp4" -> "HLS (fMP4)"
            "ts" -> "HLS (MPEG-TS)"
            else -> "HLS"
        }
        return listOfNotNull(source, hls).joinToString(" → ")
    }

    fun video(f: StreamFacts): String {
        val codec = videoCodec(f.videoMime) ?: f.sourceVideo?.codec?.uppercase(Locale.ROOT) ?: return "—"
        val profile = f.sourceVideo?.profile?.takeIf { f.playMethod != PlayMethod.TRANSCODE || f.serverTranscode?.isVideoDirect == true }
        val size = if (f.width > 0 && f.height > 0) "${f.width}×${f.height}" else null
        val fps = (f.frameRate.takeIf { it > 0 } ?: f.sourceVideo?.realFrameRate)?.let { "%.3f fps".format(Locale.US, it).replace(Regex("\\.?0+ fps$"), " fps") }
        return listOfNotNull(listOfNotNull(codec, profile).joinToString(" "), size, fps).joinToString(" · ")
    }

    fun videoCodec(mime: String?): String? = when (mime) {
        null -> null
        MimeTypes.VIDEO_H265 -> "HEVC"
        MimeTypes.VIDEO_H264 -> "H.264"
        MimeTypes.VIDEO_AV1 -> "AV1"
        MimeTypes.VIDEO_VP9 -> "VP9"
        MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
        MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
        else -> mime.substringAfter('/').uppercase(Locale.ROOT)
    }

    fun range(f: StreamFacts): String {
        val source = f.sourceVideo?.videoRangeType ?: VideoRangeType.UNKNOWN
        val dvSource = source.name.startsWith("DOVI")
        val profile = f.sourceVideo?.dvProfile?.let { p ->
            " P$p" + (f.sourceVideo.dvBlSignalCompatibilityId?.takeIf { it > 0 }?.let { ".$it" } ?: "")
        }.orEmpty()
        if (f.videoMime == MimeTypes.VIDEO_DOLBY_VISION) return "Dolby Vision$profile"
        val decoded = when (f.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> if (source == VideoRangeType.HDR10_PLUS || source == VideoRangeType.DOVI_WITH_HDR10_PLUS) "HDR10+" else "HDR10"
            C.COLOR_TRANSFER_HLG -> "HLG"
            C.COLOR_TRANSFER_SDR, C.COLOR_TRANSFER_GAMMA_2_2 -> "SDR"
            else -> null
        }
        val sourceName = when (source) {
            VideoRangeType.SDR -> "SDR"
            VideoRangeType.HDR10 -> "HDR10"
            VideoRangeType.HDR10_PLUS -> "HDR10+"
            VideoRangeType.HLG -> "HLG"
            VideoRangeType.UNKNOWN -> null
            else -> "Dolby Vision$profile"
        }
        return when {
            // A DV file played without the DV decoder: the HDR10/HLG/SDR base layer is what's on screen.
            dvSource && decoded != null -> "$decoded (Dolby Vision$profile base layer)"
            decoded != null -> decoded
            else -> sourceName ?: "—"
        }
    }

    fun audio(f: StreamFacts): String {
        val codec = audioCodec(f.audioMime) ?: f.sourceAudio?.codec?.uppercase(Locale.ROOT) ?: return "—"
        val channels = channels(f.audioChannels.takeIf { it > 0 } ?: f.sourceAudio?.channels)
        val head = listOfNotNull(codec, channels).joinToString(" ")
        val out = f.audioOutputEncoding ?: return head
        return if (isPassthrough(out)) "$head · passthrough"
        else "$head · decoded to PCM" + (f.audioOutputChannels?.let { channels(it) }?.let { " $it" } ?: "")
    }

    fun audioCodec(mime: String?): String? = when (mime) {
        null -> null
        MimeTypes.AUDIO_E_AC3_JOC -> "E-AC-3 Atmos"
        MimeTypes.AUDIO_E_AC3 -> "E-AC-3"
        MimeTypes.AUDIO_AC3 -> "AC-3"
        MimeTypes.AUDIO_TRUEHD -> "TrueHD"
        MimeTypes.AUDIO_DTS -> "DTS"
        MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
        MimeTypes.AUDIO_DTS_EXPRESS -> "DTS Express"
        MimeTypes.AUDIO_DTS_UHD_P2 -> "DTS:X"
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_OPUS -> "Opus"
        MimeTypes.AUDIO_FLAC -> "FLAC"
        MimeTypes.AUDIO_ALAC -> "ALAC"
        MimeTypes.AUDIO_MPEG -> "MP3"
        MimeTypes.AUDIO_VORBIS -> "Vorbis"
        MimeTypes.AUDIO_RAW -> "PCM"
        else -> mime.substringAfter('/').uppercase(Locale.ROOT)
    }

    fun channels(count: Int?): String? = when (count) {
        null, 0 -> null
        1 -> "mono"
        2 -> "2.0"
        6 -> "5.1"
        8 -> "7.1"
        else -> "${count}ch"
    }

    fun isPassthrough(encoding: Int?): Boolean = encoding != null && encoding != C.ENCODING_INVALID && encoding !in PCM

    private val PCM = setOf(
        C.ENCODING_PCM_8BIT, C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN, C.ENCODING_PCM_24BIT,
        C.ENCODING_PCM_24BIT_BIG_ENDIAN, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT,
    )

    fun bitrate(f: StreamFacts): String? {
        val bps: Long? = if (f.playMethod == PlayMethod.TRANSCODE) {
            f.serverTranscode?.bitrate?.toLong()
                ?: listOfNotNull(queryParam(f.transcodeUrl, "VideoBitrate"), queryParam(f.transcodeUrl, "AudioBitrate"))
                    .mapNotNull { it.toLongOrNull() }.takeIf { it.isNotEmpty() }?.sum()
        } else f.sourceBitrate?.toLong()
        return bps?.takeIf { it > 0 }?.let(::mbps)
    }

    fun mbps(bps: Long): String = "%.1f Mbps".format(Locale.US, bps / 1_000_000.0)

    /** One query parameter of a URL, case-insensitive name, URL-decoded. */
    fun queryParam(url: String?, name: String): String? {
        val query = url?.substringAfter('?', "")?.takeIf { it.isNotEmpty() } ?: return null
        return query.split('&').firstNotNullOfOrNull { part ->
            val key = part.substringBefore('=')
            if (key.equals(name, ignoreCase = true)) java.net.URLDecoder.decode(part.substringAfter('=', ""), "UTF-8") else null
        }
    }
}

/**
 * Listens to ExoPlayer for the decoder names, the audio output and the network estimate. Cheap:
 * it only stores a few values; the panel reads them while it's open.
 */
@OptIn(UnstableApi::class)
class StreamStats : AnalyticsListener {
    @Volatile var videoDecoder: String? = null
        private set
    @Volatile var audioDecoder: String? = null
        private set
    @Volatile var audioTrack: AudioSink.AudioTrackConfig? = null
        private set
    @Volatile var bandwidthBps: Long? = null
        private set

    fun attachTo(player: ExoPlayer) = player.addAnalyticsListener(this)

    fun reset() {
        videoDecoder = null
        audioDecoder = null
        audioTrack = null
        bandwidthBps = null
    }

    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        videoDecoder = decoderName
    }

    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        audioDecoder = decoderName
    }

    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
        audioTrack = audioTrackConfig
    }

    override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) {
        bandwidthBps = bitrateEstimate
    }
}
