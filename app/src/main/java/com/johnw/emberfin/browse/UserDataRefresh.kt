package com.johnw.emberfin.browse

import android.os.SystemClock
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
 * Suppresses redundant WebSocket `UserDataChanged` echo refreshes immediately after a local
 * mutation, without swallowing genuine changes on screens that haven't yet loaded the local
 * mutation itself. Pure clock-injected logic so it's unit-tested.
 */
object EchoSuppressor {
    const val ECHO_WINDOW_MS = 5_000L

    @Volatile private var lastLocalVersion: Long = 0L
    @Volatile private var lastLocalAtMs: Long = Long.MIN_VALUE

    fun recordLocal(version: Long, nowMs: Long = SystemClock.uptimeMillis()) {
        synchronized(this) {
            if (version >= lastLocalVersion) {
                lastLocalVersion = version
                lastLocalAtMs = nowMs
            }
        }
    }

    /**
     * True when [remoteBump] is a WebSocket echo right after a local mutation AND [loaded]
     * already reflects [lastLocalVersion].
     */
    fun shouldSuppress(
        loaded: UserDataVersion.Loaded,
        remoteBump: Boolean,
        nowMs: Long = SystemClock.uptimeMillis(),
    ): Boolean {
        if (!remoteBump) return false
        val localVer: Long
        val localAt: Long
        synchronized(this) {
            localVer = lastLocalVersion
            localAt = lastLocalAtMs
        }
        if (localVer <= 0L || localAt == Long.MIN_VALUE) return false
        if (loaded.isStale(localVer)) return false
        val elapsed = nowMs - localAt
        return elapsed in 0 until ECHO_WINDOW_MS
    }

    /** Resets recorded state (for unit tests). */
    internal fun resetForTest() {
        synchronized(this) {
            lastLocalVersion = 0L
            lastLocalAtMs = Long.MIN_VALUE
        }
    }
}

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
                if (!versions.lastBumpRemote && v > 0L) {
                    EchoSuppressor.recordLocal(v)
                }
                if (!loaded.isStale(v)) {
                    first = false
                    return@collectLatest
                }
                if (EchoSuppressor.shouldSuppress(loaded, versions.lastBumpRemote)) {
                    loaded.mark(v)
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
