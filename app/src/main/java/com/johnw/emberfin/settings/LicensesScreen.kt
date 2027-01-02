package com.johnw.emberfin.settings

import android.content.Context
import android.view.KeyEvent as AndroidKey
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import com.johnw.emberfin.R
import com.johnw.emberfin.nav.AppNavigator
import com.johnw.emberfin.ui.Dimens
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinType
import com.johnw.emberfin.ui.R as UiR
import com.mikepenz.aboutlibraries.Libs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One open-source component and its licence, as the AboutLibraries plugin collected it at build time. */
data class LicenseEntry(val name: String, val version: String?, val licenses: String, val text: String)

internal object BundledLicenses {
    const val APACHE_2_0 = "Apache-2.0"
    const val BSD_3_CLAUSE = "BSD-3-Clause"
    const val MIT = "MIT"
    const val LGPL_2_1 = "LGPL-2.1"
    const val LGPL_3_0 = "LGPL-3.0"
    const val GPL_3_0 = "GPL-3.0"
    const val OFL_1_1 = "OFL-1.1"

    fun keyFor(spdxId: String?, name: String, url: String?): String? {
        val id = spdxId?.trim().orEmpty()
        val n = name.trim()
        val u = url.orEmpty()
        return when {
            id.equals("Apache-2.0", ignoreCase = true) || n.contains("Apache", ignoreCase = true) && n.contains("2.0") || u.contains("LICENSE-2.0", ignoreCase = true) -> APACHE_2_0
            id.equals("BSD-3-Clause", ignoreCase = true) || n.equals("BSD-3-Clause", ignoreCase = true) || u.contains("BSD-3-Clause", ignoreCase = true) -> BSD_3_CLAUSE
            id.equals("MIT", ignoreCase = true) || n.equals("MIT", ignoreCase = true) || n.equals("The MIT License", ignoreCase = true) || u.contains("/mit", ignoreCase = true) -> MIT
            id.startsWith("LGPL-2.1", ignoreCase = true) || n.contains("Lesser General Public License v2.1", ignoreCase = true) || u.contains("lgpl-2.1", ignoreCase = true) -> LGPL_2_1
            id.startsWith("LGPL-3.0", ignoreCase = true) || n.contains("Lesser General Public License v3", ignoreCase = true) || u.contains("lgpl-3.0", ignoreCase = true) -> LGPL_3_0
            id.startsWith("GPL-3.0", ignoreCase = true) || n.contains("General Public License v3", ignoreCase = true) || u.contains("/gpl-3.0", ignoreCase = true) -> GPL_3_0
            id.equals("OFL-1.1", ignoreCase = true) || n.contains("Open Font License", ignoreCase = true) -> OFL_1_1
            else -> null
        }
    }

    fun resolveText(
        spdxId: String?,
        name: String,
        url: String?,
        content: String?,
        bundled: Map<String, String>,
    ): String {
        val existing = content?.takeIf { it.isNotBlank() }
        if (existing != null) return existing
        val key = keyFor(spdxId, name, url)
        val full = key?.let { bundled[it] }?.takeIf { it.isNotBlank() }
        val header = listOfNotNull(name.takeIf { it.isNotBlank() }, url?.takeIf { it.isNotBlank() }).joinToString("\n")
        return when {
            full != null && header.isNotBlank() -> "$header\n\n$full"
            full != null -> full
            else -> header
        }
    }

    /** Components bundled outside Gradle's dependency metadata (fonts and prebuilt native libraries). */
    fun bundledExtras(bundled: Map<String, String>): List<LicenseEntry> = listOf(
        LicenseEntry(
            name = "Inter (font)",
            version = "4",
            licenses = OFL_1_1,
            text = bundled.getValue(OFL_1_1),
        ),
        LicenseEntry(
            name = "FFmpeg (audio decoders)",
            version = "6.0",
            licenses = "GNU Lesser General Public License v2.1 or later",
            text = resolveText(
                spdxId = "LGPL-2.1-or-later",
                name = "GNU Lesser General Public License v2.1 or later",
                url = "https://ffmpeg.org",
                content = null,
                bundled = bundled,
            ),
        ),
        LicenseEntry(
            name = "Media3 FFmpeg extension",
            version = "1.11.1",
            licenses = APACHE_2_0,
            text = resolveText(
                spdxId = APACHE_2_0,
                name = "The Apache License, Version 2.0",
                url = "https://developer.android.com/media/media3",
                content = null,
                bundled = bundled,
            ),
        ),
    )
}

private fun readRaw(context: Context, resId: Int): String =
    context.resources.openRawResource(resId).bufferedReader().use { it.readText() }

