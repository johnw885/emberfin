package com.johnw.emberfin.syncplay

import org.jellyfin.sdk.model.api.SendCommandType
import java.time.LocalDateTime
import java.time.Instant
import java.time.ZoneId

/** One `GET /GetUtcTime` round trip: local send/receive and the server's receive/send, all epoch ms. */
data class ClockSample(val sentMs: Long, val serverReceivedMs: Long, val serverSentMs: Long, val receivedMs: Long) {
    /** Network time, without the server's own processing. */
    val roundTripMs: Long get() = (receivedMs - sentMs) - (serverSentMs - serverReceivedMs)
    /** Server clock minus local clock (NTP's formula). */
    val offsetMs: Long get() = ((serverReceivedMs - sentMs) + (serverSentMs - receivedMs)) / 2
}

/**
 * The server clock as seen from here. Pure, so it's unit-tested. The SDK hands dates over (and
 * sends them) as local date-times in the device's zone, so conversions go through [ZoneId.systemDefault].
 */
object SyncClock {
    /** The sample with the shortest round trip is the most trustworthy. */
    fun best(samples: List<ClockSample>): ClockSample? = samples.minByOrNull { it.roundTripMs }

    fun epochMs(t: LocalDateTime, zone: ZoneId = ZoneId.systemDefault()): Long = t.atZone(zone).toInstant().toEpochMilli()
    fun sdkTime(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zone)
}

/** What the player does for one group command. */
sealed interface SyncAction {
    /** Play at [delayMs] from now (0 = now) from [positionMs]. */
    data class Play(val delayMs: Long, val positionMs: Long) : SyncAction
    /** Pause at [delayMs] from now, then sit at [positionMs]. */
    data class Pause(val delayMs: Long, val positionMs: Long) : SyncAction
    /** Pause, go to [positionMs], and tell the group when ready. */
    data class Seek(val positionMs: Long) : SyncAction
    data object Stop : SyncAction
}

/** Turns the group's commands into player actions. Pure, so it's unit-tested. */
object SyncCommands {
    private const val TICKS_PER_MS = 10_000L

    /**
     * [whenServerMs]: when the group acts, on the server clock; [offsetMs]: server minus local.
     * A play that should already have started starts now, further on by the time it missed.
     */
    fun plan(command: SendCommandType, whenServerMs: Long, positionTicks: Long?, nowLocalMs: Long, offsetMs: Long): SyncAction {
        val position = (positionTicks ?: 0L) / TICKS_PER_MS
        val delay = whenServerMs - offsetMs - nowLocalMs
        return when (command) {
            SendCommandType.UNPAUSE -> if (delay >= 0) SyncAction.Play(delay, position) else SyncAction.Play(0, position - delay)
            SendCommandType.PAUSE -> SyncAction.Pause(delay.coerceAtLeast(0), position)
            SendCommandType.SEEK -> SyncAction.Seek(position)
            SendCommandType.STOP -> SyncAction.Stop
        }
    }

    /** Whether the player is far enough from where the group is to jump (small drifts aren't worth a rebuffer). */
    fun needsSeek(currentMs: Long, targetMs: Long, toleranceMs: Long = DRIFT_TOLERANCE_MS): Boolean =
        kotlin.math.abs(currentMs - targetMs) > toleranceMs

    const val DRIFT_TOLERANCE_MS = 1_000L
}
