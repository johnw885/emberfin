package com.johnw.emberfin.playback

import org.jellyfin.sdk.model.api.AudioSpatialFormat
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import java.util.Locale

/** The audio track to play, or the track the server must transcode when neither direct play nor TV decode can handle it. */
sealed interface AudioChoice {
    data class Track(val index: Int) : AudioChoice
    data class TranscodeFrom(val index: Int) : AudioChoice
    data object None : AudioChoice
}

/** How a track will actually play under the active [AudioOutputMode] and [DeviceCapabilities]. */
enum class AudioPlaybackMode {
    /** Passed through as bitstream or decoded directly by platform hardware. */
    DIRECT,
    /** Decoded on the TV to PCM via the bundled LGPL FFmpeg decoder (or MediaCodec PCM). */
    DECODE_ON_TV,
    /** Transcoded on the Jellyfin server (e.g. optical AC-3 mode or FFmpeg disabled). */
    SERVER_TRANSCODE,
}

/** One entry for the audio track picker menu, pairing the stream with its [AudioPlaybackMode]. */
data class AudioMenuTrack(
    val stream: MediaStream,
    val mode: AudioPlaybackMode,
)

/**
 * Audio selection and codec rules:
 * - Track selection priority: **preferred language -> non-commentary main track -> codec fit** (B1).
 *   Foreign-language tracks or Director's Commentary are never chosen over a preferred-language
 *   main track (including DTS / DTS-HD / TrueHD / MLP).
 * - [menuTracks] and [menuTrackEntries] expose all audio tracks with their [AudioPlaybackMode].
 */
