package com.johnw.emberfin.profiles

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import com.johnw.emberfin.ui.ActionButton
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinType
import kotlinx.coroutines.launch

/**
 * Types a new address for a saved profile's server. [onSave] checks and saves it, and returns what
 * went wrong or null; then [onDone] runs.
 */
@Composable
fun ChangeServerDialog(
    serverName: String,
    currentUrl: String,
    onSave: suspend (String) -> ConnectError?,
    onDone: () -> Unit,
    onDismiss: () -> Unit,
) {
    val url = rememberTextFieldState(currentUrl)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<ConnectError?>(null) }
    val scope = rememberCoroutineScope()
    val field = remember { FocusRequester() }

    fun save() {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            val failed = try {
                onSave(url.text.toString())
            } finally {
                busy = false
            }
            if (failed == null) onDone() else error = failed
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.width(520.dp).background(Emberfin.colors.surface, RoundedCornerShape(12.dp)).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("New address for $serverName", style = EmberfinType.title, color = Emberfin.colors.onBackground, textAlign = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
            Text(
                "Applies to every profile on this server. Settings, PINs and sign-ins are kept.",
                style = EmberfinType.meta, color = Emberfin.colors.muted, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(18.dp))
            TvTextField(url, placeholder = "http://server:8096", modifier = Modifier.focusRequester(field), keyboard = KeyboardType.Uri, onDone = ::save)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ActionButton(if (busy) "Checking…" else "Save", onClick = ::save)
                ActionButton("Cancel", onClick = onDismiss)
            }
            error?.let {
                Spacer(Modifier.height(16.dp))
                ConnectErrorText(it, onRetry = ::save)
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
}
