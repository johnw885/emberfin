package com.johnw.emberfin.playback

import com.johnw.emberfin.playback.Fixtures.source
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.PlaybackErrorCode
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** Report ordering, near-end errors and the one-call PlaybackInfo shortcut (audit 2026-12-12). */
class AuditFixesTest {
    // --- SerialQueue: reports run one at a time, in the order they were made ---

    @Test fun `a later report waits for an earlier slow one`() = runBlocking {
        val log = Collections.synchronizedList(mutableListOf<String>())
        val queue = SerialQueue(this, Dispatchers.Default)
        val gate = CompletableDeferred<Unit>()
        val jobs = listOf(
            queue.submit { log += "start:begin"; gate.await(); log += "start:end" },
            queue.submit { log += "progress" },
            queue.submit { log += "stop" },
        )
        gate.complete(Unit)
        jobs.joinAll()
        assertEquals(listOf("start:begin", "start:end", "progress", "stop"), log)
    }

    // --- Latest: progress coalesces while the queue is busy ---

    @Test fun `only one job is scheduled while one is pending, and it gets the newest value`() {
        val latest = Latest<Int>()
        assertTrue(latest.offer(1))
        assertFalse(latest.offer(2))
        assertFalse(latest.offer(3))
        assertEquals(3, latest.take())
        assertEquals(null, latest.take())
        assertTrue(latest.offer(4))
        assertEquals(4, latest.take())
    }

    @Test fun `progress behind a slow report goes out once, with the newest position`() = runBlocking {
        val sent = Collections.synchronizedList(mutableListOf<String>())
        val queue = SerialQueue(this, Dispatchers.Default)
        val latest = Latest<Long>()
        val gate = CompletableDeferred<Unit>()
        fun progress(ms: Long) {
            if (!latest.offer(ms)) return
            queue.submit { latest.take()?.let { sent += "progress:$it" } }
        }
        val jobs = mutableListOf(queue.submit { gate.await(); sent += "start" })
        progress(10_000); progress(20_000); progress(30_000)
        jobs += queue.submit { sent += "stop" }
        gate.complete(Unit)
        jobs.joinAll()
        assertEquals(listOf("start", "progress:30000", "stop"), sent)
    }

    // --- Errors in a stream's last seconds count as its end ---

    @Test fun `error in the last seconds is the end`() {
        val episode = 45 * 60_000L
        assertTrue(FallbackPolicy.isNearEnd(episode - 2_000, episode))
        assertTrue(FallbackPolicy.isNearEnd(episode - 20_000, episode))
        assertFalse(FallbackPolicy.isNearEnd(episode - 21_000, episode))
        assertFalse(FallbackPolicy.isNearEnd(10 * 60_000L, episode))
    }

    @Test fun `short clips get a proportionally short window`() {
        val clip = 60_000L // 5 % = 3 s
        assertTrue(FallbackPolicy.isNearEnd(57_500, clip))
        assertFalse(FallbackPolicy.isNearEnd(50_000, clip))
    }

    @Test fun `unknown duration or position is never the end`() {
        assertFalse(FallbackPolicy.isNearEnd(5_000, 0))
        assertFalse(FallbackPolicy.isNearEnd(0, 60_000))
    }

    @Test fun `IO errors are told apart from decoder errors`() {
        assertTrue(FallbackPolicy.isIoError(2000))
        assertTrue(FallbackPolicy.isIoError(2001))
        assertFalse(FallbackPolicy.isIoError(FallbackPolicy.ERROR_DECODING_FAILED))
        assertTrue(FallbackPolicy.qualifies(FallbackPolicy.ERROR_DECODING_FAILED))
        assertFalse(FallbackPolicy.qualifies(2000))
    }

    // --- PlaybackInfo: skip the second call when the first already answers it ---

    private val itemId = UUID(0L, 1L)
    private val asked = PlaybackRequest(itemId, UUID(0L, 2L), 120_000_000)
    private val src = source(defaultAudio = 2, defaultSubtitle = -1)
    private fun info(vararg s: org.jellyfin.sdk.model.api.MediaSourceInfo, error: PlaybackErrorCode? = null) =
        PlaybackInfoResponse(mediaSources = s.toList(), playSessionId = "ps1", errorCode = error)
    private fun resolved(audio: Int?, subtitle: Int?) = asked.copy(mediaSourceId = src.id, audioStreamIndex = audio, subtitleStreamIndex = subtitle)

    @Test fun `server defaults that match the choice need no second call`() {
        assertTrue(PlaybackNegotiator.answersAlready(info(src), asked, resolved(2, -1)))
    }

    @Test fun `a different audio track needs the second call`() {
        // The file's default is TrueHD (1); the policy picked AC-3 (2).
        val trueHdDefault = source(defaultAudio = 1, defaultSubtitle = -1)
        assertFalse(PlaybackNegotiator.answersAlready(info(trueHdDefault), asked, resolved(2, -1)))
    }

    @Test fun `a remembered subtitle needs the second call`() {
        assertFalse(PlaybackNegotiator.answersAlready(info(src), asked, resolved(2, 6)))
    }

    @Test fun `no default subtitle equals subtitles off`() {
        val noDefault = source(defaultAudio = 2, defaultSubtitle = null)
        assertTrue(PlaybackNegotiator.answersAlready(info(noDefault), asked, resolved(2, -1)))
    }

    @Test fun `transcodes, several versions and refusals always ask again`() {
        val transcode = source(defaultAudio = 2, defaultSubtitle = -1, directPlay = false, transcodingUrl = "/videos/x/master.m3u8")
        assertFalse(PlaybackNegotiator.answersAlready(info(transcode), asked, resolved(2, -1)))
        val other = source(id = "f".repeat(32), defaultAudio = 2, defaultSubtitle = -1)
        assertFalse(PlaybackNegotiator.answersAlready(info(src, other), asked, resolved(2, -1)))
        assertFalse(PlaybackNegotiator.answersAlready(info(src, error = PlaybackErrorCode.NOT_ALLOWED), asked, resolved(2, -1)))
        assertFalse(PlaybackNegotiator.answersAlready(info(src), asked.copy(tier = PlaybackTier.DIRECT_STREAM), resolved(2, -1).copy(tier = PlaybackTier.DIRECT_STREAM)))
    }

    @Test fun `an unchanged request never asks again`() {
        val exact = resolved(2, -1)
        assertTrue(PlaybackNegotiator.answersAlready(info(src), exact, exact))
    }
}