class AudioTrackPolicy(
    private val preferAtmos: Boolean = true,
    private val outputMode: AudioOutputMode = AudioOutputMode.AUTO,
    private val passthroughCodecs: Set<String> = emptySet(),
    private val ffmpegAvailable: Boolean = true,
    private val deviceAudioCodecs: Set<String> = DEFAULT_DEVICE_AUDIO_CODECS,
    private val atmosPassthrough: Boolean = true,
    /** MANUAL: codecs whose passthrough failed (see [PlaybackSettings.failedPassthrough]). */
    internal val failedPassthrough: Set<String> = emptySet(),
) {
    /** The [failedPassthrough] codecs the TV can decode itself; the server transcodes the others. */
    internal val decodedInstead: Set<String> =
        if (ffmpegAvailable) failedPassthrough intersect FFMPEG_DECODABLE_CODECS else emptySet()

    /**
     * Codecs allowed in Jellyfin's `DirectPlayProfile` for the given [available] device codecs
     * and active [outputMode], sorted by preference.
     */
    fun directPlayCodecs(available: Set<String>): List<String> {
        val raw = available.map(::normalizeCodec).toSet()
        val allowed = when (outputMode) {
            AudioOutputMode.AUTO -> buildSet {
                addAll(raw)
                if (ffmpegAvailable) {
                    addAll(FFMPEG_DECODABLE_CODECS)
                    addAll(LPCM_CODECS)
                } else {
                    removeAll(FFMPEG_ONLY_CODECS)
                }
            }
            AudioOutputMode.OPTICAL_AC3 -> buildSet {
                add("ac3")
                add("aac")
                add("mp3")
                if ("eac3" in normalizedPassthrough) add("eac3")
            }
            AudioOutputMode.DECODE_PCM -> buildSet {
                addAll(raw)
                if (ffmpegAvailable) {
                    addAll(FFMPEG_DECODABLE_CODECS)
                } else {
                    removeAll(FFMPEG_ONLY_CODECS)
                }
                addAll(LPCM_CODECS)
            }
            AudioOutputMode.MANUAL -> buildSet {
                addAll(BASE_NON_SURROUND_CODECS)
                addAll(LPCM_CODECS)
                if (!ffmpegAvailable) removeAll(FFMPEG_ONLY_CODECS)
                addAll(passthroughCodecs.map(::normalizeCodec))
                addAll(decodedInstead)
            }
        }
        return allowed.distinct().sortedWith(
            compareBy({ CODEC_ORDER.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it }),
        )
    }

    /** How [stream] will play under the current policy. */
    fun playbackMode(stream: MediaStream): AudioPlaybackMode {
        val codec = normalizeCodec(stream.codec)
        if (codec.isEmpty()) return AudioPlaybackMode.SERVER_TRANSCODE
        val channels = stream.channels ?: 2
        return when (outputMode) {
            AudioOutputMode.OPTICAL_AC3 -> when {
                codec == "ac3" -> AudioPlaybackMode.DIRECT
                codec == "eac3" && "eac3" in normalizedPassthrough -> AudioPlaybackMode.DIRECT
                codec in OPTICAL_PCM_CODECS && channels <= OPTICAL_PCM_CHANNELS -> AudioPlaybackMode.DIRECT
                else -> AudioPlaybackMode.SERVER_TRANSCODE
            }
            AudioOutputMode.DECODE_PCM -> when {
                codec in LPCM_CODECS -> AudioPlaybackMode.DIRECT
                ffmpegAvailable && codec in FFMPEG_DECODABLE_CODECS -> AudioPlaybackMode.DECODE_ON_TV
                codec in deviceAudioCodecs && codec !in FFMPEG_ONLY_CODECS -> AudioPlaybackMode.DECODE_ON_TV
                else -> AudioPlaybackMode.SERVER_TRANSCODE
            }
            AudioOutputMode.MANUAL -> when {
                codec in decodedInstead -> AudioPlaybackMode.DECODE_ON_TV
                codec in normalizedPassthrough -> AudioPlaybackMode.DIRECT
                codec in LPCM_CODECS -> AudioPlaybackMode.DIRECT
                codec in BASE_NON_SURROUND_CODECS && (codec in deviceAudioCodecs || (ffmpegAvailable && codec in FFMPEG_DECODABLE_CODECS)) ->
                    if (codec in deviceAudioCodecs) AudioPlaybackMode.DIRECT else AudioPlaybackMode.DECODE_ON_TV
                else -> AudioPlaybackMode.SERVER_TRANSCODE
            }
            AudioOutputMode.AUTO -> when {
                codec in normalizedPassthrough -> AudioPlaybackMode.DIRECT
                codec in LPCM_CODECS -> AudioPlaybackMode.DIRECT
                codec in deviceAudioCodecs && codec !in FFMPEG_ONLY_CODECS -> AudioPlaybackMode.DIRECT
                ffmpegAvailable && codec in FFMPEG_DECODABLE_CODECS -> AudioPlaybackMode.DECODE_ON_TV
                else -> AudioPlaybackMode.SERVER_TRANSCODE
            }
        }
    }

    private val normalizedPassthrough: Set<String> = passthroughCodecs.map(::normalizeCodec).toSet()

    /** All audio tracks in file order. */
    fun menuTracks(streams: List<MediaStream>): List<MediaStream> =
        streams.filter { it.type == MediaStreamType.AUDIO }.sortedBy { it.index }

    /** All audio tracks in file order along with how each track plays ([AudioPlaybackMode]). */
    fun menuTrackEntries(streams: List<MediaStream>): List<AudioMenuTrack> =
        menuTracks(streams).map { AudioMenuTrack(it, playbackMode(it)) }

    fun choose(streams: List<MediaStream>, preferredLanguage: String?): AudioChoice {
        val audio = streams.filter { it.type == MediaStreamType.AUDIO }
        if (audio.isEmpty()) return AudioChoice.None
        val inPreferredLanguage = inLanguage(audio, preferredLanguage)
        val best = inPreferredLanguage.sortedWith(byPreference).first()
        return if (playbackMode(best) == AudioPlaybackMode.SERVER_TRANSCODE) {
            AudioChoice.TranscodeFrom(best.index)
        } else {
            AudioChoice.Track(best.index)
        }
    }

    /** Rank of a track within the same playability tier: lower is better. */
    fun rank(stream: MediaStream): Int {
        val codec = normalizeCodec(stream.codec)
        val isHdDts = codec == "dts-hd" || stream.profile?.contains("MA", ignoreCase = true) == true ||
            stream.profile?.contains("DTS:X", ignoreCase = true) == true ||
            stream.profile?.contains("HD", ignoreCase = true) == true
        return when (codec) {
            "eac3" -> if (preferAtmos && isAtmos(stream) && (atmosPassthrough || outputMode != AudioOutputMode.DECODE_PCM)) 0 else 1
            "truehd", "mlp" -> if (preferAtmos && isAtmos(stream) && "truehd" in normalizedPassthrough) 0 else 2
            "dts", "dca", "dts-hd" -> if (isHdDts) 3 else 4
            "flac", "alac", in LPCM_CODECS -> 5
            "ac3" -> 6
            "aac" -> 7
            "opus" -> 8
            "vorbis" -> 9
            "mp3" -> 10
            else -> 11
        }
    }

    private fun playabilityTier(stream: MediaStream): Int = when (playbackMode(stream)) {
        AudioPlaybackMode.DIRECT -> 0
        AudioPlaybackMode.DECODE_ON_TV -> if (outputMode == AudioOutputMode.MANUAL) 1 else 0
        AudioPlaybackMode.SERVER_TRANSCODE -> 2
    }

    private val byPreference: Comparator<MediaStream> = compareBy<MediaStream>(
        { if (isCommentary(it)) 1 else 0 },
        { playabilityTier(it) },
        { rank(it) },
        { -(it.channels ?: 0) },
        { if (it.isDefault) 0 else 1 },
        { it.index },
    )

    private fun inLanguage(streams: List<MediaStream>, language: String?): List<MediaStream> {
        if (language.isNullOrBlank()) return streams
        val target = normalizeLanguage(language) ?: return streams
        val matching = streams.filter { normalizeLanguage(it.language) == target }
        return matching.ifEmpty { streams }
    }

    companion object {
        val FFMPEG_DECODABLE_CODECS = setOf(
            "dca", "dts", "dts-hd", "truehd", "mlp",
            "ac3", "eac3", "flac", "alac", "opus", "vorbis", "aac", "mp3",
            "pcm_s16le", "pcm_s24le", "pcm_s32le", "pcm_f32le", "pcm_alaw", "pcm_mulaw",
        )

        val LPCM_CODECS = setOf("pcm_s16le", "pcm_s24le", "pcm_s32le")

        private val BASE_NON_SURROUND_CODECS = setOf("aac", "mp3", "opus", "flac", "vorbis", "alac")

        internal val FFMPEG_ONLY_CODECS = setOf("truehd", "mlp", "dca", "dts", "dts-hd", "alac")

        private val DEFAULT_DEVICE_AUDIO_CODECS = setOf("eac3", "ac3", "aac", "mp3", "opus", "flac", "vorbis")

        private val CODEC_ORDER = listOf(
            "eac3", "truehd", "mlp", "dts", "dca", "dts-hd", "ac3", "aac",
            "flac", "alac", "pcm_s24le", "pcm_s16le", "pcm_s32le", "opus", "vorbis", "mp3",
        )

        fun from(
            settings: PlaybackSettings,
            caps: DeviceCapabilities,
            ffmpegAvailable: Boolean = settings.ffmpegAudioEnabled,
        ): AudioTrackPolicy {
            val effectivePassthrough = when (settings.audioOutputMode) {
                AudioOutputMode.AUTO -> caps.passthroughCodecs
                AudioOutputMode.OPTICAL_AC3 -> buildSet {
                    add("ac3")
                    if (settings.preferAtmos && "eac3" in caps.passthroughCodecs) add("eac3")
                }
                AudioOutputMode.DECODE_PCM -> emptySet()
                AudioOutputMode.MANUAL -> settings.passthroughCodecs.toCodecSet() - settings.failedPassthrough
            }
            val effectiveAtmosPassthrough = when (settings.audioOutputMode) {
                AudioOutputMode.AUTO -> caps.atmosPassthrough
                AudioOutputMode.OPTICAL_AC3 -> settings.preferAtmos && caps.atmosPassthrough
                AudioOutputMode.DECODE_PCM -> false
                AudioOutputMode.MANUAL -> settings.passthroughCodecs.allowsAtmos
            }
            return AudioTrackPolicy(
                preferAtmos = settings.preferAtmos,
                outputMode = settings.audioOutputMode,
                passthroughCodecs = effectivePassthrough,
                ffmpegAvailable = ffmpegAvailable,
                deviceAudioCodecs = caps.audioCodecs,
                atmosPassthrough = effectiveAtmosPassthrough,
                failedPassthrough = settings.failedPassthrough,
            )
        }

        fun normalizeCodec(codec: String?): String {
            val c = codec?.lowercase(Locale.ROOT)?.trim() ?: return ""
            return when {
                c == "dca" -> "dca"
                c == "dts-hd" || c == "dtshd" -> "dts-hd"
                c.startsWith("dts") -> "dts"
                else -> c
            }
        }

        private val ISO_3_TO_1: Map<String, String> by lazy {
            buildMap {
                for (iso1 in Locale.getISOLanguages()) {
                    runCatching { Locale.forLanguageTag(iso1).isO3Language }.getOrNull()
                        ?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }?.let { put(it, iso1) }
                }
                // ISO 639-2/B bibliographic codes that differ from ISO 639-2/T.
                put("alb", "sq"); put("arm", "hy"); put("baq", "eu"); put("bur", "my")
                put("chi", "zh"); put("cze", "cs"); put("dut", "nl"); put("fre", "fr")
                put("geo", "ka"); put("ger", "de"); put("gre", "el"); put("ice", "is")
                put("mac", "mk"); put("may", "ms"); put("per", "fa"); put("rum", "ro")
                put("slo", "sk"); put("tib", "bo"); put("wel", "cy")
            }
        }

        internal fun normalizeLanguage(language: String?): String? {
            val raw = language?.trim()?.lowercase(Locale.ROOT)?.takeUnless { it.isBlank() || it == "und" } ?: return null
            val base = raw.substringBefore('-').substringBefore('_')
            return ISO_3_TO_1[base] ?: base
        }

        /** TrueHD, MLP and DTS flavours (require FFmpeg software decode or bitstream passthrough). */
        @Deprecated("FFmpeg decoder supports DTS/TrueHD/MLP; use AudioTrackPolicy.playbackMode instead")
        fun isBanned(codec: String?): Boolean {
            val c = codec?.lowercase(Locale.ROOT)?.trim() ?: return false
            return c == "truehd" || c == "mlp" || c == "dca" || c.startsWith("dts")
        }

        /** Decoded to PCM for the optical port, which carries only stereo PCM: with more channels the server makes AC-3 of it. */
        val OPTICAL_PCM_CODECS = setOf("aac", "mp3")
        const val OPTICAL_PCM_CHANNELS = 2

        fun isAtmos(stream: MediaStream): Boolean =
            stream.audioSpatialFormat == AudioSpatialFormat.DOLBY_ATMOS ||
                stream.profile?.contains("atmos", ignoreCase = true) == true ||
                stream.displayTitle?.contains("atmos", ignoreCase = true) == true

        fun isCommentary(stream: MediaStream): Boolean =
            isCommentary(stream.title) || isCommentary(stream.displayTitle)

        fun isCommentary(title: String?): Boolean = title?.contains("commentary", ignoreCase = true) == true
    }
}
