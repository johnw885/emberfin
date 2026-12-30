package com.johnw.emberfin.player

import android.view.KeyEvent as AndroidKey
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.johnw.emberfin.playback.MediaVersions
import com.johnw.emberfin.playback.PlaybackSettings
import com.johnw.emberfin.settings.SettingsOptions

/** What a row of the Settings panel picks. */
sealed interface PlayerSetting {
    data class Version(val id: String) : PlayerSetting
    data class Picture(val size: PictureSize) : PlayerSetting
    /** [bitrate] null = the TV's setting. */
    data class Quality(val bitrate: Int?) : PlayerSetting
}

/** A line of the Settings panel: a [heading], or a choice when it has a [setting]. */
data class SettingLine(val label: String, val detail: String? = null, val setting: PlayerSetting? = null, val selected: Boolean = false) {
    val heading: Boolean get() = setting == null
}

/** The Settings panel's lines and where the D-pad goes on them. Pure, so it's unit-tested. */
object PlayerSettingLines {
    /** Version (only with a choice), picture size, then quality, whose list is the longest. */
    fun of(state: PlayerUiState, picture: PictureSize, tvBitrate: Int): List<SettingLine> = buildList {
        if (state.versions.isNotEmpty()) {
            add(SettingLine("Version"))
            state.versions.forEach { v ->
                add(SettingLine(v.label, setting = PlayerSetting.Version(v.id), selected = MediaVersions.sameId(v.id, state.selectedVersion)))
            }
        }
        add(SettingLine("Picture size"))
        PictureSize.entries.forEach { add(SettingLine(it.label, it.detail, PlayerSetting.Picture(it), selected = it == picture)) }
        add(SettingLine("Quality"))
        add(SettingLine("TV setting", SettingsOptions.bitrateLabel(tvBitrate), PlayerSetting.Quality(null), selected = state.quality == null))
        PlaybackSettings.BITRATE_OPTIONS.forEach {
            add(SettingLine(SettingsOptions.bitrateLabel(it), setting = PlayerSetting.Quality(it), selected = state.quality == it))
        }
    }

    /** Where the panel opens: the first section's current choice, else its first one. */
    fun start(lines: List<SettingLine>): Int {
        val first = lines.indexOfFirst { !it.heading }.coerceAtLeast(0)
        val end = (first..lines.lastIndex).firstOrNull { lines[it].heading } ?: lines.size
        return (first until end).firstOrNull { lines[it].selected } ?: first
    }

    /** The next choice from [focus] in direction [step] (1 or -1), over headings; [focus] itself at the ends. */
    fun move(lines: List<SettingLine>, focus: Int, step: Int): Int {
        var i = focus + step
        while (i in lines.indices && lines[i].heading) i += step
        return if (i in lines.indices) i else focus
    }
}

/** A key press while the Settings panel is open. */
internal fun onSettingsKey(code: Int, lines: List<SettingLine>, focus: Int, onMove: (Int) -> Unit, onPick: (PlayerSetting) -> Unit) {
    when (code) {
        AndroidKey.KEYCODE_DPAD_UP -> onMove(PlayerSettingLines.move(lines, focus, -1))
        AndroidKey.KEYCODE_DPAD_DOWN -> onMove(PlayerSettingLines.move(lines, focus, 1))
        in OK_KEYS -> lines.getOrNull(focus)?.setting?.let(onPick)
    }
}

/** The Settings panel, on the right: narrow, so the picture shows what a picture size does to it. */
@Composable
fun BoxScope.SettingsPanelView(lines: List<SettingLine>, focus: Int) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = firstVisible(focus))
    LaunchedEffect(focus) { listState.animateScrollToItem(firstVisible(focus)) }
    LazyColumn(
        state = listState,
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .width(PlayerDimens.SettingsPanelWidth)
            .background(PlayerColors.Panel)
            .padding(start = PlayerDimens.TrackMenuGap, end = PlayerDimens.MarginHorizontal),
        contentPadding = PaddingValues(vertical = PlayerDimens.MarginVertical),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        itemsIndexed(lines) { i, line ->
            if (line.heading) {
                Text(
                    line.label, color = Color.White, style = PlayerType.panelTitle,
                    modifier = Modifier.padding(start = PlayerDimens.MenuRowPaddingHorizontal, top = if (i == 0) 0.dp else 14.dp, bottom = 6.dp),
                )
            } else {
                MenuRow(line.label, line.detail, selected = line.selected, focused = i == focus)
            }
        }
    }
}

/** Keeps a few lines above the focused one in view. */
private fun firstVisible(focus: Int) = (focus - 5).coerceAtLeast(0)
