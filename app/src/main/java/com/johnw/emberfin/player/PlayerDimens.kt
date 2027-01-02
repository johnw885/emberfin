package com.johnw.emberfin.player

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.johnw.emberfin.ui.Dimens
import com.johnw.emberfin.ui.EmberfinType

/** Every size in the player, for the 960×540 dp TV canvas. Text styles are in [PlayerType]. */
object PlayerDimens {
    // 5 % of the screen on each side, so nothing falls off a TV that overscans.
    val MarginHorizontal = Dimens.ScreenPadding
    val MarginVertical = Dimens.ScreenPaddingVertical

    // Overlay buttons: icon and label, no box until focused.
    val ButtonHeight = 30.dp
    val ButtonPadding = 10.dp
    val ButtonIcon = 16.dp
    val ButtonIconGap = 6.dp
    val ButtonGap = 4.dp

    // Skip, next-up, post-play and prompt buttons.
    val PillPaddingHorizontal = 16.dp
    val PillPaddingVertical = 8.dp
    val PillBorder = 1.dp
    val PillGap = 10.dp

    val Corner = 4.dp
    val PanelCorner = 8.dp

    // Seek bar.
    val SeekBarIdle = 3.dp
    val SeekBarFocused = 4.dp
    val SeekKnob = 12.dp
    val SeekRowHeight = 18.dp
    val SeekTimeStart = 64.dp
    val SeekTimeEnd = 72.dp
    val SeekToButtons = 10.dp
    /** The cut in the bar where a chapter begins. */
    val ChapterTick = 2.dp

    /** From the bottom of the screen to the top of the seek bar's row. */
    val ControlsHeight = MarginVertical + ButtonHeight + SeekToButtons + SeekRowHeight

    /** The skip and next-up buttons: above the controls, or lower down while those are hidden. */
    val PillBottomOverControls = ControlsHeight + 15.dp
    val PillBottom = 48.dp

    /** Room at the right of the title for the clock. */
    val TitleEnd = 144.dp
    val ClockTop = MarginVertical + 3.dp // centred on the title's line

    val PausedMark = 56.dp
    val PausedIcon = 28.dp

    val ThumbWidth = 200.dp
    val ThumbBorder = 1.dp
    val ThumbGap = 10.dp
    val ThumbLabelGap = 6.dp

    // Panels.
    val TrackMenuWidth = 560.dp
    val TrackMenuGap = 24.dp
    val MenuRowPaddingHorizontal = 10.dp
    val MenuRowPaddingVertical = 6.dp
    val MenuCheck = 14.dp
    val MenuCheckGap = 6.dp
    val SettingsPanelWidth = 380.dp
    val StreamInfoWidth = 480.dp
    val StreamInfoLabelWidth = 120.dp
    val PanelPadding = 16.dp
    val MessageWidth = 560.dp

    // Episode and "More like this" cards.
    val CardWidth = 180.dp
    val CardGap = 14.dp
    val BlankCardIcon = 32.dp
    /** Above a bottom panel's title, where its scrim fades in. */
    val PanelFade = 72.dp
    val CardFocusBorder = Dimens.FocusBorder
    const val CARD_FOCUS_SCALE = 1.06f
    val PostPlayTextWidth = 380.dp

    // Subtitles, as fractions of the picture's / screen's height.
    val SubtitleSide = 96.dp
    const val SUBTITLE_INSET = 0.06f
    /** Added while the overlay shows, so the lowest line clears the seek bar. */
    const val SUBTITLE_LIFT = 0.12f
}

/** The player's text styles, all from [EmberfinType]. Nothing is smaller than 12 sp. */
object PlayerType {
    val title = EmberfinType.title
    val subtitle = EmberfinType.body
    val clock = EmberfinType.bodyStrong
    /** Equal-width digits, so running times don't jitter. */
    val time = EmberfinType.meta.copy(fontFeatureSettings = "tnum")
    val button = EmberfinType.meta.copy(fontWeight = FontWeight.SemiBold)
    /** A delay's value: it changes while the key is held. */
    val timing = EmberfinType.bodyStrong.copy(fontFeatureSettings = "tnum")
    val pill = EmberfinType.bodyStrong
    val headline = EmberfinType.headline
    val panelTitle = EmberfinType.rowTitle
    val body = EmberfinType.body
    val meta = EmberfinType.meta
    val cardTitle = button
    val small = EmberfinType.label.copy(fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp)

    val all: List<TextStyle> get() = listOf(title, subtitle, clock, time, button, timing, pill, headline, panelTitle, body, meta, cardTitle, small)
}

/** Fills used over the video. Focus is always white with [OnFocus] text. */
object PlayerColors {
    val OnFocus = Color(0xFF101214)
    val Pill = Color(0xB3101418)
    val PillBorder = Color(0x80FFFFFF)
    /** The countdown's share of a next-up button: over [Pill], and (white on grey) while focused. */
    val PillProgress = Color(0x4DFFFFFF)
    val FocusRemaining = Color(0xFFB4B8BE)
    val Track = Color(0x55FFFFFF)
    /** Intro, recap and credits: over [Track], so that part of the bar is lighter. */
    val Segment = Color(0x66FFFFFF)
    val ChapterTick = Color(0xCC000000)
    val Panel = Color(0xF2101418)
    val Card = Color(0xE61B2127)
    val Mark = Color(0x99000000)
}

internal val PlayerButtonShape = RoundedCornerShape(PlayerDimens.Corner)
internal val PlayerPanelShape = RoundedCornerShape(PlayerDimens.PanelCorner)
