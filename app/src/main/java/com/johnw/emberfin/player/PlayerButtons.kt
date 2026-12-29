package com.johnw.emberfin.player

import android.view.KeyEvent as AndroidKey
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.tv.material3.Icon
import androidx.tv.material3.Text

// The player keeps one real focus target and tracks the D-pad itself, so these buttons only draw
// what [focused] says. They report it as "selected" for accessibility and the UI tests.

/** A control in the overlay's bottom row: icon and label, with a white box only while [focused]. */
@Composable
fun OverlayButton(label: String, icon: ImageVector, focused: Boolean, modifier: Modifier = Modifier) {
    val content = if (focused) PlayerColors.OnFocus else Color.White
    Row(
        modifier
            .semantics(mergeDescendants = true) { selected = focused }
            .height(PlayerDimens.ButtonHeight)
            .background(if (focused) Color.White else Color.Transparent, PlayerButtonShape)
            .padding(horizontal = PlayerDimens.ButtonPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(PlayerDimens.ButtonIcon))
        Spacer(Modifier.width(PlayerDimens.ButtonIconGap))
        Text(label, color = content, style = PlayerType.button, maxLines = 1)
    }
}

/**
 * A button that stands on its own over the picture or a panel (Skip Intro, Next Episode, prompts).
 * With [progress] (0…1) it fills from the left as a countdown runs; null draws no fill.
 */
@Composable
fun PillButton(label: String, focused: Boolean, modifier: Modifier = Modifier, progress: Float? = null) {
    val base = when {
        !focused -> PlayerColors.Pill
        progress != null -> PlayerColors.FocusRemaining
        else -> Color.White
    }
    val fill = if (focused) Color.White else PlayerColors.PillProgress
    // Glides between the player's position ticks; read only while drawing, so it doesn't recompose.
    val shown = animateFloatAsState(progress ?: 0f, tween(COUNTDOWN_STEP_MS, easing = LinearEasing), label = "countdown")
    Box(
        modifier
            .semantics(mergeDescendants = true) { selected = focused }
            .clip(PlayerButtonShape)
            .background(base)
            .drawBehind { if (progress != null) drawRect(fill, size = size.copy(width = size.width * shown.value)) }
            .border(PlayerDimens.PillBorder, if (focused) Color.White else PlayerColors.PillBorder, PlayerButtonShape)
            .padding(horizontal = PlayerDimens.PillPaddingHorizontal, vertical = PlayerDimens.PillPaddingVertical),
    ) {
        Text(label, color = if (focused) PlayerColors.OnFocus else Color.White, style = PlayerType.pill, maxLines = 1)
    }
}

private const val COUNTDOWN_STEP_MS = 250

/** Which next-up button the D-pad is on. */
enum class NextUpChoice { WATCH_CREDITS, PLAY_NEXT }

/** The two next-up buttons. [progress] is the countdown's, or null when autoplay is off. */
@Composable
fun NextUpButtons(choice: NextUpChoice?, nextIsEpisode: Boolean, progress: Float?, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(PlayerDimens.PillGap)) {
        PillButton("Watch Credits", focused = choice == NextUpChoice.WATCH_CREDITS)
        PillButton(nextLabel(nextIsEpisode), focused = choice == NextUpChoice.PLAY_NEXT, progress = progress)
    }
}

internal fun nextLabel(nextIsEpisode: Boolean) = if (nextIsEpisode) "Next Episode" else "Next Film"

/** A key press while the D-pad is on the next-up buttons. False for keys they don't use (Up, Down). */
internal fun onNextUpKey(
    code: Int,
    choice: NextUpChoice,
    onMove: (NextUpChoice) -> Unit,
    onWatchCredits: () -> Unit,
    onPlayNext: () -> Unit,
): Boolean {
    when (code) {
        AndroidKey.KEYCODE_DPAD_LEFT -> onMove(NextUpChoice.WATCH_CREDITS)
        AndroidKey.KEYCODE_DPAD_RIGHT -> onMove(NextUpChoice.PLAY_NEXT)
        in OK_KEYS -> if (choice == NextUpChoice.WATCH_CREDITS) onWatchCredits() else onPlayNext()
        else -> return false
    }
    return true
}

/** How much of the countdown has run, 0…1. */
internal fun nextUpProgress(remainingMs: Long, totalMs: Long): Float =
    if (totalMs <= 0L) 1f else (1f - remainingMs.toFloat() / totalMs).coerceIn(0f, 1f)

internal val OK_KEYS = setOf(AndroidKey.KEYCODE_DPAD_CENTER, AndroidKey.KEYCODE_ENTER, AndroidKey.KEYCODE_NUMPAD_ENTER)
