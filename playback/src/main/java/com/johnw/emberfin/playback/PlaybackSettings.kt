package com.johnw.emberfin.playback

import org.jellyfin.sdk.model.api.MediaSegmentType

/** What the player does when playback enters a media segment of a given type. */
enum class SegmentAction { SKIP_BUTTON, AUTO_SKIP, NEXT_UP, IGNORE }

/**
 * How the display refresh rate follows the video.
 * - OFF: never switch.
 * - SEAMLESS: ExoPlayer's strategy, only when the display can switch without a blank (default).
 * - ALWAYS: ask for the video's rate even if the TV blanks for a moment (needed for 29.97/59.94 fps
 *   on a 60 Hz output); done by setting the player window's preferred display mode.
 */
enum class FrameRateMode { OFF, SEAMLESS, ALWAYS }

/**
 * How audio output is routed to the TV or receiver.
 * - AUTO: Query Android device capabilities and decode unsupported formats (DTS, TrueHD, etc.) on TV via FFmpeg.
 * - OPTICAL_AC3: Optical / legacy ARC receiver limited to AC-3 5.1; transcodes other surround formats to AC-3.
 * - DECODE_PCM: Decode all audio on TV to PCM (disables bitstream passthrough).
 * - MANUAL: Pass through only the codecs enabled in [PassthroughCodecs].
 */
enum class AudioOutputMode { AUTO, OPTICAL_AC3, DECODE_PCM, MANUAL }

/** Compressed bitstream codecs allowed for passthrough when [AudioOutputMode.MANUAL] is active. */
data class PassthroughCodecs(
    val ac3: Boolean = true,
    val eac3: Boolean = true,
    val atmos: Boolean = true,
    val dts: Boolean = false,
    val dtsHd: Boolean = false,
    val trueHd: Boolean = false,
) {
    fun toCodecSet(): Set<String> = buildSet {
        if (ac3) add("ac3")
        if (eac3 || atmos) add("eac3")
        if (dts || dtsHd) {
            add("dts")
            add("dca")
        }
        if (trueHd) {
            add("truehd")
            add("mlp")
        }
    }

    val allowsAtmos: Boolean get() = eac3 && atmos
}

/** Player preferences, written by the settings screen (the app's `SettingsStore`). */
data class PlaybackSettings(
    /** Quality cap in bits/s. Files above it are transcoded down. */
    val maxStreamingBitrate: Int = DEFAULT_MAX_BITRATE,
    /** Rank DD+ Atmos above plain DD+. Off = treat them the same. */
    val preferAtmos: Boolean = true,
    val autoplayNext: Boolean = true,
    val nextUpCountdownMs: Long = 10_000,
    /** When an episode has no Outro segment, the countdown starts this long before the end. */
    val nextUpBeforeEndMs: Long = 30_000,
    val segmentActions: Map<MediaSegmentType, SegmentAction> = DEFAULT_SEGMENT_ACTIONS,
    val frameRateMode: FrameRateMode = FrameRateMode.SEAMLESS,
    val subtitleScale: Float = 1f,
    val subtitleBackground: Boolean = true,
    val audioOutputMode: AudioOutputMode = AudioOutputMode.AUTO,
    val passthroughCodecs: PassthroughCodecs = PassthroughCodecs(),
    val ffmpegAudioEnabled: Boolean = true,
    /** MANUAL: codecs whose passthrough failed while playing, decoded instead. Kept by the player, never saved. */
    val failedPassthrough: Set<String> = emptySet(),
    /** How much later the sound plays than the picture; negative = earlier (see [TimingRange.AUDIO_DELAY]). */
    val audioDelayMs: Int = 0,
    /** ASS/SSA subtitles are drawn into the picture by the server, with all their styling. */
    val burnInStyledSubtitles: Boolean = false,
) {
    companion object {
        const val DEFAULT_MAX_BITRATE = 120_000_000

        /** Options for the settings screen (bits/s). */
        val BITRATE_OPTIONS = listOf(120_000_000, 80_000_000, 40_000_000, 20_000_000, 10_000_000, 4_000_000)

        /** Subtitle size choices (label to scale). */
        val SUBTITLE_SCALES = listOf("Small" to 0.8f, "Medium" to 1f, "Large" to 1.25f, "Extra large" to 1.5f)

        val DEFAULT_SEGMENT_ACTIONS = mapOf(
            MediaSegmentType.INTRO to SegmentAction.SKIP_BUTTON,
            MediaSegmentType.RECAP to SegmentAction.SKIP_BUTTON,
            MediaSegmentType.PREVIEW to SegmentAction.SKIP_BUTTON,
            MediaSegmentType.COMMERCIAL to SegmentAction.AUTO_SKIP,
            MediaSegmentType.OUTRO to SegmentAction.NEXT_UP,
        )
    }
}
