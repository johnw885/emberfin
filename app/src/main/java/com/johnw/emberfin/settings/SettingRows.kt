package com.johnw.emberfin.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Switch
import androidx.tv.material3.SwitchDefaults
import androidx.tv.material3.Text
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinIcons
import com.johnw.emberfin.ui.EmberfinType

/** A settings row: label (+ hint) on the left, current value on the right; white when focused. [opens]: an arrow, for a row that opens a list or a screen. */
@Composable
fun SettingRow(
    label: String,
    value: String?,
    modifier: Modifier = Modifier,
    hint: String? = null,
    opens: Boolean = false,
    onClick: () -> Unit,
) = BaseRow(label, hint, modifier, onClick) { quiet ->
    if (value != null) {
        Spacer(Modifier.width(16.dp))
        Text(
            value, style = EmberfinType.meta, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 300.dp),
        )
    }
    if (opens) {
        Spacer(Modifier.width(8.dp))
        Icon(EmberfinIcons.Forward, contentDescription = null, tint = quiet, modifier = Modifier.size(12.dp))
    }
}

/** An on/off setting. The switch only shows the state: OK on the row flips it. */
@Composable
fun SwitchRow(label: String, checked: Boolean, modifier: Modifier = Modifier, hint: String? = null, onToggle: () -> Unit) {
    val state = Modifier.semantics {
        role = Role.Switch
        toggleableState = ToggleableState(checked)
    }
    BaseRow(label, hint, modifier.then(state), onToggle) {
        Spacer(Modifier.width(16.dp))
        Switch(
            checked = checked, onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Emberfin.colors.onAccent,
                checkedTrackColor = Emberfin.colors.accent,
                checkedBorderColor = Emberfin.colors.accent,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = Emberfin.colors.faint,
                uncheckedBorderColor = Emberfin.colors.faint,
            ),
        )
    }
}

/**
 * A row that opens another screen. It takes the focus when the user comes back: the list is still
 * scrolled to it then, so the top row isn't there to focus. [opened] holds the label of the row
 * that was opened, and is saved with the screen.
 */
@Composable
internal fun ScreenRow(
    label: String,
    opened: MutableState<String?>,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    value: String? = null,
    hint: String? = null,
) {
    val requester = remember { FocusRequester() }
    SettingRow(label, value, modifier.focusRequester(requester), hint, opens = true) {
        opened.value = label
        onOpen()
    }
    LaunchedEffect(Unit) {
        if (opened.value == label) {
            runCatching { requester.requestFocus() }
            opened.value = null
        }
    }
}

/** What every row shares. [trailing] gets the colour for quiet text, which follows the focus. */
@Composable
private fun BaseRow(label: String, hint: String?, modifier: Modifier, onClick: () -> Unit, trailing: @Composable (quiet: Color) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val quiet = if (focused) Color.Black.copy(alpha = 0.7f) else Emberfin.colors.muted
    Surface(
        onClick = onClick,
        modifier = modifier.paneRow(label).onFocusChanged { focused = it.isFocused }.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = Emberfin.colors.onBackground,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = EmberfinType.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (hint != null) {
                    Text(hint, style = HintStyle, color = quiet, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                }
            }
            trailing(quiet)
        }
    }
}

private val HintStyle = EmberfinType.meta.copy(fontSize = 12.sp, lineHeight = 16.sp)
