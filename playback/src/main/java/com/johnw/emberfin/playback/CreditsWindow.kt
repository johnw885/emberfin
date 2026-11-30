package com.johnw.emberfin.playback

/**
 * Whether a credits (Outro) start is believable enough to open "More like this" over it.
 *
 * Segment detection is sometimes wrong: a chapter named "Final Scene / End Titles" starts at the
 * final scene, a black-frame match can land mid-film. Credits only ever run in the last part of a
 * film, so an Outro is trusted only when it starts in the last [FRACTION] of the runtime, at least
 * a short film's [MIN_WINDOW_MS] (but never more than a quarter of it) and at most [MAX_WINDOW_MS].
 * Anything earlier is ignored and post-play waits for the end of the file.
 */
object CreditsWindow {
    const val FRACTION = 0.12
    const val MIN_WINDOW_MS = 5 * 60_000L
    const val MAX_WINDOW_MS = 20 * 60_000L

    /** How long before the end credits may start, for a title of [durationMs]. 0 when unknown. */
    fun windowMs(durationMs: Long): Long {
        if (durationMs <= 0) return 0
        val floor = minOf(MIN_WINDOW_MS, durationMs / 4)
        return (durationMs * FRACTION).toLong().coerceIn(floor, MAX_WINDOW_MS)
    }

    fun isPlausible(startMs: Long, durationMs: Long): Boolean =
        durationMs > 0 && startMs in (durationMs - windowMs(durationMs)) until durationMs
}
