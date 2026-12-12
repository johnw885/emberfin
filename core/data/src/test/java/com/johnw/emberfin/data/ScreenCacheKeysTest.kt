package com.johnw.emberfin.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenCacheKeysTest {
    private val me = "srv1/user-a"
    private val other = "srv1/user-ab"

    @Test fun `every key of a profile belongs to it`() {
        listOf(
            ScreenCacheKeys.home(me, kids = false),
            ScreenCacheKeys.home(me, kids = true),
            ScreenCacheKeys.tab("MOVIES", me),
            ScreenCacheKeys.tab("SHOWS", me),
        ).forEach { assertTrue(it, ScreenCacheKeys.belongsTo(it, me)) }
    }

    @Test fun `keys match the old literal format`() {
        assertEquals("home/srv1/user-a", ScreenCacheKeys.home(me, kids = false))
        assertEquals("home/srv1/user-a/kids", ScreenCacheKeys.home(me, kids = true))
        assertEquals("tab/MOVIES/srv1/user-a", ScreenCacheKeys.tab("MOVIES", me))
    }

    @Test fun `another profile's keys don't, even when one id starts with the other`() {
        listOf(
            ScreenCacheKeys.home(other, kids = false),
            ScreenCacheKeys.home(other, kids = true),
            ScreenCacheKeys.tab("MOVIES", other),
            ScreenCacheKeys.tab("MOVIES", "srv2/user-a"),
        ).forEach { assertFalse(it, ScreenCacheKeys.belongsTo(it, me)) }
    }

    @Test fun `clearProfile removes only that profile's screens`() = runBlocking {
        val cache = MemoryRowCache()
        val mine = listOf(ScreenCacheKeys.home(me, false), ScreenCacheKeys.home(me, true), ScreenCacheKeys.tab("MOVIES", me))
        val theirs = listOf(ScreenCacheKeys.home(other, false), ScreenCacheKeys.tab("MOVIES", other))
        (mine + theirs).forEach { cache.save(it, null, emptyList()) }
        cache.clearProfile(me)
        mine.forEach { assertNull(it, cache.load(it)) }
        theirs.forEach { assertNotNull(it, cache.load(it)) }
    }
}
