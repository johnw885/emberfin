package com.johnw.emberfin.playback

/**
 * Decides whether a player error should move down the fallback chain
 * (direct play -> direct stream (fMP4) -> direct stream (TS) -> transcode).
 * Only decoder, audio-output, container-parsing and unspecified HLS IO errors qualify;
 * network/HTTP errors would fail the same way at every tier.
 */
object FallbackPolicy {
    // Media3 PlaybackException error codes (copied so this stays plain Kotlin).
    const val ERROR_IO_UNSPECIFIED = 2000
    const val ERROR_PARSING_CONTAINER_MALFORMED = 3001
    const val ERROR_PARSING_MANIFEST_MALFORMED = 3002
    const val ERROR_PARSING_CONTAINER_UNSUPPORTED = 3003
    const val ERROR_PARSING_MANIFEST_UNSUPPORTED = 3004
    const val ERROR_DECODER_INIT_FAILED = 4001
    const val ERROR_DECODER_QUERY_FAILED = 4002
    const val ERROR_DECODING_FAILED = 4003
    const val ERROR_DECODING_FORMAT_EXCEEDS_CAPABILITIES = 4004
    const val ERROR_DECODING_FORMAT_UNSUPPORTED = 4005
    const val ERROR_AUDIO_TRACK_INIT_FAILED = 5001
    const val ERROR_AUDIO_TRACK_WRITE_FAILED = 5002

    data class FallbackStep(
        val tier: PlaybackTier,
        val hlsContainer: String = DeviceProfileBuilder.DEFAULT_HLS_CONTAINER,
    )

    private val FALLBACK_ERRORS = setOf(
        ERROR_PARSING_CONTAINER_MALFORMED, ERROR_PARSING_MANIFEST_MALFORMED,
        ERROR_PARSING_CONTAINER_UNSUPPORTED, ERROR_PARSING_MANIFEST_UNSUPPORTED,
        ERROR_DECODER_INIT_FAILED, ERROR_DECODER_QUERY_FAILED, ERROR_DECODING_FAILED,
        ERROR_DECODING_FORMAT_EXCEEDS_CAPABILITIES, ERROR_DECODING_FORMAT_UNSUPPORTED,
        ERROR_AUDIO_TRACK_INIT_FAILED, ERROR_AUDIO_TRACK_WRITE_FAILED,
    )

    private val FMP4_FALLBACK_ERRORS = setOf(
        ERROR_IO_UNSPECIFIED,
        ERROR_PARSING_CONTAINER_MALFORMED,
        ERROR_PARSING_MANIFEST_MALFORMED,
        ERROR_PARSING_CONTAINER_UNSUPPORTED,
        ERROR_PARSING_MANIFEST_UNSUPPORTED,
    )

    fun next(tier: PlaybackTier): PlaybackTier? = when (tier) {
        PlaybackTier.DIRECT_PLAY -> PlaybackTier.DIRECT_STREAM
        PlaybackTier.DIRECT_STREAM -> PlaybackTier.TRANSCODE
        PlaybackTier.TRANSCODE -> null
    }

    /** The tier to retry at, or null to give up and show the error. */
    fun onError(errorCode: Int, current: PlaybackTier): PlaybackTier? =
        if (qualifies(errorCode)) next(current) else null

    /**
     * Container-aware fallback: when fMP4 (`mp4`) HLS fails with a parsing or unspecified IO error,
     * step to MPEG-TS (`ts`) at the same tier before escalating to full video transcoding.
     */
    fun onError(errorCode: Int, current: PlaybackTier, hlsContainer: String): FallbackStep? = when (current) {
        // "Unspecified" on the original file is an extractor that choked on it (a dropped connection
        // has its own codes): the server's repackaged stream gets around that.
        PlaybackTier.DIRECT_PLAY ->
            if (qualifies(errorCode) || errorCode == ERROR_IO_UNSPECIFIED) FallbackStep(PlaybackTier.DIRECT_STREAM, DeviceProfileBuilder.DEFAULT_HLS_CONTAINER) else null
        PlaybackTier.DIRECT_STREAM -> when {
            hlsContainer == DeviceProfileBuilder.DEFAULT_HLS_CONTAINER && isFmp4FallbackError(errorCode) ->
                FallbackStep(PlaybackTier.DIRECT_STREAM, DeviceProfileBuilder.FALLBACK_HLS_CONTAINER)
            qualifies(errorCode) ->
                FallbackStep(PlaybackTier.TRANSCODE, hlsContainer)
            else -> null
        }
        PlaybackTier.TRANSCODE -> when {
            hlsContainer == DeviceProfileBuilder.DEFAULT_HLS_CONTAINER && (isFmp4FallbackError(errorCode) || qualifies(errorCode)) ->
                FallbackStep(PlaybackTier.TRANSCODE, DeviceProfileBuilder.FALLBACK_HLS_CONTAINER)
            else -> null
        }
    }

    /**
     * The codecs to decode from now on, when the error is the audio output refusing one the user
     * forced through in [AudioOutputMode.MANUAL]; empty for any other error. The same stream is
     * then retried with them decoded, before the chain above changes the stream itself.
     */
    fun failedPassthrough(errorCode: Int, audioMime: String?, settings: PlaybackSettings): Set<String> {
        if (settings.audioOutputMode != AudioOutputMode.MANUAL) return emptySet()
        if (errorCode != ERROR_AUDIO_TRACK_INIT_FAILED && errorCode != ERROR_AUDIO_TRACK_WRITE_FAILED) return emptySet()
        val codecs = ManualPassthrough.codecsFor(audioMime)
        val forced = settings.passthroughCodecs.toCodecSet() - settings.failedPassthrough
        return if (codecs.any { it in forced }) codecs else emptySet()
    }

    /** A decoder, audio-output or container error: the kind a simpler stream can fix. */
    fun qualifies(errorCode: Int): Boolean = errorCode in FALLBACK_ERRORS

    /** The container itself couldn't be read, whichever of its tracks play: direct play of this file won't work. */
    fun isContainerError(errorCode: Int): Boolean =
        errorCode == ERROR_PARSING_CONTAINER_MALFORMED || errorCode == ERROR_PARSING_CONTAINER_UNSUPPORTED

    /** True for errors that an fMP4 -> MPEG-TS HLS container switch can recover from. */
    fun isFmp4FallbackError(errorCode: Int): Boolean = errorCode in FMP4_FALLBACK_ERRORS

    /** Media3's IO error codes (2000–2999): the stream from the server failed, not this device's decoders. */
    fun isIoError(errorCode: Int): Boolean = errorCode in 2000..2999

    /** An error this close to the end counts as the end (see [isNearEnd]). */
    const val NEAR_END_MS = 20_000L

    /**
     * True when an error at [positionMs] came in the last seconds of a [durationMs] stream (at most
     * [NEAR_END_MS], and at most 5 % of a short one). A stream that breaks there (an HLS segment
     * Media3 can't parse, a server that closes the file early) is better finished than shown as
     * an error: the next episode or "More like this" follows as usual.
     */
    fun isNearEnd(positionMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 0 || positionMs <= 0) return false
        return durationMs - positionMs <= minOf(NEAR_END_MS, durationMs / 20)
    }
}
