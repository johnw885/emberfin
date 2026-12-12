package com.johnw.emberfin.playback

/**
 * Decides whether a player error should move down the fallback chain
 * (direct play -> direct stream -> transcode). Only decoder, audio-output and container errors
 * qualify; network and server errors would fail the same way at every tier.
 */
object FallbackPolicy {
    // Media3 PlaybackException error codes (copied so this stays plain Kotlin).
    const val ERROR_PARSING_CONTAINER_MALFORMED = 3001
    const val ERROR_PARSING_CONTAINER_UNSUPPORTED = 3003
    const val ERROR_DECODER_INIT_FAILED = 4001
    const val ERROR_DECODER_QUERY_FAILED = 4002
    const val ERROR_DECODING_FAILED = 4003
    const val ERROR_DECODING_FORMAT_EXCEEDS_CAPABILITIES = 4004
    const val ERROR_DECODING_FORMAT_UNSUPPORTED = 4005
    const val ERROR_AUDIO_TRACK_INIT_FAILED = 5001
    const val ERROR_AUDIO_TRACK_WRITE_FAILED = 5002

    private val FALLBACK_ERRORS = setOf(
        ERROR_PARSING_CONTAINER_MALFORMED, ERROR_PARSING_CONTAINER_UNSUPPORTED,
        ERROR_DECODER_INIT_FAILED, ERROR_DECODER_QUERY_FAILED, ERROR_DECODING_FAILED,
        ERROR_DECODING_FORMAT_EXCEEDS_CAPABILITIES, ERROR_DECODING_FORMAT_UNSUPPORTED,
        ERROR_AUDIO_TRACK_INIT_FAILED, ERROR_AUDIO_TRACK_WRITE_FAILED,
    )

    fun next(tier: PlaybackTier): PlaybackTier? = when (tier) {
        PlaybackTier.DIRECT_PLAY -> PlaybackTier.DIRECT_STREAM
        PlaybackTier.DIRECT_STREAM -> PlaybackTier.TRANSCODE
        PlaybackTier.TRANSCODE -> null
    }

    /** The tier to retry at, or null to give up and show the error. */
    fun onError(errorCode: Int, current: PlaybackTier): PlaybackTier? =
        if (qualifies(errorCode)) next(current) else null

    /** A decoder, audio-output or container error: the kind a simpler stream can fix. */
    fun qualifies(errorCode: Int): Boolean = errorCode in FALLBACK_ERRORS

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
