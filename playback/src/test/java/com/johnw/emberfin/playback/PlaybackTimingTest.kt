package com.johnw.emberfin.playback

import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.ByteBuffer

class PlaybackTimingTest {
    /** Answers calls to [T] by method name; anything else gives 0, false or null. */
    private inline fun <reified T : Any> fake(crossinline answer: (name: String, args: List<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            answer(method.name, args.orEmpty().toList()) ?: when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                else -> null
            }
        } as T

    @Test fun `timing values snap to a step and stay within the limits`() {
        assertEquals(500, TimingRange.AUDIO_DELAY.clean(900))
        assertEquals(-500, TimingRange.AUDIO_DELAY.clean(-900))
        assertEquals(120, TimingRange.AUDIO_DELAY.clean(118))
        assertEquals(-120, TimingRange.AUDIO_DELAY.clean(-118))
        assertEquals(10_000, TimingRange.SUBTITLE_OFFSET.clean(Int.MAX_VALUE))
        assertEquals(-300, TimingRange.SUBTITLE_OFFSET.clean(-300))
    }

    // --- Audio delay ---

    private var sinkPositionUs = 0L
    private var delayMs = 0
    private val sink = DelayedAudioSink(fake { name, _ -> if (name == "getCurrentPositionUs") sinkPositionUs else null }) { delayMs }

    @Test fun `a positive delay puts the clock ahead of the sound`() {
        // The picture follows the clock: at 10 s of sound the 10.2 s frame shows, so the sound is 0.2 s late.
        sinkPositionUs = 10_000_000
        delayMs = 200
        assertEquals(10_200_000, sink.getCurrentPositionUs(false))
        delayMs = -200
        assertEquals(9_800_000, sink.getCurrentPositionUs(false))
        delayMs = 0
        assertEquals(10_000_000, sink.getCurrentPositionUs(false))
    }

    @Test fun `a position that isn't known yet stays unknown`() {
        delayMs = 200
        sinkPositionUs = AudioSink.CURRENT_POSITION_NOT_SET
        assertEquals(AudioSink.CURRENT_POSITION_NOT_SET, sink.getCurrentPositionUs(false))
    }

    @Test fun `with a negative delay the clock waits at the start instead of going before it`() {
        delayMs = -300
        sink.handleBuffer(ByteBuffer.allocate(0), 5_000_000, 1)
        sink.handleBuffer(ByteBuffer.allocate(0), 5_100_000, 1)
        sinkPositionUs = 5_000_000
        assertEquals(5_000_000, sink.getCurrentPositionUs(false))
        sinkPositionUs = 5_200_000
        assertEquals(5_000_000, sink.getCurrentPositionUs(false))
        sinkPositionUs = 6_000_000
        assertEquals(5_700_000, sink.getCurrentPositionUs(false))
        // A seek back: the new start counts.
        sink.flush()
        sink.handleBuffer(ByteBuffer.allocate(0), 1_000_000, 1)
        sinkPositionUs = 1_100_000
        assertEquals(1_000_000, sink.getCurrentPositionUs(false))
    }

    // --- Subtitle offset ---

    private class OnePeriod(private val durationUs: Long) : Timeline() {
        override fun getWindowCount() = 1
        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long) = window
        override fun getPeriodCount() = 1
        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period = period.set(null, UID, 0, durationUs, 0)
        override fun getIndexOfPeriod(uid: Any) = if (uid == UID) 0 else C.INDEX_UNSET
        override fun getUidOfPeriod(periodIndex: Int): Any = UID
    }

    private var offsetMs = 0
    private var streamFinal = false
    private var readToEnd = false
    private var innerEnded = false
    private val calls = mutableListOf<Pair<String, List<Any?>>>()
    private val renderer = OffsetTextRenderer(
        fake<Renderer> { name, args ->
            calls += name to args
            when (name) {
                "isEnded" -> innerEnded
                "isCurrentStreamFinal" -> streamFinal
                "hasReadStreamToEnd" -> readToEnd
                else -> null
            }
        },
    ) { offsetMs }

    private fun enable(durationUs: Long = 60 * SECOND) {
        renderer.setTimeline(OnePeriod(durationUs))
        renderer.enable(
            RendererConfiguration.DEFAULT, emptyArray(), fake<SampleStream> { _, _ -> null },
            BASE + 5 * SECOND, false, true, BASE + 5 * SECOND, BASE, MediaSource.MediaPeriodId(UID),
        )
    }

    private fun lastCall(name: String) = calls.last { it.first == name }.second

    @Test fun `later subtitles - the renderer is told it's earlier`() {
        offsetMs = 2_000
        enable()
        assertEquals(BASE + 3 * SECOND, lastCall("enable")[3])
        // Media3 starts from the stream's start position; the stream's own offset must not move.
        assertEquals(BASE + 3 * SECOND, lastCall("enable")[6])
        assertEquals(BASE, lastCall("enable")[7])
        renderer.render(BASE + 10 * SECOND, 77)
        assertEquals(listOf<Any?>(BASE + 8 * SECOND, 77L), lastCall("render"))
        renderer.resetPosition(BASE + 20 * SECOND, true)
        assertEquals(listOf<Any?>(BASE + 18 * SECOND, true), lastCall("resetPosition"))
    }

    @Test fun `earlier subtitles and a change while playing`() {
        enable()
        renderer.render(BASE + 10 * SECOND, 0)
        assertEquals(BASE + 10 * SECOND, lastCall("render")[0])
        offsetMs = -1_500
        renderer.render(BASE + 10 * SECOND, 0)
        assertEquals(BASE + 11_500_000, lastCall("render")[0])
    }

    @Test fun `ended once the final stream is read to the end`() {
        enable()
        renderer.render(BASE + 30 * SECOND, 0)
        assertFalse(renderer.isEnded)
        readToEnd = true
        assertFalse("read, but another stream may follow", renderer.isEnded)
        streamFinal = true
        assertTrue(renderer.isEnded)
    }

    @Test fun `later subtitles that are still unread don't hold up the end`() {
        offsetMs = 10_000
        enable()
        renderer.render(BASE + 60 * SECOND - 1, 0)
        assertFalse(renderer.isEnded)
        renderer.render(BASE + 60 * SECOND, 0)
        assertTrue(renderer.isEnded)
        // A seek back: not ended any more.
        renderer.resetPosition(BASE + 20 * SECOND, true)
        assertFalse(renderer.isEnded)
    }

    @Test fun `an unknown length leaves the end to the renderer`() {
        enable(durationUs = C.TIME_UNSET)
        renderer.render(BASE + 500 * SECOND, 0)
        assertFalse(renderer.isEnded)
        innerEnded = true
        assertTrue(renderer.isEnded)
    }

    private companion object {
        const val SECOND = 1_000_000L
        /** Media3's renderer times start far from zero. */
        const val BASE = 1_000_000_000_000L
        const val UID = "period"
    }
}