/** Reads `res/raw/aboutlibraries.json` (generated by the AboutLibraries Gradle plugin) plus bundled full texts, font, and native decoders. */
fun loadLicenses(context: Context): List<LicenseEntry> {
    val json = readRaw(context, R.raw.aboutlibraries)
    val lgpl = readRaw(context, UiR.raw.license_lgpl_3_0)
    val gpl = readRaw(context, UiR.raw.license_gpl_3_0)
    val bundled = mapOf(
        BundledLicenses.APACHE_2_0 to readRaw(context, UiR.raw.license_apache_2_0),
        BundledLicenses.BSD_3_CLAUSE to readRaw(context, UiR.raw.license_bsd_3_clause),
        BundledLicenses.MIT to readRaw(context, UiR.raw.license_mit),
        BundledLicenses.LGPL_2_1 to readRaw(context, UiR.raw.license_lgpl_2_1),
        // LGPL-3.0 incorporates GPL-3.0 by reference, so show both together for completeness.
        BundledLicenses.LGPL_3_0 to "$lgpl\n\n$gpl",
        BundledLicenses.GPL_3_0 to gpl,
        BundledLicenses.OFL_1_1 to readRaw(context, UiR.raw.inter_ofl),
    )
    val libs = Libs.Builder().withJson(json).build()
    val fromGradle = libs.libraries.map { lib ->
        LicenseEntry(
            name = lib.name,
            version = lib.artifactVersion,
            licenses = lib.licenses.joinToString { l ->
                l.spdxId?.takeIf { it.isNotBlank() }
                    ?: BundledLicenses.keyFor(l.spdxId, l.name, l.url)
                    ?: l.name
            }.ifEmpty { "See project" },
            text = lib.licenses.joinToString("\n\n") { l ->
                BundledLicenses.resolveText(l.spdxId, l.name, l.url, l.licenseContent, bundled)
            }.ifEmpty { lib.website ?: "" },
        )
    }
    return (fromGradle + BundledLicenses.bundledExtras(bundled)).sortedBy { it.name.lowercase() }
}

@Composable
fun LicensesScreen(nav: AppNavigator) {
    val context = LocalContext.current
    val entries by produceState<List<LicenseEntry>?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { loadLicenses(context) }.getOrDefault(emptyList()) }
    }
    var open by remember { mutableStateOf<LicenseEntry?>(null) }
    val first = remember { FocusRequester() }
    BackHandler { nav.back() }
    LaunchedEffect(entries?.isNotEmpty()) { if (entries?.isNotEmpty() == true) runCatching { first.requestFocus() } }

    Column(Modifier.fillMaxSize().background(Emberfin.colors.background)) {
        Text(
            "Open-source licences", style = EmberfinType.headline, color = Emberfin.colors.onBackground,
            modifier = Modifier.padding(start = Dimens.ScreenPadding, top = 36.dp),
        )
        Text(
            "Emberfin is Apache-2.0 licensed and built on these projects.", style = EmberfinType.body, color = Emberfin.colors.muted,
            modifier = Modifier.padding(start = Dimens.ScreenPadding, top = 4.dp, bottom = 6.dp),
        )
        LazyColumn(
            contentPadding = PaddingValues(start = Dimens.ScreenPadding, end = Dimens.ScreenPadding, top = 6.dp, bottom = 60.dp),
            modifier = Modifier.widthIn(max = 720.dp),
        ) {
            itemsIndexed(entries.orEmpty(), key = { i, e -> "$i/${e.name}" }) { i, e ->
                SettingRow(
                    label = e.name + (e.version?.let { "  $it" } ?: ""),
                    value = e.licenses,
                    opens = true, onClick = { open = e },
                    modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                )
            }
        }
    }
    open?.let { LicenseDialog(it) { open = null } }
}

/** The licence text; Up/Down scroll it. */
@Composable
private fun LicenseDialog(entry: LicenseEntry, onDismiss: () -> Unit) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .width(640.dp)
                .heightIn(max = 440.dp)
                .background(Emberfin.colors.surface, RoundedCornerShape(10.dp))
                .padding(22.dp)
                .focusRequester(focus)
                .focusable()
                .onKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (ev.nativeKeyEvent.keyCode) {
                        AndroidKey.KEYCODE_DPAD_DOWN -> { scope.launch { scroll.animateScrollBy(220f) }; true }
                        AndroidKey.KEYCODE_DPAD_UP -> { scope.launch { scroll.animateScrollBy(-220f) }; true }
                        AndroidKey.KEYCODE_DPAD_CENTER, AndroidKey.KEYCODE_ENTER -> { onDismiss(); true }
                        else -> false
                    }
                },
        ) {
            Text(entry.name, style = EmberfinType.title, color = Emberfin.colors.onBackground)
            Text(entry.licenses, style = EmberfinType.meta, color = Emberfin.colors.accent)
            Spacer(Modifier.height(10.dp))
            Column(Modifier.verticalScroll(scroll)) {
                Text(entry.text, style = EmberfinType.label, color = Emberfin.colors.muted)
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}
