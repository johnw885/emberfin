package com.johnw.emberfin.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** How far a timing control goes, and in what steps. Positive values always mean "later". */
enum class TimingRange(val maxMs: Int, val stepMs: Int) {
    /** Sound later (positive) or earlier than the picture. */
    AUDIO_DELAY(maxMs = 500, stepMs = 10),

    /** Subtitles later (positive) or earlier than the picture. */
    SUBTITLE_OFFSET(maxMs = 10_000, stepMs = 100),
    ;

    /** [ms] on a whole step and within the limits. */
    fun clean(ms: Int): Int = (ms.coerceIn(-maxMs, maxMs) / stepMs.toDouble()).roundToInt() * stepMs
}

/**
 * Plays the sound [delayMs] later than the picture (negative: earlier).
 *
 * The sound itself is untouched, so this works for passthrough too: the sink's position is the
 * clock the picture follows, and adding the delay to it puts the picture that far ahead of the sound.
 * Lowering the delay holds the picture for the difference: the renderers never let the clock go back.
 */
@OptIn(UnstableApi::class)
internal class DelayedAudioSink(sink: AudioSink, private val delayMs: () -> Int) : ForwardingAudioSink(sink) {
    /** Where the sound starts after a flush (a load or a seek). */
    private var startUs = C.TIME_UNSET

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val positionUs = super.getCurrentPositionUs(sourceEnded)
        if (positionUs == AudioSink.CURRENT_POSITION_NOT_SET) return positionUs
        val delayedUs = positionUs + delayMs() * 1_000L
        // Right after a seek the renderers do take a step back, so with a negative delay the clock
        // would start before the position asked for (before 0 at the start of a title): wait there instead.
        return if (startUs == C.TIME_UNSET) delayedUs else maxOf(delayedUs, minOf(startUs, positionUs))
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (startUs == C.TIME_UNSET) startUs = presentationTimeUs
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    }

    override fun flush() {
        startUs = C.TIME_UNSET
        super.flush()
    }

    override fun reset() {
        startUs = C.TIME_UNSET
        super.reset()
    }
}

/**
 * Shows subtitles [offsetMs] later than the file says (negative: earlier), by telling the text
 * renderer it's that much earlier than it is. Media3's TextRenderer is final, hence a wrapper.
 */
@OptIn(UnstableApi::class)
internal class OffsetTextRenderer(renderer: Renderer, private val offsetMs: () -> Int) : ForwardingRenderer(renderer) {
    private var timeline: Timeline = Timeline.EMPTY
    private val period = Timeline.Period()
    private var periodId: MediaSource.MediaPeriodId? = null
    private var streamOffsetUs = 0L
    /** The player's own position, without the offset. */
    private var positionUs = C.TIME_UNSET

    private fun shifted(positionUs: Long) = positionUs - offsetMs() * 1_000L

    override fun enable(
        configuration: RendererConfiguration,
        formats: Array<out Format>,
        stream: SampleStream,
        positionUs: Long,
        joining: Boolean,
        mayRenderStartOfStream: Boolean,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        this.positionUs = positionUs
        streamOffsetUs = offsetUs
        periodId = mediaPeriodId
        // BaseRenderer starts from startPositionUs, not positionUs.
        super.enable(
            configuration, formats, stream, shifted(positionUs), joining, mayRenderStartOfStream,
            shifted(startPositionUs), offsetUs, mediaPeriodId,
        )
    }

    override fun replaceStream(
        formats: Array<out Format>,
        stream: SampleStream,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        streamOffsetUs = offsetUs
        periodId = mediaPeriodId
        super.replaceStream(formats, stream, startPositionUs, offsetUs, mediaPeriodId)
    }

    override fun setTimeline(timeline: Timeline) {
        this.timeline = timeline
        super.setTimeline(timeline)
    }

    override fun resetPosition(positionUs: Long, sampleStreamIsResetToKeyFrame: Boolean) {
        this.positionUs = positionUs
        super.resetPosition(shifted(positionUs), sampleStreamIsResetToKeyFrame)
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        this.positionUs = positionUs
        super.render(shifted(positionUs), elapsedRealtimeUs)
    }

    /**
     * Media3 tells only a real TextRenderer where the title ends, so that a subtitle running past the
     * end doesn't hold it up. This does the same: a stream read to its end is done, and so is one whose
     * time is over. The second matters for later subtitles: the renderer reads at most a second
     * ahead of its shifted time, so the last lines may still be unread when the title ends.
     */
    override fun isEnded(): Boolean =
        super.isEnded() || (isCurrentStreamFinal && hasReadStreamToEnd()) || isPastStreamEnd()

    private fun isPastStreamEnd(): Boolean {
        val endUs = streamEndUs() ?: return false
        return positionUs != C.TIME_UNSET && positionUs >= endUs
    }

    private fun streamEndUs(): Long? {
        val index = periodId?.let { timeline.getIndexOfPeriod(it.periodUid) } ?: return null
        if (index == C.INDEX_UNSET) return null
        val durationUs = timeline.getPeriod(index, period).durationUs
        return if (durationUs == C.TIME_UNSET) null else streamOffsetUs + durationUs
    }
}
