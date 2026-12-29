package com.johnw.emberfin.playback

import org.jellyfin.sdk.model.api.CodecProfile
import org.jellyfin.sdk.model.api.CodecType
import org.jellyfin.sdk.model.api.DeviceProfile
import org.jellyfin.sdk.model.api.DirectPlayProfile
import org.jellyfin.sdk.model.api.DlnaProfileType
import org.jellyfin.sdk.model.api.EncodingContext
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.ProfileCondition
import org.jellyfin.sdk.model.api.ProfileConditionType
import org.jellyfin.sdk.model.api.ProfileConditionValue
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import org.jellyfin.sdk.model.api.SubtitleProfile
import org.jellyfin.sdk.model.api.TranscodeSeekInfo
import org.jellyfin.sdk.model.api.TranscodingProfile
import org.jellyfin.sdk.model.api.VideoRangeType

/**
 * Turns [DeviceCapabilities] and audio preferences into the Jellyfin `DeviceProfile` sent with
 * every PlaybackInfo request.
 *
 * - Direct play lists video codecs the device decodes in hardware, plus audio codecs playable via
 *   native passthrough/MediaCodec or the bundled LGPL FFmpeg decoder (per [outputMode]).
 * - Video range types: Dolby Vision profile 7 (with an enhancement layer) is declared on HDR10
 *   displays and direct-played: the player decodes only its HDR10 base layer with the plain HEVC
 *   decoder (see PlaybackController). Invalid DV is never declared, so the server remuxes it to HDR10.
 * - Transcodes default to HLS with fMP4 (`mp4`) segments (sanitized against negative `tfdt` via
 *   [TfdtSanitizer] in [ServerDataSource]), with automatic fallback to MPEG-TS (`ts`).
 */
