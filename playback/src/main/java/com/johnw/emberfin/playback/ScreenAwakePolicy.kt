package com.johnw.emberfin.playback

import androidx.media3.common.Player

/**
 * When the player keeps the TV's screen on (the window's FLAG_KEEP_SCREEN_ON), so the system
 * screensaver never starts mid-film but still starts once the viewer has paused or stopped for a
 * while. Pure, so it's unit-tested.
 *
 * - Playing or buffering: keep the screen on.
 * - Paused, ended, failed or idle: keep it on for [graceMs] more, then let it go. The grace is the
 *   TV's own screensaver timeout, because Android starts the screensaver as soon as the flag drops
 *   if the last remote press was longer ago than that. Without it, a pause the player makes by
 *   itself ("Are you still watching?", the end of a film, a refresh-rate switch) would bring up
 *   the screensaver at once after two hours of hands-off watching. With it, every pause gets the
 *   full timeout, as if the remote had just been pressed.
 */
object ScreenAwakePolicy {
    /** Playing, or about to (buffering with play pressed). */
    fun isActive(playWhenReady: Boolean, playbackState: Int): Boolean =
        playWhenReady && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING)

    /**
     * Whether the screen stays on now: active, or inactive for less than [graceMs].
     * [inactiveSinceMs] is when playback last stopped being active (null: it is active).
     */
    fun keepScreenOn(inactiveSinceMs: Long?, nowMs: Long, graceMs: Long): Boolean =
        inactiveSinceMs == null || nowMs - inactiveSinceMs < graceMs

    /** The grace after a pause, from the TV's screen-off timeout setting (null: unreadable). */
    fun graceMs(systemTimeoutMs: Long?): Long =
        (systemTimeoutMs?.takeIf { it > 0 } ?: DEFAULT_GRACE_MS).coerceIn(MIN_GRACE_MS, MAX_GRACE_MS)

    const val DEFAULT_GRACE_MS = 10 * 60_000L
    const val MIN_GRACE_MS = 60_000L
    const val MAX_GRACE_MS = 30 * 60_000L
}
