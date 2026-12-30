package com.johnw.emberfin.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.johnw.emberfin.ui.EmberfinColors

/**
 * Stream info (long-press OK or Info; Back closes it): a small opaque card on the left, not a
 * full-screen layer, so it costs next to nothing to draw. Nothing is composed while it's closed.
 */
@Composable
fun BoxScope.StreamInfoPanel(rows: List<Pair<String, String>>) {
    Column(
        Modifier
            .align(Alignment.CenterStart)
            .padding(start = PlayerDimens.MarginHorizontal)
            .width(PlayerDimens.StreamInfoWidth)
            .background(Color(0xF0141414), PlayerPanelShape)
            .padding(PlayerDimens.PanelPadding),
    ) {
        Text("Stream info", color = Color.White, style = PlayerType.panelTitle)
        Spacer(Modifier.height(8.dp))
        rows.forEach { (label, value) ->
            Row(Modifier.padding(vertical = 2.dp)) {
                Text(label, color = EmberfinColors.Muted, style = PlayerType.meta, modifier = Modifier.width(PlayerDimens.StreamInfoLabelWidth))
                Text(value, color = Color.White, style = PlayerType.meta)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Back to close", color = EmberfinColors.Muted, style = PlayerType.small)
    }
}
