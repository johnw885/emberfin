package com.johnw.emberfin.playback

/** What a play or pause from the Media3 session does (the remote's media keys, HDMI-CEC, Google TV). */
enum class SessionPlayAction {
    /** The player screen took it (Play on "Are you still watching?" = Continue). */
    HANDLED,
    PLAY,
    PAUSE,
    /** Play while the TV switches refresh rate: playback starts by itself once the picture is back. */
    KEEP_WAITING,
    /** Pause while the TV switches refresh rate: stop waiting and stay paused. */
    CANCEL_HOLD,
}

/**
 * Media keys and HDMI-CEC reach the player through the [androidx.media3.session.MediaSession],
 * not the screen's key handler, so they get the same rules here. Pure, so it's unit-tested.
 */
object SessionPlayPolicy {
    fun decide(play: Boolean, holdingForDisplay: Boolean, handledByScreen: Boolean): SessionPlayAction = when {
        handledByScreen -> SessionPlayAction.HANDLED
        holdingForDisplay -> if (play) SessionPlayAction.KEEP_WAITING else SessionPlayAction.CANCEL_HOLD
        play -> SessionPlayAction.PLAY
        else -> SessionPlayAction.PAUSE
    }

    /**
     * Whether playback starts when the refresh-rate hold ends, after [action]: Play during the hold
     * (even one that began paused, like a SyncPlay load) starts it then; anything else keeps [current].
     */
    fun resumeAfterHold(current: Boolean, action: SessionPlayAction): Boolean = when (action) {
        SessionPlayAction.KEEP_WAITING -> true
        SessionPlayAction.CANCEL_HOLD -> false
        else -> current
    }
}
