package com.johnw.emberfin.player

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.johnw.emberfin.ui.Clock
import com.johnw.emberfin.ui.EmberfinType

/** The time of day, top-right over the overlay's top scrim. Shown only while the overlay is. */
@Composable
fun BoxScope.PlayerClock() {
    Clock(
        style = EmberfinType.meta.copy(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
        color = Color.White,
        modifier = Modifier.align(Alignment.TopEnd).padding(top = 36.dp, end = 56.dp),
    )
}
