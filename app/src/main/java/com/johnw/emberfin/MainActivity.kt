package com.johnw.emberfin

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.compose.rememberNavController
import com.johnw.emberfin.nav.PlayerRoute
import com.johnw.emberfin.nav.EmberfinNavHost
import androidx.lifecycle.lifecycleScope
import com.johnw.emberfin.data.ApiHealth
import com.johnw.emberfin.home.HomeViewModel
import com.johnw.emberfin.playback.FrameRateMode
import com.johnw.emberfin.player.PlayerViewModel
import com.johnw.emberfin.remote.RemoteControl
import com.johnw.emberfin.remote.RemoteMessageBanner
import com.johnw.emberfin.search.DeepLink
import com.johnw.emberfin.search.DeepLinks
import com.johnw.emberfin.settings.SettingsStore
import com.johnw.emberfin.syncplay.SyncPlay
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import com.johnw.emberfin.ui.EmberfinColors
import com.johnw.emberfin.ui.EmberfinTheme
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    private val debugPlay = Channel<PlayerRoute>(Channel.CONFLATED)
    /** Google TV search: a title to open or a query to search for. */
    private val deepLinks = Channel<DeepLink>(Channel.CONFLATED)
    private val settings: SettingsStore by inject()
    private val health: ApiHealth by inject()
    private val remote: RemoteControl by inject()
    private val syncPlay: SyncPlay by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            handleDebugIntent(intent)
            handleDeepLink(intent)
        }
        setContent {
            // Settings load in the background at app start; screens read them from memory.
            val settingsReady by settings.ready.collectAsState(initial = false)
            EmberfinTheme {
                Box(Modifier.fillMaxSize().background(EmberfinColors.Background)) {
                    if (settingsReady) EmberfinNavHost(rememberNavController(), debugPlay.receiveAsFlow(), deepLinks.receiveAsFlow())
                    RemoteMessageBanner(remote)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        remote.setForeground(true)
    }

    override fun onStop() {
        remote.setForeground(false)
        // Nobody's watching here any more: don't make a SyncPlay group wait for this TV.
        syncPlay.leaveQuietly()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDebugIntent(intent)
        handleDeepLink(intent)
    }

    private fun handleDeepLink(intent: Intent?) {
        intent ?: return
        val link = DeepLinks.parse(
            intent.action, intent.dataString, intent.getStringExtra(SearchManager.QUERY),
        ) ?: return
        deepLinks.trySend(link)
    }

    /**
     * Debug builds only: `adb shell am start -n com.johnw.emberfin/.MainActivity
     * --es play_item_id <id> [--el start_ms <ms>, -1 = resume]` plays an item directly, for playback testing.
     */
    private fun handleDebugIntent(intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return
        // `--ei max_bitrate <bps>` sets the quality cap, `--es frame_rate OFF|SEAMLESS|ALWAYS` the frame-rate mode.
        if (intent.hasExtra("max_bitrate")) {
            val bps = intent.getIntExtra("max_bitrate", 0)
            lifecycleScope.launch { settings.update(null) { it.copy(maxBitrate = bps) } }
        }
        // `--ez offline true|false` makes the active server look unreachable (tests the retry banner).
        if (intent.hasExtra("offline")) health.simulateOffline = intent.getBooleanExtra("offline", false)
        intent.getStringExtra("frame_rate")?.let { v ->
            FrameRateMode.entries.firstOrNull { it.name == v }?.let { mode ->
                lifecycleScope.launch { settings.update(null) { it.copy(frameRateMode = mode) } }
            }
        }
        // `--ei still_watching_episodes <n>` / `--el still_watching_idle_ms <ms>`: ask sooner, for testing the prompt.
        if (intent.hasExtra("still_watching_episodes")) PlayerViewModel.debugStillWatchingEpisodes = intent.getIntExtra("still_watching_episodes", 0).takeIf { it > 0 }
        if (intent.hasExtra("still_watching_idle_ms")) PlayerViewModel.debugStillWatchingIdleMs = intent.getLongExtra("still_watching_idle_ms", 0L).takeIf { it > 0 }
        // `--es today 2026-07-04` fakes the date for seasonal rows (empty = the real date); reopen Home to apply.
        intent.getStringExtra("today")?.let { d ->
            HomeViewModel.debugToday = runCatching { LocalDate.parse(d) }.getOrNull()
        }
        val id = intent.getStringExtra("play_item_id") ?: return
        debugPlay.trySend(PlayerRoute(id, intent.getLongExtra("start_ms", 0L)))
    }
}
