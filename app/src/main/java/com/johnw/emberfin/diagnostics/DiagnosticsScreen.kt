package com.johnw.emberfin.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.KeyEvent as AndroidKey
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.google.zxing.common.BitMatrix
import com.johnw.emberfin.nav.AppNavigator
import com.johnw.emberfin.ui.ActionButton
import com.johnw.emberfin.ui.Dimens
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinType
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

/** Settings → About → Diagnostics: what a bug report needs, to copy or to open on a phone. The app sends none of it. */
@Composable
fun DiagnosticsScreen(nav: AppNavigator, vm: DiagnosticsViewModel = koinViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    BackHandler { nav.back() }
    DiagnosticsContent(state, onCopy = { copy(context, it) })
}

/** The screen without its ViewModel, for the D-pad test. [state] null = still reading. */
@Composable
fun DiagnosticsContent(state: DiagnosticsState?, onCopy: (String) -> Unit) {
    Column(Modifier.fillMaxSize().background(Emberfin.colors.background).padding(horizontal = Dimens.ScreenPadding, vertical = 30.dp)) {
        Text("Diagnostics", style = EmberfinType.headline, color = Emberfin.colors.onBackground)
        Text(
            "For bug reports. No server address, names, titles or sign-ins are included, and Emberfin sends nothing itself.",
            style = EmberfinType.body, color = Emberfin.colors.muted, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
        )
        if (state == null) {
            Text("Reading this device…", style = EmberfinType.body, color = Emberfin.colors.muted)
            return@Column
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Column(Modifier.weight(1f)) {
                CopyButton { onCopy(state.text) }
                Spacer(Modifier.height(10.dp))
                ReportText(state.text, Modifier.weight(1f))
            }
            if (state.qr != null) Column(Modifier.width(QR_SIZE)) {
                QrImage(state.qr)
                Text(
                    "Scan with a phone to open a bug report on GitHub with this filled in. Nothing is posted until you submit it there.",
                    style = EmberfinType.label, color = Emberfin.colors.muted, modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun CopyButton(onCopy: () -> Unit) {
    val focus = remember { FocusRequester() }
    var copied by remember { mutableStateOf(false) }
    ActionButton(if (copied) "Copied" else "Copy", onClick = { onCopy(); copied = true }, modifier = Modifier.focusRequester(focus))
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** The report. Focusable, so Up/Down can scroll it; at either end they move the focus on as usual. */
@Composable
private fun ReportText(text: String, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    fun scrollBy(px: Float, possible: ScrollState.() -> Boolean): Boolean {
        if (!scroll.possible()) return false
        scope.launch { scroll.animateScrollBy(px) }
        return true
    }
    Column(
        modifier
            .fillMaxHeight()
            .testTag(REPORT_TAG)
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    AndroidKey.KEYCODE_DPAD_DOWN -> scrollBy(220f) { canScrollForward }
                    AndroidKey.KEYCODE_DPAD_UP -> scrollBy(-220f) { canScrollBackward }
                    else -> false
                }
            }
            .focusable()
            .background(Emberfin.colors.surface, shape)
            .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
            .padding(14.dp)
            .verticalScroll(scroll),
    ) {
        Text(text, style = EmberfinType.meta, color = Emberfin.colors.onBackground)
    }
}

/** Black on white whatever the theme, in whole pixels per module so the edges stay sharp. */
@Composable
private fun QrImage(qr: BitMatrix) {
    Canvas(Modifier.size(QR_SIZE).background(Color.White).semantics { contentDescription = "QR code for a bug report" }) {
        val cell = (size.width.toInt() / qr.width).coerceAtLeast(1).toFloat()
        val start = ((size.width - cell * qr.width) / 2).toInt().toFloat()
        for (y in 0 until qr.height) for (x in 0 until qr.width) {
            if (qr[x, y]) drawRect(Color.Black, Offset(start + x * cell, start + y * cell), Size(cell, cell))
        }
    }
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Emberfin diagnostics", text))
}

const val REPORT_TAG = "diagnostics-report"
/** 680 px on a 1080p TV: 5 px per module for the biggest code (125 modules with its margin). */
private val QR_SIZE = 340.dp
