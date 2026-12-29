package com.johnw.emberfin.browse

import com.johnw.emberfin.data.UserDataVersion
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BrowseUiFixesTest {
    private fun item(n: Long) = BaseItemDto(id = UUID(0L, n), type = BaseItemKind.MOVIE)
    private fun row(key: String) = RowUi(key, key, RowStyle.Poster, emptyList())

    @Before fun setUp() {
        EchoSuppressor.resetForTest()
    }

    @Test fun uniqueItemKeysDisambiguateDuplicatesWithoutChangingUniqueKeys() {
        val keys = uniqueItemKeys(listOf(item(1), item(2), item(1), item(1)))
        assertEquals(listOf(UUID(0L, 1).toString(), UUID(0L, 2).toString(), "${UUID(0L, 1)}#2", "${UUID(0L, 1)}#3"), keys)
        assertEquals(4, keys.distinct().size)
    }

    @Test fun uniqueRowKeysDisambiguateDuplicateRowKeys() {
        val keys = uniqueRowKeys(listOf(row("a"), row("b"), row("a")))
        assertEquals(listOf("a", "b", "a#2"), keys)
    }

    @Test fun findRowListIndexSearchesRowsAndGridRowsWithHeaderOffset() {
        val rows = listOf(row("resume"), row("latest"))
        val gridRows = listOf(row("grid/0"), row("grid/1"))
        assertEquals(1, findRowListIndex(rows, gridRows, hasGridHeader = true, rowKey = "latest"))
        assertEquals(3, findRowListIndex(rows, gridRows, hasGridHeader = true, rowKey = "grid/0"))
        assertEquals(4, findRowListIndex(rows, gridRows, hasGridHeader = true, rowKey = "grid/1"))
        assertEquals(2, findRowListIndex(rows, gridRows, hasGridHeader = false, rowKey = "grid/0"))
        assertEquals(-1, findRowListIndex(rows, gridRows, hasGridHeader = true, rowKey = "missing"))
        assertEquals(-1, findRowListIndex(rows, gridRows, hasGridHeader = true, rowKey = null))
    }

    @Test fun rowStyleFromNameFallsBackSafely() {
        assertEquals(RowStyle.Landscape, RowStyle.fromName("Landscape"))
        assertEquals(RowStyle.Poster, RowStyle.fromName("Poster"))
        assertEquals(RowStyle.Poster, RowStyle.fromName("UnknownStyle"))
    }

    @Test fun echoSuppressorSuppressesOnlyWhenLoadedAlreadyReflectsLocalMutation() {
        val loaded = UserDataVersion.Loaded().apply { mark(5L) }
        EchoSuppressor.recordLocal(version = 6L, nowMs = 1_000L)

        // Screen still at version 5 (hasn't reloaded local mutation 6 yet): must NOT suppress!
        assertFalse(EchoSuppressor.shouldSuppress(loaded, remoteBump = true, nowMs = 1_500L))

        // Screen now at version 6 (already refreshed for local mutation 6): suppress echo within window!
        loaded.mark(6L)
        assertTrue(EchoSuppressor.shouldSuppress(loaded, remoteBump = true, nowMs = 2_000L))

        // Non-remote bumps are never suppressed.
        assertFalse(EchoSuppressor.shouldSuppress(loaded, remoteBump = false, nowMs = 2_000L))

        // Outside the echo window, genuine remote changes must NOT be suppressed.
        assertFalse(EchoSuppressor.shouldSuppress(loaded, remoteBump = true, nowMs = 1_000L + EchoSuppressor.ECHO_WINDOW_MS))
    }

    @Test fun itemMenuChangeBumpsFromCurrentTabLoadedAndInvokesOnChangedOnce() {
        val versions = UserDataVersion()
        val homeLoaded = UserDataVersion.Loaded().apply { mark(versions.version.value) }
        val moviesLoaded = UserDataVersion.Loaded().apply { mark(versions.version.value) }
        var activeLoaded: UserDataVersion.Loaded? = homeLoaded
        var changedCount = 0

        // Simulate switching from Home to Movies before the menu action fires.
        activeLoaded = moviesLoaded
        applyItemMenuChange(versions, activeLoaded, onChanged = { changedCount++ }, recordLocal = { EchoSuppressor.recordLocal(it, nowMs = 500L) })

        assertEquals(1, changedCount)
        assertFalse(moviesLoaded.isStale(versions.version.value))
        assertTrue(homeLoaded.isStale(versions.version.value))
    }
}
