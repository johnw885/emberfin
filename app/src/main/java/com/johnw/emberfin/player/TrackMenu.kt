package com.johnw.emberfin.player

import android.view.KeyEvent as AndroidKey
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.johnw.emberfin.playback.TimingRange
import com.johnw.emberfin.ui.EmberfinColors
import kotlin.math.abs

/**
 * Where the D-pad is in Audio & Subtitles: on a [row] of the audio (0) or subtitles (1) [column], or
 * on one of the [timing] rows below them, from which Up returns to that row.
 */
data class TrackMenuFocus(val column: Int = 0, val row: Int = 0, val timing: TimingRange? = null) {
    companion object {
        /** A column, on the track that's selected in it. */
        fun on(column: Int, state: PlayerUiState) = TrackMenuFocus(
            column,
            (if (column == 0) state.audioTracks.indexOfFirst { it.index == state.selectedAudio }
            else state.subtitleOptions.indexOfFirst { it?.index == state.selectedSubtitle }).coerceAtLeast(0),
        )
    }
}

/** The subtitle column: null is "Off". */
internal val PlayerUiState.subtitleOptions: List<TrackOption?> get() = listOf<TrackOption?>(null) + subtitleTracks

/** What a timing row says. Not [enabled]: the value can't be changed now, and [detail] says why. */
data class TimingRow(val label: String, val value: String, val detail: String, val enabled: Boolean)

/** The Delay and Timing rows: their words and steps. Pure, so it's unit-tested. */
object TimingRows {
    fun of(range: TimingRange, state: PlayerUiState): TimingRow = when (range) {
        TimingRange.AUDIO_DELAY -> TimingRow("Audio delay", words(range, state.audioDelayMs), HINT, enabled = true)
        TimingRange.SUBTITLE_OFFSET -> when {
            state.selectedSubtitle == null -> TimingRow("Subtitle timing", words(range, state.subtitleOffsetMs), "Subtitles are off", enabled = false)
            state.subtitleBurnedIn -> TimingRow("Subtitle timing", "Can't be changed", "The server draws these subtitles into the picture", enabled = false)
            else -> TimingRow("Subtitle timing", words(range, state.subtitleOffsetMs), HINT, enabled = true)
        }
    }

    /** "120 ms later", "1.5 s earlier": compared with the picture. */
    fun words(range: TimingRange, ms: Int): String {
        if (ms == 0) return "In sync"
        val size = abs(ms)
        val amount = if (range == TimingRange.SUBTITLE_OFFSET) "${size / 1000}.${size % 1000 / 100} s" else "$size ms"
        return "$amount ${if (ms > 0) "later" else "earlier"}"
    }

    /** [ms] after one press of Right ([later]) or Left; [repeat] counts up while the key is held, which speeds it up. */
    fun step(range: TimingRange, ms: Int, later: Boolean, repeat: Int): Int {
        val steps = when {
            repeat < 15 -> 1
            repeat < 40 -> 2
            else -> 5
        }
        return range.clean(ms + range.stepMs * if (later) steps else -steps)
    }

    fun value(range: TimingRange, state: PlayerUiState): Int =
        if (range == TimingRange.AUDIO_DELAY) state.audioDelayMs else state.subtitleOffsetMs

    private const val HINT = "Left or Right to change  ·  OK to reset"
}

