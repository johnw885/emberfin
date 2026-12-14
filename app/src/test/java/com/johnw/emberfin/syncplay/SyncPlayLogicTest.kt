package com.johnw.emberfin.syncplay

import org.jellyfin.sdk.model.api.SendCommandType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class SyncPlayLogicTest {
    @Test fun clockOffsetAndRoundTrip() {
        // Server is 5 s ahead; 40 ms each way; 10 ms on the server.
        val s = ClockSample(sentMs = 1_000, serverReceivedMs = 6_040, serverSentMs = 6_050, receivedMs = 1_090)
        assertEquals(80L, s.roundTripMs)
        assertEquals(5_000L, s.offsetMs)
    }

    @Test fun bestSampleIsTheFastest() {
        val slow = ClockSample(0, 5_300, 5_300, 600)
        val fast = ClockSample(0, 5_020, 5_020, 40)
        assertEquals(fast, SyncClock.best(listOf(slow, fast)))
        assertEquals(null, SyncClock.best(emptyList()))
    }

    @Test fun sdkTimesAreLocal() {
        val ny = java.time.ZoneId.of("America/New_York")
        val t = LocalDateTime.of(2026, 12, 12, 14, 15, 30, 123_000_000)
        assertEquals(java.time.Instant.parse("2026-12-12T19:15:30.123Z").toEpochMilli(), SyncClock.epochMs(t, ny))
        assertEquals(t, SyncClock.sdkTime(SyncClock.epochMs(t, ny), ny))
    }

    @Test fun unpauseInTheFutureWaits() {
        // Server says: play at server 10_000, position 60 s. Local now 4_000, offset +5_000 -> 1 s to wait.
        assertEquals(SyncAction.Play(1_000, 60_000), SyncCommands.plan(SendCommandType.UNPAUSE, 10_000, 600_000_000L, 4_000, 5_000))
    }

    @Test fun lateUnpauseCatchesUp() {
        assertEquals(SyncAction.Play(0, 60_500), SyncCommands.plan(SendCommandType.UNPAUSE, 10_000, 600_000_000L, 5_500, 5_000))
    }

    @Test fun pauseSeekStop() {
        assertEquals(SyncAction.Pause(0, 30_000), SyncCommands.plan(SendCommandType.PAUSE, 0, 300_000_000L, 9_000, 0))
        assertEquals(SyncAction.Pause(250, 30_000), SyncCommands.plan(SendCommandType.PAUSE, 9_250, 300_000_000L, 9_000, 0))
        assertEquals(SyncAction.Seek(90_000), SyncCommands.plan(SendCommandType.SEEK, 0, 900_000_000L, 9_000, 0))
        assertEquals(SyncAction.Stop, SyncCommands.plan(SendCommandType.STOP, 0, null, 9_000, 0))
    }

    @Test fun socketUrl() {
        assertEquals("ws://tv.example:8096/socket", SyncPlaySocket.socketUrl("http://tv.example:8096/"))
        assertEquals("wss://example.org/jellyfin/socket", SyncPlaySocket.socketUrl("https://example.org/jellyfin"))
    }

    @Test fun drift() {
        assertFalse(SyncCommands.needsSeek(10_000, 10_800))
        assertTrue(SyncCommands.needsSeek(10_000, 11_200))
    }

    @Test fun `socket retries after a lost connection but not after a 4xx`() {
        assertTrue(SyncPlaySocket.shouldRetry(java.io.IOException("Connection reset")))
        assertTrue(SyncPlaySocket.shouldRetry(java.net.ProtocolException("Expected HTTP 101 response but was '502 Bad Gateway'")))
        assertFalse(SyncPlaySocket.shouldRetry(SocketRejected(401)))
        assertFalse(SyncPlaySocket.shouldRetry(SocketRejected(403)))
    }
}
