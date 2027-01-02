package com.johnw.emberfin.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.johnw.emberfin.browse.HeroHeight
import com.johnw.emberfin.details.DetailsHeaderHeight
import com.johnw.emberfin.details.SectionTop
import com.johnw.emberfin.library.GridContentTop
import com.johnw.emberfin.library.GridTop
import com.johnw.emberfin.library.PosterRowGap
import com.johnw.emberfin.settings.SettingsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What's readable at rest ends above the 5 % a TV may cut off (see [Dimens.ScreenPaddingVertical]). */
class SafeAreaTest {
    private val safeBottom = Dimens.ScreenHeight - Dimens.ScreenPaddingVertical
    private val poster = Dimens.PosterTile * 1.5f
    private val caption = 6.dp + EmberfinType.meta.lineHeight.asDp()

    private fun TextUnit.asDp(): Dp = value.dp
    private fun assertSafe(bottom: Dp) = assertTrue("$bottom is below $safeBottom", bottom <= safeBottom)

    /** The title's top padding and line, then the row's own. */
    private val tilesTop = HeroHeight + 10.dp + EmberfinType.rowTitle.lineHeight.asDp() + Dimens.RowPadding.calculateTopPadding()

    @Test fun `a focused poster under the hero fits`() =
        assertSafe(tilesTop + poster + poster * ((Dimens.FocusScale - 1) / 2))

    @Test fun `both caption lines under a landscape tile fit`() =
        assertSafe(tilesTop + Dimens.LandscapeTile * (9f / 16f) + caption + EmberfinType.label.lineHeight.asDp())

    @Test fun `section headings on a title page fit at the bottom and the top`() {
        assertSafe(DetailsHeaderHeight + SectionTop + EmberfinType.rowTitle.lineHeight.asDp())
        assertTrue(SectionTop >= Dimens.ScreenPaddingVertical)
    }

    @Test fun `two poster rows with titles fit in a grid`() =
        assertSafe(GridTop + EmberfinType.title.lineHeight.asDp() + GridContentTop + (poster + caption) * 2 + PosterRowGap)

    @Test fun `settings categories have their own title and icon`() {
        assertEquals(SettingsCategory.entries.size, SettingsCategory.entries.map { it.title }.toSet().size)
        assertEquals(SettingsCategory.entries.size, SettingsCategory.entries.map { it.icon.name }.toSet().size)
    }
}