/** A key press in Audio & Subtitles. [repeat] is the key event's repeat count; [onPick] is OK on the focused track. */
internal fun onTrackMenuKey(
    code: Int,
    repeat: Int,
    state: PlayerUiState,
    focus: TrackMenuFocus,
    onMove: (TrackMenuFocus) -> Unit,
    onPick: () -> Unit,
    onTiming: (TimingRange, Int) -> Unit,
) {
    val timing = focus.timing
    if (timing != null) {
        val enabled = TimingRows.of(timing, state).enabled
        when (code) {
            AndroidKey.KEYCODE_DPAD_UP -> onMove(focus.copy(timing = TimingRange.AUDIO_DELAY.takeIf { timing == TimingRange.SUBTITLE_OFFSET }))
            AndroidKey.KEYCODE_DPAD_DOWN -> onMove(focus.copy(timing = TimingRange.SUBTITLE_OFFSET))
            AndroidKey.KEYCODE_DPAD_LEFT, AndroidKey.KEYCODE_DPAD_RIGHT -> if (enabled) {
                onTiming(timing, TimingRows.step(timing, TimingRows.value(timing, state), later = code == AndroidKey.KEYCODE_DPAD_RIGHT, repeat))
            }
            in OK_KEYS -> if (enabled) onTiming(timing, 0)
        }
        return
    }
    val rows = if (focus.column == 0) state.audioTracks.size else state.subtitleOptions.size
    when (code) {
        AndroidKey.KEYCODE_DPAD_UP -> onMove(focus.copy(row = (focus.row - 1).coerceAtLeast(0)))
        AndroidKey.KEYCODE_DPAD_DOWN -> onMove(if (focus.row < rows - 1) focus.copy(row = focus.row + 1) else focus.copy(timing = TimingRange.AUDIO_DELAY))
        // Only to the other column: at the edge the highlight stays on its row.
        AndroidKey.KEYCODE_DPAD_LEFT -> if (focus.column != 0) onMove(TrackMenuFocus.on(0, state))
        AndroidKey.KEYCODE_DPAD_RIGHT -> if (focus.column != 1) onMove(TrackMenuFocus.on(1, state))
        in OK_KEYS -> onPick()
    }
}

/** Audio & Subtitles, on the right: a column each (audio tracks with their playback mode), and the timing rows below. */
@Composable
fun BoxScope.TrackMenu(state: PlayerUiState, focus: TrackMenuFocus) {
    val row = if (focus.timing == null) focus.row else -1
    Column(
        Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .width(PlayerDimens.TrackMenuWidth)
            .background(PlayerColors.Panel)
            .padding(start = PlayerDimens.TrackMenuGap, end = PlayerDimens.MarginHorizontal)
            .padding(vertical = PlayerDimens.MarginVertical),
    ) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(PlayerDimens.TrackMenuGap)) {
            TrackColumn(
                title = "Audio",
                items = state.audioTracks,
                selected = state.audioTracks.indexOfFirst { it.index == state.selectedAudio },
                focused = if (focus.column == 0) row else -1,
            )
            val subtitles = state.subtitleOptions
            TrackColumn(
                title = "Subtitles",
                items = subtitles.map { it ?: TrackOption(-1, "Off") },
                selected = subtitles.indexOfFirst { it?.index == state.selectedSubtitle },
                focused = if (focus.column == 1) row else -1,
            )
        }
        Spacer(Modifier.height(10.dp))
        TimingRange.entries.forEach { TimingRowView(TimingRows.of(it, state), focused = focus.timing == it) }
    }
}

@Composable
private fun RowScope.TrackColumn(
    title: String,
    items: List<TrackOption>,
    selected: Int,
    focused: Int,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(focused) { if (focused >= 0) listState.animateScrollToItem((focused - 3).coerceAtLeast(0)) }
    Column(Modifier.weight(1f)) {
        Text(title, color = Color.White, style = PlayerType.panelTitle, modifier = Modifier.padding(start = PlayerDimens.MenuRowPaddingHorizontal))
        Spacer(Modifier.height(10.dp))
        if (items.isEmpty()) {
            Text("None available", color = EmberfinColors.Muted, style = PlayerType.body, modifier = Modifier.padding(start = PlayerDimens.MenuRowPaddingHorizontal))
        }
        LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(items) { i, option -> MenuRow(option.label, option.tag, selected = i == selected, focused = i == focused) }
        }
    }
}

@Composable
private fun TimingRowView(row: TimingRow, focused: Boolean) {
    val strong = if (focused) PlayerColors.OnFocus else Color.White
    val weak = if (focused) PlayerColors.OnFocus.copy(alpha = 0.8f) else EmberfinColors.Muted
    Row(
        Modifier
            .semantics(mergeDescendants = true) { selected = focused }
            .fillMaxWidth()
            .background(if (focused) Color.White else Color.Transparent, PlayerButtonShape)
            .padding(horizontal = PlayerDimens.MenuRowPaddingHorizontal, vertical = PlayerDimens.MenuRowPaddingVertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(row.label, color = if (row.enabled) strong else weak, style = PlayerType.body, maxLines = 1)
            Text(row.detail, color = weak, style = PlayerType.small, maxLines = 1)
        }
        Text(row.value, color = if (row.enabled) strong else weak, style = PlayerType.timing, maxLines = 1)
    }
}
