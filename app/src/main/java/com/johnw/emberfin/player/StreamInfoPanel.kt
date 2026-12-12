package com.johnw.emberfin.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
            .padding(start = 56.dp)
            .width(480.dp)
            .background(Color(0xF0141414), RoundedCornerShape(10.dp))
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Text("Stream info", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        rows.forEach { (label, value) ->
            Row(Modifier.padding(vertical = 2.dp)) {
                Text(label, color = EmberfinColors.Muted, fontSize = 13.sp, modifier = Modifier.width(120.dp))
                Text(value, color = Color.White, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Back to close", color = EmberfinColors.Muted, fontSize = 12.sp)
    }
}
