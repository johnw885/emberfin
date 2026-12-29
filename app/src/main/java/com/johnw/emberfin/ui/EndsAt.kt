package com.johnw.emberfin.ui

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import org.jellyfin.sdk.model.api.BaseItemDto
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** "Ends at 10:42 PM": when something finishes if it plays from now. Pure, so it's unit-tested. */
object EndsAt {
    private const val TICKS_PER_MS = 10_000L

    /** "Ends at 10:42 PM" (or "Ends at 22:42" when the TV uses the 24-hour clock). */
    fun label(
        nowMs: Long,
        remainingMs: Long,
        is24Hour: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String = "Ends at " + time(nowMs + remainingMs.coerceAtLeast(0), is24Hour, zone, locale)

    fun time(atMs: Long, is24Hour: Boolean, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val pattern = if (is24Hour) "HH:mm" else "h:mm a"
        return DateTimeFormatter.ofPattern(pattern, locale).withZone(zone).format(Instant.ofEpochMilli(atMs)).replace('\u202F', ' ')
    }

    /** What's left of [item] when Play resumes it ([resume]) or starts it over; null without a runtime. */
    fun remainingMs(item: BaseItemDto, resume: Boolean): Long? {
        val total = item.runTimeTicks?.takeIf { it > 0 } ?: return null
        val position = if (resume) item.userData?.playbackPositionTicks ?: 0L else 0L
        return ((total - position) / TICKS_PER_MS).coerceAtLeast(0)
    }

    /** Milliseconds until the wall clock turns to the next minute (at least 1). */
    fun msToNextMinute(nowMs: Long): Long = (60_000L - Math.floorMod(nowMs, 60_000L)).coerceAtLeast(1)
}

/**
 * The current time, updated as each minute starts, so an "Ends at" label stays right while the
 * film is paused. Only runs while the caller is composed.
 */
@Composable
fun rememberMinuteClock(): State<Long> = produceState(System.currentTimeMillis()) {
    while (true) {
        delay(EndsAt.msToNextMinute(System.currentTimeMillis()))
        value = System.currentTimeMillis()
    }
}

/** Whether the TV's clock is set to 24-hour time. */
@Composable
fun is24HourClock(): Boolean = DateFormat.is24HourFormat(LocalContext.current)
