package com.johnw.emberfin.ui

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The clock's pure parts: the text for a time, and how long until the next minute starts. */
object ClockFormat {
    /** "9:05 PM" on a 12-hour TV, "21:05" on a 24-hour one. Newer CLDR data puts a narrow space before "PM": made plain. */
    fun format(time: LocalTime, is24Hour: Boolean, locale: Locale = Locale.getDefault()): String =
        time.format(DateTimeFormatter.ofPattern(if (is24Hour) "H:mm" else "h:mm a", locale)).replace('\u202F', ' ')

    /** Milliseconds from [nowMs] (epoch, any zone with whole-minute offsets) to the next minute. */
    fun msToNextMinute(nowMs: Long): Long = 60_000L - Math.floorMod(nowMs, 60_000L)
}

/**
 * The time of day, following the TV's 12/24-hour setting. It changes once a minute, on the
 * minute (a single delay per minute, nothing per second), so it costs nothing between ticks.
 */
@Composable
fun Clock(modifier: Modifier = Modifier, style: TextStyle = EmberfinType.meta, color: Color = Emberfin.colors.onBackground) {
    val context = LocalContext.current
    var text by remember { mutableStateOf(ClockFormat.format(LocalTime.now(), DateFormat.is24HourFormat(context))) }
    LaunchedEffect(Unit) {
        while (true) {
            text = ClockFormat.format(LocalTime.now(), DateFormat.is24HourFormat(context))
            // A few ms past the boundary so LocalTime.now() is already in the new minute.
            delay(ClockFormat.msToNextMinute(System.currentTimeMillis()) + 20)
        }
    }
    Text(text, style = style, color = color, maxLines = 1, modifier = modifier)
}
