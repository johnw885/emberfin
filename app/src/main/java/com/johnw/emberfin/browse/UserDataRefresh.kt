package com.johnw.emberfin.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.johnw.emberfin.data.UserDataVersion
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.koin.compose.koinInject

/**
 * Refreshes a screen whose data is older than [UserDataVersion]: at once when it comes back on
 * screen (from Details or the player), and while it's on screen after a change, a moment later
 * so a burst of changes reloads once ([REMOTE_DEBOUNCE_MS] for other clients, [LOCAL_DEBOUNCE_MS]
 * for this app's own, such as the player's final stop report).
 *
 * Works across Navigation Compose covering the screen: the version lives in an app singleton and
 * the loaded version in the ViewModel, neither of which a covered destination loses.
 */
@Composable
fun RefreshOnUserData(loaded: UserDataVersion.Loaded, refresh: () -> Unit) {
    val versions: UserDataVersion = koinInject()
    val owner = LocalLifecycleOwner.current
    val currentRefresh by rememberUpdatedState(refresh)
    LaunchedEffect(owner, versions, loaded) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var first = true
            versions.version.collectLatest { v ->
                if (!loaded.isStale(v)) {
                    first = false
                    return@collectLatest
                }
                delay(if (first || !versions.lastBumpRemote) LOCAL_DEBOUNCE_MS else REMOTE_DEBOUNCE_MS)
                first = false
                if (loaded.isStale(v)) currentRefresh()
            }
        }
    }
}

const val REMOTE_DEBOUNCE_MS = 3_000L
const val LOCAL_DEBOUNCE_MS = 300L
