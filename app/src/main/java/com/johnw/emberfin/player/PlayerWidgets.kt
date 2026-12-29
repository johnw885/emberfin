package com.johnw.emberfin.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.johnw.emberfin.playback.SegmentUi
import com.johnw.emberfin.ui.EmberfinColors
import com.johnw.emberfin.ui.EmberfinIcons
import com.johnw.emberfin.ui.EndsAt
import com.johnw.emberfin.ui.is24HourClock
import com.johnw.emberfin.ui.rememberMinuteClock
import org.jellyfin.sdk.model.api.MediaSegmentType

/** Title, paused mark, seek bar and buttons. Drawn over [PlayerScrims]. */
@Composable
fun BoxScope.PlayerOverlay(
    state: PlayerUiState,
    positionMs: Long,
    durationMs: Long,
    playing: Boolean,
    scrubbing: Boolean,
    focus: PlayerFocus,
    trickplay: @Composable (Long) -> Unit,
) {
    // Title, top-left.
    Column(
        Modifier
            .align(Alignment.TopStart)
            .padding(start = PlayerDimens.MarginHorizontal, end = PlayerDimens.TitleEnd, top = PlayerDimens.MarginVertical),
    ) {
        Text(state.title, color = Color.White, style = PlayerType.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        state.subtitle?.let { Text(it, color = Color.White.copy(alpha = 0.8f), style = PlayerType.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }

    if (!playing && !scrubbing) {
        Box(
            Modifier.align(Alignment.Center).size(PlayerDimens.PausedMark).background(PlayerColors.Mark, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(EmberfinIcons.Pause, contentDescription = "Paused", tint = Color.White, modifier = Modifier.size(PlayerDimens.PausedIcon))
        }
    }

    // Seek bar and buttons, bottom.
    Column(
        Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            .padding(horizontal = PlayerDimens.MarginHorizontal)
            .padding(bottom = PlayerDimens.MarginVertical),
    ) {
        SeekBar(positionMs, durationMs, focused = focus == PlayerFocus.SEEK_BAR, scrubbing = scrubbing, trickplay = trickplay)
        Spacer(Modifier.height(PlayerDimens.SeekToButtons))
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The buttons have no box until focused, so their icons line up with the seek bar's times.
            Row(
                Modifier.offset(x = -PlayerDimens.ButtonPadding),
                horizontalArrangement = Arrangement.spacedBy(PlayerDimens.ButtonGap),
            ) {
                if (state.isEpisode) OverlayButton("Episodes", EmberfinIcons.Episodes, focus == PlayerFocus.EPISODES)
                OverlayButton("Audio & Subtitles", EmberfinIcons.Subtitles, focus == PlayerFocus.AUDIO_SUBS)
                if (state.nextTitle != null) OverlayButton(nextLabel(state.nextIsEpisode), EmberfinIcons.Next, focus == PlayerFocus.NEXT_EPISODE)
            }
            Spacer(Modifier.weight(1f))
            Text(state.methodLabel, color = EmberfinColors.Muted, style = PlayerType.small, maxLines = 1)
            EndsAtLabel(durationMs, positionMs)
        }
    }
}

/** "Ends at 10:42 PM", under the remaining time; follows the scrub target and stays current while paused. */
@Composable
private fun EndsAtLabel(durationMs: Long, positionMs: Long) {
    if (durationMs <= 0) return
    val now by rememberMinuteClock()
    Text(
        EndsAt.label(now, durationMs - positionMs, is24HourClock()),
        color = Color.White, style = PlayerType.time, maxLines = 1, modifier = Modifier.padding(start = 16.dp),
    )
}

@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, focused: Boolean, scrubbing: Boolean, trickplay: @Composable (Long) -> Unit) {
    val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val accent = EmberfinColors.Accent
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val barWidth = maxWidth - PlayerDimens.SeekTimeStart - PlayerDimens.SeekTimeEnd
        if (scrubbing) {
            // Thumbnail above the playhead, kept on screen.
            val thumbX = (PlayerDimens.SeekTimeStart + barWidth * fraction - PlayerDimens.ThumbWidth / 2)
                .coerceIn(0.dp, maxWidth - PlayerDimens.ThumbWidth)
            Box(Modifier.offset(x = thumbX).aboveParent()) { trickplay(positionMs) }
        }
        Row(Modifier.height(PlayerDimens.SeekRowHeight), verticalAlignment = Alignment.CenterVertically) {
            Text(formatTime(positionMs), color = Color.White, style = PlayerType.time, maxLines = 1, modifier = Modifier.width(PlayerDimens.SeekTimeStart))
            // As tall as the knob, so the knob is a full circle around the much thinner track.
            Canvas(Modifier.width(barWidth).height(PlayerDimens.SeekKnob)) {
                val thickness = (if (focused) PlayerDimens.SeekBarFocused else PlayerDimens.SeekBarIdle).toPx()
                val corner = CornerRadius(thickness / 2)
                val top = Offset(0f, (size.height - thickness) / 2)
                val played = size.width * fraction
                drawRoundRect(PlayerColors.Track, top, Size(size.width, thickness), corner)
                drawRoundRect(accent, top, Size(played, thickness), corner)
                if (focused) drawCircle(Color.White, radius = size.height / 2, center = Offset(played, size.height / 2))
            }
            Text(
                "-" + formatTime((durationMs - positionMs).coerceAtLeast(0)),
                color = Color.White,
                style = PlayerType.time,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.width(PlayerDimens.SeekTimeEnd),
            )
        }
    }
}

/** Places the content just above its parent's top edge, however tall it is, without taking up height. */
private fun Modifier.aboveParent(): Modifier = layout { measurable, constraints ->
    val content = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    layout(content.width, 0) { content.place(0, -content.height - PlayerDimens.ThumbGap.roundToPx()) }
}

/** The Skip Intro / Recap button, or the two next-up buttons, bottom-right. [nextUp] is the one the D-pad is on. */
@Composable
fun BoxScope.SegmentPills(state: PlayerUiState, focused: Boolean, nextUp: NextUpChoice, overlayVisible: Boolean) {
    val place = Modifier
        .align(Alignment.BottomEnd)
        .padding(end = PlayerDimens.MarginHorizontal, bottom = if (overlayVisible) PlayerDimens.PillBottomOverControls else PlayerDimens.PillBottom)
    when (val seg = state.segment) {
        is SegmentUi.SkipButton -> {
            val label = when (seg.segment.type) {
                MediaSegmentType.INTRO -> "Skip Intro"
                MediaSegmentType.RECAP -> "Skip Recap"
                MediaSegmentType.PREVIEW -> "Skip Preview"
                MediaSegmentType.OUTRO -> "Skip Credits"
                MediaSegmentType.COMMERCIAL -> "Skip Ad"
                else -> "Skip"
            }
            PillButton(label, focused, place)
        }
        is SegmentUi.NextUp -> NextUpButtons(
            choice = nextUp.takeIf { focused },
            nextIsEpisode = state.nextIsEpisode,
            progress = seg.remainingMs?.let { nextUpProgress(it, seg.totalMs) },
            modifier = place,
        )
        SegmentUi.None, SegmentUi.Credits -> Unit
    }
}

/** Two-column audio / subtitle panel on the right, showing each audio track's playback mode. */
@Composable
fun BoxScope.TrackMenu(state: PlayerUiState, subtitleOptions: List<TrackOption?>, column: Int, row: Int) {
    Row(
        Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .width(PlayerDimens.TrackMenuWidth)
            .background(PlayerColors.Panel)
            .padding(start = PlayerDimens.TrackMenuGap, end = PlayerDimens.MarginHorizontal)
            .padding(vertical = PlayerDimens.MarginVertical),
        horizontalArrangement = Arrangement.spacedBy(PlayerDimens.TrackMenuGap),
    ) {
        TrackColumn(
            title = "Audio",
            items = state.audioTracks,
            selected = state.audioTracks.indexOfFirst { it.index == state.selectedAudio },
            focused = if (column == 0) row else -1,
        )
        TrackColumn(
            title = "Subtitles",
            items = subtitleOptions.map { it ?: TrackOption(-1, "Off") },
            selected = subtitleOptions.indexOfFirst { it?.index == state.selectedSubtitle },
            focused = if (column == 1) row else -1,
        )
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

/** One line of a player menu: a tick when [selected], the label, and an optional small [detail] line under it. */
@Composable
fun MenuRow(label: String, detail: String?, selected: Boolean, focused: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(if (focused) Color.White else Color.Transparent, PlayerButtonShape)
            .padding(horizontal = PlayerDimens.MenuRowPaddingHorizontal, vertical = PlayerDimens.MenuRowPaddingVertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(PlayerDimens.MenuCheck)) {
            if (selected) Icon(EmberfinIcons.Check, contentDescription = "Selected", tint = if (focused) PlayerColors.OnFocus else EmberfinColors.Accent)
        }
        Spacer(Modifier.width(PlayerDimens.MenuCheckGap))
        Column(Modifier.weight(1f)) {
            Text(label, color = if (focused) PlayerColors.OnFocus else Color.White, style = PlayerType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            detail?.let {
                Text(it, color = if (focused) PlayerColors.OnFocus.copy(alpha = 0.8f) else EmberfinColors.Muted, style = PlayerType.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun BoxScope.LoadingBadge(initial: Boolean) {
    Box(Modifier.align(Alignment.Center).background(PlayerColors.Mark, PlayerPanelShape).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(if (initial) "Loading…" else "Buffering…", color = Color.White, style = PlayerType.body)
    }
}

@Composable
fun BoxScope.Notice(text: String) {
    Box(
        Modifier
            .align(Alignment.TopEnd)
            .padding(horizontal = PlayerDimens.MarginHorizontal, vertical = PlayerDimens.MarginVertical)
            .background(PlayerColors.Card, PlayerPanelShape)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(text, color = Color.White, style = PlayerType.body)
    }
}

@Composable
fun BoxScope.ErrorPanel(text: String) {
    Column(
        Modifier.align(Alignment.Center).widthIn(max = PlayerDimens.MessageWidth).background(PlayerColors.Card, PlayerPanelShape).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, color = Color(0xFFFF8A80), style = PlayerType.panelTitle, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text("OK to try again  ·  Back to exit", color = EmberfinColors.Muted, style = PlayerType.meta)
    }
}

fun formatTime(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
