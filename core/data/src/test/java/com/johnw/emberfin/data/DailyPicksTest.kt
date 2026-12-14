package com.johnw.emberfin.data

import org.jellyfin.sdk.model.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class DailyPicksTest {
    private val ids = List(6) { UUID(0, it.toLong() + 1) }

    @Test fun `reorder follows the stored order`() {
        val fetched = listOf(ids[3], ids[0], ids[5], ids[1], ids[4], ids[2])
        assertEquals(ids, DailyPicks.reorder(ids, fetched) { it })
    }

    @Test fun `titles that no longer come back are left out`() {
        val fetched = listOf(ids[4], ids[0], ids[2])
        assertEquals(listOf(ids[0], ids[2], ids[4]), DailyPicks.reorder(ids, fetched) { it })
    }

    @Test fun `fewer than half back means pick again`() {
        assertNull(DailyPicks.reorder(ids, listOf(ids[0], ids[1])) { it })
        assertNull(DailyPicks.reorder(ids, emptyList<UUID>()) { it })
    }

    @Test fun `picks are per account, row and day`() {
        val p = DailyPicks()
        p.put("a", "genre/x", 100, ids.take(2))
        assertEquals(ids.take(2), p.get("a", "genre/x", 100))
        assertNull(p.get("b", "genre/x", 100))
        assertNull(p.get("a", "genre/y", 100))
        assertNull(p.get("a", "genre/x", 101))
    }

    @Test fun `a new day drops the old picks`() {
        val p = DailyPicks()
        p.put("a", "genre/x", 100, ids.take(2))
        p.put("a", "genre/y", 101, ids.take(3))
        assertNull(p.get("a", "genre/x", 100))
        assertEquals(ids.take(3), p.get("a", "genre/y", 101))
    }

    @Test fun `a seed never replaces a pick`() {
        val p = DailyPicks()
        p.put("a", "genre/x", 100, ids.take(2))
        p.seed("a", "genre/x", 100, ids.drop(2))
        assertEquals(ids.take(2), p.get("a", "genre/x", 100))
        p.seed("a", "genre/y", 100, ids.drop(2))
        assertEquals(ids.drop(2), p.get("a", "genre/y", 100))
    }

    @Test fun `only screens saved today seed`() {
        val day = LocalDate.of(2026, 12, 14)
        val noon = day.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertTrue(DailyPicks.savedOn(day, noon, ZoneOffset.UTC))
        assertFalse(DailyPicks.savedOn(day.plusDays(1), noon, ZoneOffset.UTC))
        assertFalse(DailyPicks.savedOn(day, 0, ZoneOffset.UTC))
    }
}
