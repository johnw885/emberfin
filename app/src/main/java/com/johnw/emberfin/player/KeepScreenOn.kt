package com.johnw.emberfin.player

import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.Player
import com.johnw.emberfin.playback.ScreenAwakePolicy
import kotlinx.coroutines.delay

/**
 * Whether the player's window should keep the screen on (see [ScreenAwakePolicy]): true while the
 * video plays or buffers, and for the TV's screensaver timeout after it pauses, ends or fails.
 * The caller puts it on the video's view, so leaving the player always lets the screen go.
 */
@Composable
fun rememberKeepScreenOn(player: Player): Boolean {
    val context = LocalContext.current
    val graceMs = remember {
        val timeout = runCatching {
            Settings.System.getLong(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT)
        }.getOrNull()
        ScreenAwakePolicy.graceMs(timeout)
    }
    var active by remember(player) { mutableStateOf(ScreenAwakePolicy.isActive(player.playWhenReady, player.playbackState)) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                active = ScreenAwakePolicy.isActive(player.playWhenReady, player.playbackState)
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    // Starts on: the player opens to play, and a first frame shouldn't race the screensaver.
    var keepOn by remember(player) { mutableStateOf(true) }
    LaunchedEffect(active, graceMs) {
        if (active) {
            keepOn = true
        } else {
            delay(graceMs)
            keepOn = false
        }
    }
    LaunchedEffect(keepOn) { Log.i(TAG, "Keep screen on: $keepOn (grace ${graceMs / 1000}s)") }
    return keepOn
}

private const val TAG = "EmberfinScreen"
