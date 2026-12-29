package com.johnw.emberfin.player

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.johnw.emberfin.ui.Clock

/** The time of day, top-right over the overlay's top scrim. Shown only while the overlay is. */
@Composable
fun BoxScope.PlayerClock() {
    Clock(
        style = PlayerType.clock,
        color = Color.White,
        modifier = Modifier.align(Alignment.TopEnd).padding(top = PlayerDimens.ClockTop, end = PlayerDimens.MarginHorizontal),
    )
}
