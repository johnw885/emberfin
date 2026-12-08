package com.johnw.emberfin.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDataVersionTest {
    @Test fun nothingLoadedIsNotStale() {
        val v = UserDataVersion()
        v.bump()
        assertFalse(UserDataVersion.Loaded().isStale(v.version.value))
    }

    @Test fun aBumpAfterLoadingMakesTheScreenStale() {
        val v = UserDataVersion()
        val loaded = UserDataVersion.Loaded().apply { mark(v.version.value) }
        assertFalse(loaded.isStale(v.version.value))
        v.bump(remote = true)
        assertTrue(loaded.isStale(v.version.value))
        assertTrue(v.lastBumpRemote)
        loaded.mark(v.version.value)
        assertFalse(loaded.isStale(v.version.value))
    }

    @Test fun bumpsWhileCoveredAreNotLost() {
        // The old SharedFlow dropped events nobody collected; the counter keeps them.
        val v = UserDataVersion()
        val loaded = UserDataVersion.Loaded().apply { mark(v.version.value) }
        repeat(3) { v.bump() }
        assertEquals(3L, v.version.value)
        assertTrue(loaded.isStale(v.version.value))
    }

    @Test fun ownChangeKeepsACurrentScreenCurrentButNotOthers() {
        val v = UserDataVersion()
        val home = UserDataVersion.Loaded().apply { mark(v.version.value) }
        val details = UserDataVersion.Loaded().apply { mark(v.version.value) }
        v.bumpFrom(details)
        assertFalse(details.isStale(v.version.value))
        assertTrue(home.isStale(v.version.value))
        assertFalse(v.lastBumpRemote)
    }

    @Test fun ownChangeOnAStaleScreenLeavesItStale() {
        val v = UserDataVersion()
        val details = UserDataVersion.Loaded().apply { mark(v.version.value) }
        v.bump(remote = true)
        v.bumpFrom(details)
        assertTrue(details.isStale(v.version.value))
    }
}
