package com.johnw.emberfin.player

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerDimensTest {
    private val screenHeight = 540.dp

    @Test fun `no player text is smaller than 12 sp`() {
        PlayerType.all.forEach { assertTrue("$it", it.fontSize.value >= 12.sp.value) }
    }

    @Test fun `margins keep to the TV-safe area`() {
        assertTrue(PlayerDimens.MarginHorizontal >= 48.dp)
        assertTrue(PlayerDimens.MarginVertical >= 27.dp)
    }

    @Test fun `skip buttons and lifted subtitles clear the controls`() {
        assertTrue(PlayerDimens.PillBottomOverControls > PlayerDimens.ControlsHeight)
        val subtitles = screenHeight * (PlayerDimens.SUBTITLE_INSET + PlayerDimens.SUBTITLE_LIFT)
        assertTrue(subtitles >= PlayerDimens.ControlsHeight + 8.dp)
    }

    @Test fun `the knob fits in the seek bar's row`() {
        assertTrue(PlayerDimens.SeekKnob <= PlayerDimens.SeekRowHeight)
    }
}
