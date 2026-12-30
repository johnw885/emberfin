package com.johnw.emberfin.playback

import org.jellyfin.sdk.model.api.MediaSegmentDto
import org.jellyfin.sdk.model.api.MediaSegmentType

data class Segment(val type: MediaSegmentType, val startMs: Long, val endMs: Long) {
    val lengthMs: Long get() = endMs - startMs
    operator fun contains(positionMs: Long) = positionMs in startMs until endMs

    companion object {
        fun from(dto: MediaSegmentDto) = Segment(dto.type, dto.startTicks / 10_000, dto.endTicks / 10_000)

        /**
         * The [segments] to shade on the seek bar of a title of [durationMs]: no detection noise, no
         * credits that start too early to be true (see [CreditsWindow]), nothing past the end.
         */
        fun forSeekBar(segments: List<Segment>, durationMs: Long): List<Segment> = segments
            .filter { it.lengthMs >= SegmentController.MIN_SEGMENT_MS && it.startMs < durationMs }
            .filter { it.type != MediaSegmentType.OUTRO || CreditsWindow.isPlausible(it.startMs, durationMs) }
            .map { it.copy(endMs = it.endMs.coerceAtMost(durationMs)) }
            .sortedBy { it.startMs }
    }
}

/** What the player shows for segments right now. */
sealed interface SegmentUi {
    data object None : SegmentUi
    data class SkipButton(val segment: Segment) : SegmentUi
    /** Next-episode card. [remainingMs] is null when autoplay is off (the card waits for the user). */
    data class NextUp(val remainingMs: Long?, val totalMs: Long) : SegmentUi
    /** The credits of a title with nothing after it (a movie): the "More like this" panel. */
    data object Credits : SegmentUi
}

/** Something the player must do. */
sealed interface SegmentCommand {
    data class SeekTo(val positionMs: Long) : SegmentCommand
    data object PlayNext : SegmentCommand
}

/**
 * The skip / next-episode state machine, driven by playback position (so pausing freezes the
 * countdown). Per segment type, [PlaybackSettings.segmentActions] decides: a Skip button,
 * auto-skip, or the next-episode countdown. Without an Outro segment the countdown starts
 * [PlaybackSettings.nextUpBeforeEndMs] before the end.
 */