class DeviceProfileBuilder(
    private val caps: DeviceCapabilities,
    private val audioPolicy: AudioTrackPolicy = AudioTrackPolicy(),
    private val outputMode: AudioOutputMode = AudioOutputMode.AUTO,
    private val passthroughCodecs: PassthroughCodecs = PassthroughCodecs(),
    private val ffmpegEnabled: Boolean = true,
    /** Leaves ASS/SSA out of the subtitle formats, so the server burns them in. */
    private val burnInStyledSubtitles: Boolean = false,
) {
    fun build(maxBitrate: Int, hlsContainer: String = DEFAULT_HLS_CONTAINER): DeviceProfile {
        val videoCodecs = VIDEO_ORDER.filter { c -> caps.videoDecoders.any { it.codec == c } }
        val audioCodecs = directPlayAudioCodecs()
        val transcodeVideo = listOf("hevc", "h264").filter { it in videoCodecs }.ifEmpty { listOf("h264") }
        val transcodeAudio = transcodeAudioCodecs(audioCodecs)
        val effectiveChannels = effectiveMaxAudioChannels()

        return DeviceProfile(
            name = "Emberfin",
            maxStreamingBitrate = maxBitrate,
            maxStaticBitrate = maxBitrate,
            musicStreamingTranscodingBitrate = 320_000,
            directPlayProfiles = listOf(
                DirectPlayProfile(
                    container = DIRECT_PLAY_CONTAINERS,
                    videoCodec = videoCodecs.joinToString(","),
                    audioCodec = audioCodecs.joinToString(","),
                    type = DlnaProfileType.VIDEO,
                ),
            ),
            transcodingProfiles = listOf(
                TranscodingProfile(
                    container = hlsContainer,
                    type = DlnaProfileType.VIDEO,
                    videoCodec = transcodeVideo.joinToString(","),
                    audioCodec = transcodeAudio.joinToString(","),
                    protocol = MediaStreamProtocol.HLS,
                    estimateContentLength = false,
                    enableMpegtsM2TsMode = false,
                    transcodeSeekInfo = TranscodeSeekInfo.AUTO,
                    copyTimestamps = false,
                    context = EncodingContext.STREAMING,
                    enableSubtitlesInManifest = false,
                    maxAudioChannels = effectiveChannels.toString(),
                    minSegments = 1,
                    segmentLength = 0,
                    breakOnNonKeyFrames = true,
                    conditions = emptyList(),
                    enableAudioVbrEncoding = true,
                ),
            ),
            containerProfiles = emptyList(),
            codecProfiles = caps.videoDecoders.filter { it.codec in videoCodecs }.map(::videoCodecProfile) +
                videoAudioCodecProfile(effectiveChannels) + opticalPcmProfiles(),
            subtitleProfiles = subtitleProfiles(),
        )
    }

    private fun directPlayAudioCodecs(): List<String> = when (outputMode) {
        AudioOutputMode.OPTICAL_AC3 -> audioPolicy.directPlayCodecs(caps.passthroughCodecs)
        AudioOutputMode.AUTO -> {
            val base = caps.audioCodecs + caps.passthroughCodecs
            if (ffmpegEnabled) {
                audioPolicy.directPlayCodecs(base + AudioTrackPolicy.FFMPEG_DECODABLE_CODECS + AudioTrackPolicy.LPCM_CODECS)
            } else {
                audioPolicy.directPlayCodecs(base + AudioTrackPolicy.LPCM_CODECS)
            }
        }
        AudioOutputMode.DECODE_PCM -> {
            val base = caps.audioCodecs + AudioTrackPolicy.LPCM_CODECS
            if (ffmpegEnabled) {
                audioPolicy.directPlayCodecs(base + AudioTrackPolicy.FFMPEG_DECODABLE_CODECS)
            } else {
                audioPolicy.directPlayCodecs(base)
            }
        }
        AudioOutputMode.MANUAL -> {
            val selected = passthroughCodecs.toCodecSet() - (audioPolicy.failedPassthrough - audioPolicy.decodedInstead)
            val nonSurround = if (ffmpegEnabled) {
                BASE_MANUAL_NON_SURROUND_CODECS
            } else {
                BASE_MANUAL_NON_SURROUND_CODECS - AudioTrackPolicy.FFMPEG_ONLY_CODECS
            }
            (selected + nonSurround + AudioTrackPolicy.LPCM_CODECS).distinct().sortedWith(
                compareBy({ CODEC_PRIORITY.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it }),
            )
        }
    }

    private fun transcodeAudioCodecs(directAudio: List<String>): List<String> = when (outputMode) {
        AudioOutputMode.OPTICAL_AC3 -> listOf("ac3", "aac")
        AudioOutputMode.MANUAL -> {
            val allowed = passthroughCodecs.toCodecSet() - audioPolicy.failedPassthrough + "aac"
            listOf("eac3", "ac3", "aac").filter { it in allowed }.ifEmpty { listOf("aac") }
        }
        AudioOutputMode.AUTO, AudioOutputMode.DECODE_PCM -> {
            val supported = caps.audioCodecs + caps.passthroughCodecs
            listOf("eac3", "ac3", "aac").filter { it in supported && it in directAudio }.ifEmpty { listOf("aac") }
        }
    }

    private fun effectiveMaxAudioChannels(): Int = when (outputMode) {
        AudioOutputMode.OPTICAL_AC3 -> 6
        AudioOutputMode.MANUAL -> {
            val minManualChannels = when {
                passthroughCodecs.dtsHd || passthroughCodecs.trueHd -> 8
                passthroughCodecs.ac3 || passthroughCodecs.eac3 || passthroughCodecs.atmos || passthroughCodecs.dts -> 6
                else -> 2
            }
            maxOf(caps.maxAudioChannels, minManualChannels).coerceIn(2, 8)
        }
        else -> caps.maxAudioChannels.coerceIn(2, 8)
    }

    private fun videoAudioCodecProfile(maxChannels: Int): CodecProfile = CodecProfile(
        type = CodecType.VIDEO_AUDIO,
        conditions = listOf(
            cond(ProfileConditionType.LESS_THAN_EQUAL, ProfileConditionValue.AUDIO_CHANNELS, maxChannels.toString()),
        ),
        applyConditions = emptyList(),
        codec = null,
        container = null,
        subContainer = null,
    )

    /**
     * Optical: AAC and MP3 leave the TV as PCM, which is stereo there. Without this limit the server
     * lets a 5.1 AAC track play directly and the surround is lost; with it, it sends AC-3 5.1
     * (matches [AudioTrackPolicy.playbackMode]).
     */
    private fun opticalPcmProfiles(): List<CodecProfile> =
        if (outputMode != AudioOutputMode.OPTICAL_AC3) emptyList()
        else listOf(
            videoAudioCodecProfile(AudioTrackPolicy.OPTICAL_PCM_CHANNELS)
                .copy(codec = AudioTrackPolicy.OPTICAL_PCM_CODECS.joinToString(",")),
        )

    /** Range types each codec may direct-play, as Jellyfin serial names. */
    fun rangeTypes(codec: String): List<VideoRangeType> = buildList {
        add(VideoRangeType.SDR)
        if (codec == "h264") return@buildList
        val hdr10 = HdrFormat.HDR10 in caps.hdr
        val dv = HdrFormat.DOLBY_VISION in caps.hdr && codec == "hevc"
        if (hdr10) {
            add(VideoRangeType.HDR10)
            // HDR10+ always carries an HDR10 base, so an HDR10 display can show it.
            add(VideoRangeType.HDR10_PLUS)
        }
        if (HdrFormat.HLG in caps.hdr) add(VideoRangeType.HLG)
        if (codec == "hevc") {
            // Profile 8 with a backwards-compatible base layer: plays as DV or as its base.
            add(VideoRangeType.DOVI_WITH_SDR)
            if (hdr10) {
                add(VideoRangeType.DOVI_WITH_HDR10)
                add(VideoRangeType.DOVI_WITH_HDR10_PLUS)
                // Profile 7: played as its HDR10 base layer (enhancement layer ignored by the HEVC decoder).
                add(VideoRangeType.DOVI_WITH_EL)
                add(VideoRangeType.DOVI_WITH_ELHDR10_PLUS)
            }
            if (HdrFormat.HLG in caps.hdr) add(VideoRangeType.DOVI_WITH_HLG)
            // Profile 5 has no fallback layer, so it needs real DV.
            if (dv) add(VideoRangeType.DOVI)
        }
        // Never: DOVI_INVALID (the server remuxes it to HDR10, which works).
    }

    private fun videoCodecProfile(decoder: VideoDecoder): CodecProfile {
        val conditions = buildList {
            add(cond(ProfileConditionType.LESS_THAN_EQUAL, ProfileConditionValue.WIDTH, decoder.maxWidth.toString()))
            add(cond(ProfileConditionType.LESS_THAN_EQUAL, ProfileConditionValue.HEIGHT, decoder.maxHeight.toString()))
            decoder.maxLevel?.let { add(cond(ProfileConditionType.LESS_THAN_EQUAL, ProfileConditionValue.VIDEO_LEVEL, it.toString())) }
            add(cond(ProfileConditionType.LESS_THAN_EQUAL, ProfileConditionValue.VIDEO_BIT_DEPTH, if (decoder.supports10Bit) "10" else "8"))
            add(
                cond(
                    ProfileConditionType.EQUALS_ANY,
                    ProfileConditionValue.VIDEO_RANGE_TYPE,
                    rangeTypes(decoder.codec).joinToString("|") { it.serialName },
                ),
            )
            when (decoder.codec) {
                "h264" -> add(cond(ProfileConditionType.EQUALS_ANY, ProfileConditionValue.VIDEO_PROFILE, "high|main|baseline|constrained baseline"))
                "hevc" -> add(cond(ProfileConditionType.EQUALS_ANY, ProfileConditionValue.VIDEO_PROFILE, if (decoder.supports10Bit) "main|main 10" else "main"))
            }
        }
        return CodecProfile(type = CodecType.VIDEO, conditions = conditions, applyConditions = emptyList(), codec = decoder.codec, container = null, subContainer = null)
    }

    private fun subtitleProfiles(): List<SubtitleProfile> =
        embeddedSubtitles(burnInStyledSubtitles).map { SubtitleProfile(format = it, method = SubtitleDeliveryMethod.EMBED, didlMode = null, language = null, container = null) } +
            externalSubtitles(burnInStyledSubtitles).map { SubtitleProfile(format = it, method = SubtitleDeliveryMethod.EXTERNAL, didlMode = null, language = null, container = null) }

    private fun cond(type: ProfileConditionType, property: ProfileConditionValue, value: String) =
        ProfileCondition(condition = type, property = property, value = value, isRequired = false)

    companion object {
        const val DEFAULT_HLS_CONTAINER = "mp4"
        const val FALLBACK_HLS_CONTAINER = "ts"
        private val BASE_MANUAL_NON_SURROUND_CODECS = setOf("aac", "mp3", "opus", "flac", "vorbis", "alac")
        private val VIDEO_ORDER = listOf("hevc", "h264", "av1", "vp9")
        private val CODEC_PRIORITY = listOf(
            "eac3", "truehd", "mlp", "dts", "dca", "dts-hd", "ac3", "aac",
            "flac", "alac", "pcm_s24le", "pcm_s16le", "pcm_s32le", "opus", "vorbis", "mp3",
        )
        const val DIRECT_PLAY_CONTAINERS = "mkv,webm,mp4,m4v,mov,ts,mpegts,m2ts"

        /** Formats Media3 renders from inside the container. Anything else is burned in by the server. */
        val EMBEDDED_SUBTITLES = listOf("srt", "subrip", "ass", "ssa", "pgs", "pgssub", "dvdsub", "vobsub", "dvbsub", "mov_text", "vtt", "webvtt")

        /** Text formats fetched as separate files. */
        val EXTERNAL_SUBTITLES = listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt")

        /** Formats with their own fonts, positions and effects, which only the server can draw in full. */
        private val STYLED_SUBTITLES = setOf("ass", "ssa")

        fun isStyledSubtitle(codec: String?): Boolean = codec?.lowercase() in STYLED_SUBTITLES

        fun embeddedSubtitles(burnInStyled: Boolean): List<String> =
            if (burnInStyled) EMBEDDED_SUBTITLES - STYLED_SUBTITLES else EMBEDDED_SUBTITLES

        fun externalSubtitles(burnInStyled: Boolean): List<String> =
            if (burnInStyled) EXTERNAL_SUBTITLES - STYLED_SUBTITLES else EXTERNAL_SUBTITLES

        fun from(
            caps: DeviceCapabilities,
            settings: PlaybackSettings,
            ffmpegAvailable: Boolean = settings.ffmpegAudioEnabled,
        ): DeviceProfileBuilder = DeviceProfileBuilder(
            caps = caps,
            audioPolicy = AudioTrackPolicy.from(settings, caps, ffmpegAvailable),
            outputMode = settings.audioOutputMode,
            passthroughCodecs = settings.passthroughCodecs,
            ffmpegEnabled = ffmpegAvailable,
            burnInStyledSubtitles = settings.burnInStyledSubtitles,
        )
    }
}
