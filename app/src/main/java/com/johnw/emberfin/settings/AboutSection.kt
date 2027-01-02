package com.johnw.emberfin.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.johnw.emberfin.nav.AppNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** About's labels. Pure, so they're unit-tested. */
object AboutFormat {
    /** "Build 10203" for a release, "Build 10203 (debug)" otherwise. */
    fun build(versionCode: Int, buildType: String): String =
        if (buildType == "release") "Build $versionCode" else "Build $versionCode ($buildType)"

    /** "Jellyfin 10.11.5", or "Version unknown" when the server didn't say. */
    fun server(version: String?): String = version?.takeIf { it.isNotBlank() }?.let { "Jellyfin $it" } ?: "Version unknown"

    /** "48 MB" (whole MB, at least 1 when anything is cached), "Empty" for nothing. */
    fun cacheSize(bytes: Long): String = when {
        bytes <= 0 -> "Empty"
        else -> "${((bytes + 524_288) / 1_048_576).coerceAtLeast(1)} MB"
    }
}

/**
 * Settings → About: the server's name and version (never its address, so the screen is safe to
 * screenshot), the app's version and build, "Clear image cache", Diagnostics and the licences. [ask] opens a
 * choice dialog: title, options, selected index, then what to do with the pick.
 */
@Composable
internal fun AboutSection(
    vm: SettingsViewModel,
    server: ServerLine,
    nav: AppNavigator,
    openedRow: MutableState<String?>,
    ask: (String, List<String>, Int, (Int) -> Unit) -> Unit,
) {
    SettingsCard {
        SettingRow("Server: ${server.name}", value = AboutFormat.server(server.version), onClick = {})
        SettingRow(
            "Emberfin ${vm.appVersion}", value = vm.appBuild,
            hint = "A client for Jellyfin, not affiliated with the Jellyfin project", onClick = {},
        )
    }
    SettingsCard {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val loader = remember(context) { SingletonImageLoader.get(context) }
        var cleared by remember { mutableIntStateOf(0) }
        var size by remember { mutableStateOf<Long?>(null) }
        LaunchedEffect(cleared) { size = withContext(Dispatchers.IO) { loader.cachedBytes() } }
        SettingRow(
            "Clear image cache", value = size?.let { AboutFormat.cacheSize(it) },
            hint = "Posters and backdrops load again from the server",
        ) {
            ask("Clear the image cache?", listOf("Clear", "Cancel"), 1) { i ->
                if (i == 0) scope.launch {
                    withContext(Dispatchers.IO) { loader.clearCaches() }
                    cleared++
                }
            }
        }
        ScreenRow("Diagnostics", openedRow, nav::diagnostics, hint = "Device details and recent playback errors for a bug report")
        ScreenRow("Open-source licences", openedRow, nav::licenses)
    }
}

private fun ImageLoader.cachedBytes(): Long = (memoryCache?.size ?: 0L) + (diskCache?.size ?: 0L)

/** Coil's memory and disk caches. The disk part does file I/O: call it off the main thread. */
private fun ImageLoader.clearCaches() {
    memoryCache?.clear()
    diskCache?.clear()
}
