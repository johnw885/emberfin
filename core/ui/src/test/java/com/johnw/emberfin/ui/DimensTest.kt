package com.johnw.emberfin.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Test

class DimensTest {
    @Test fun screenPaddingMeetsFivePercentTvOverscan() {
        // 5% of 960 dp horizontal canvas = 48 dp.
        assertTrue(Dimens.ScreenPadding >= 48.dp)
        assertTrue(Dimens.ScreenPaddingVertical >= Dimens.ScreenHeight * 0.05f)
    }
}