class SegmentController(
    segments: List<Segment>,
    private val durationMs: Long,
    /** Whether something plays after this. Null = still being looked up: the credits do nothing until then. */
    var hasNext: Boolean?,
    private val settings: PlaybackSettings = PlaybackSettings(),
) {
    private val segments = segments.filter { it.lengthMs >= MIN_SEGMENT_MS }.sortedBy { it.startMs }

    var ui: SegmentUi = SegmentUi.None
        private set

    private val dismissed = mutableSetOf<Segment>()
    private val autoSkipped = mutableSetOf<Segment>()
    private var nextUpAnchorMs: Long? = null
    private var nextUpCancelled = false
    private var nextFired = false
    private var lastPositionMs = 0L
    private var creditsDismissed = false

    /** An Outro that starts implausibly early (a misdetected segment) would cut the episode short. */
    private val outroStartMs: Long? = this.segments
        .lastOrNull { action(it) == SegmentAction.NEXT_UP && CreditsWindow.isPlausible(it.startMs, durationMs) }?.startMs

    /** Where the next-episode countdown starts, or null when there's no next episode. */
    val nextUpStartMs: Long?
        get() = if (hasNext != true) null
        else outroStartMs ?: (durationMs - settings.nextUpBeforeEndMs).takeIf { durationMs > 2 * settings.nextUpBeforeEndMs }

    /**
     * Where the "More like this" panel opens over the credits when there's no next episode:
     * the Outro segment's start, if [CreditsWindow] finds it plausible. Without one the panel only
     * appears when the file ends.
     */
    val creditsStartMs: Long? get() = if (hasNext == false) outroStartMs else null

    /** Call on every position tick. Returns a command when playback must change. */
    fun update(positionMs: Long, userSeeking: Boolean = false): SegmentCommand? {
        lastPositionMs = positionMs
        dismissed.retainAll { positionMs in it }
        if (userSeeking) {
            ui = SegmentUi.None
            return null
        }

        // Next-episode countdown wins over everything else.
        val start = nextUpStartMs
        if (start != null && positionMs >= start) {
            if (!nextUpCancelled && !nextFired) {
                var anchor = nextUpAnchorMs ?: positionMs.also { nextUpAnchorMs = it }
                // B3: Rewinding inside the Outro must not push remainingMs above nextUpCountdownMs.
                if (positionMs < anchor) {
                    anchor = positionMs
                    nextUpAnchorMs = positionMs
                }
                if (!settings.autoplayNext) {
                    ui = SegmentUi.NextUp(null, settings.nextUpCountdownMs)
                    return null
                }
                val remaining = settings.nextUpCountdownMs - (positionMs - anchor)
                if (remaining <= 0) return playNext()
                ui = SegmentUi.NextUp(remaining, settings.nextUpCountdownMs)
                return null
            }
        } else {
            // Rewound before the credits: the countdown may start again later.
            nextUpAnchorMs = null
            nextUpCancelled = false
        }

        val credits = creditsStartMs
        if (credits != null) {
            if (positionMs < credits) {
                creditsDismissed = false
            } else if (!creditsDismissed) {
                ui = SegmentUi.Credits
                return null
            }
        }

        val current = segments.firstOrNull { positionMs in it && positionMs < it.endMs - END_MARGIN_MS }
        ui = SegmentUi.None
        if (current == null) return null
        return when (action(current)) {
            SegmentAction.AUTO_SKIP -> if (autoSkipped.add(current)) SegmentCommand.SeekTo(current.endMs) else null
            SegmentAction.SKIP_BUTTON -> {
                if (current !in dismissed) ui = SegmentUi.SkipButton(current)
                null
            }
            SegmentAction.NEXT_UP, SegmentAction.IGNORE -> null
        }
    }

    /** OK on the Skip button. */
    fun onSkipPressed(): SegmentCommand? {
        val skip = ui as? SegmentUi.SkipButton ?: return null
        ui = SegmentUi.None
        dismissed += skip.segment
        return SegmentCommand.SeekTo(skip.segment.endMs)
    }

    /** "Next Episode" pressed (on the countdown card or in the overlay). */
    fun onPlayNextPressed(): SegmentCommand? = if (hasNext == true && !nextFired) playNext() else null

    /** Back while a Skip button or the countdown shows: hide it. Returns false when there was nothing to hide. */
    fun onBack(): Boolean = when (val current = ui) {
        is SegmentUi.SkipButton -> {
            dismissed += current.segment
            ui = SegmentUi.None
            true
        }
        is SegmentUi.NextUp -> {
            nextUpCancelled = true
            ui = SegmentUi.None
            true
        }
        SegmentUi.Credits -> {
            creditsDismissed = true
            ui = SegmentUi.None
            true
        }
        SegmentUi.None -> false
    }

    /** The file played to its end. */
    fun onEnded(): SegmentCommand? =
        if (hasNext == true && settings.autoplayNext && !nextFired && !nextUpCancelled) playNext() else null

    private fun playNext(): SegmentCommand {
        nextFired = true
        ui = SegmentUi.None
        return SegmentCommand.PlayNext
    }

    private fun action(segment: Segment): SegmentAction =
        settings.segmentActions[segment.type] ?: SegmentAction.IGNORE

    companion object {
        /** Segments shorter than this are detection noise. */
        const val MIN_SEGMENT_MS = 2_000L
        /** Hide the Skip button in a segment's last second; skipping would gain nothing. */
        const val END_MARGIN_MS = 1_000L
    }
}
