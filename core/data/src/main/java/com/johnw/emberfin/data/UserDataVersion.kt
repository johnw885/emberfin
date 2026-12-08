package com.johnw.emberfin.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * A counter that goes up whenever the user's data (watched state, resume points, My List, thumbs)
 * may have changed: on the server's UserDataChanged message, after the player's final stop
 * report, and after a change made in the app. Every browse screen remembers the version it last
 * loaded ([Loaded]) and refreshes when it's back on screen and the counter has moved on. A
 * StateFlow, so nothing is lost while a screen is covered by Details or the player.
 */
class UserDataVersion {
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    /** Whether the last bump came from another client (screens wait a little to batch those). */
    @Volatile var lastBumpRemote: Boolean = false
        private set

    fun bump(remote: Boolean = false) {
        lastBumpRemote = remote
        _version.update { it + 1 }
    }

    /**
     * A change made from the screen that loaded [loaded]: every other screen goes stale, and that
     * one stays current if it was (it updates itself, so it shouldn't reload everything).
     */
    fun bumpFrom(loaded: Loaded) {
        val wasCurrent = !loaded.isStale(version.value)
        bump()
        if (wasCurrent) loaded.mark(version.value)
    }

    /** The version one screen loaded. */
    class Loaded {
        @Volatile var version: Long = NONE
            private set

        /** Call when a load starts: changes made after this point make the screen stale again. */
        fun mark(current: Long) {
            version = current
        }

        /** True when [current] is newer than what was loaded. Nothing loaded yet is not stale (the first load is on its way). */
        fun isStale(current: Long): Boolean = version != NONE && current > version

        private companion object {
            const val NONE = -1L
        }
    }
}
