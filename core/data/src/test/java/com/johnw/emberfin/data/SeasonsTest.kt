package com.johnw.emberfin.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SeasonsTest {
    private fun keys(date: LocalDate, kids: Boolean = false) = Seasons.active(date, kids).map { it.key }

    @Test fun `halloween is all of October`() {
        assertFalse(Seasons.HALLOWEEN.isOn(LocalDate.of(2026, 9, 30)))
        assertTrue(Seasons.HALLOWEEN.isOn(LocalDate.of(2026, 10, 1)))
        assertTrue(Seasons.HALLOWEEN.isOn(LocalDate.of(2026, 10, 31)))
        assertFalse(Seasons.HALLOWEEN.isOn(LocalDate.of(2026, 11, 1)))
    }

    @Test fun `christmas window is unchanged`() {
        assertEquals(emptyList<String>(), keys(LocalDate.of(2026, 11, 14)))
        assertEquals(listOf("christmas"), keys(LocalDate.of(2026, 11, 15)))
        assertEquals(listOf("christmas"), keys(LocalDate.of(2026, 12, 25)))
        assertEquals(listOf("christmas"), keys(LocalDate.of(2027, 1, 1)))
        assertEquals(emptyList<String>(), keys(LocalDate.of(2027, 1, 2)))
        assertEquals("Christmas Movies", Seasons.CHRISTMAS.title)
    }

    @Test fun `no season in summer`() {
        assertEquals(emptyList<String>(), keys(LocalDate.of(2026, 7, 4)))
    }

    @Test fun `halloween never on kids profiles, christmas still is`() {
        assertEquals(listOf("halloween"), keys(LocalDate.of(2026, 10, 15)))
        assertEquals(emptyList<String>(), keys(LocalDate.of(2026, 10, 15), kids = true))
        assertEquals(listOf("christmas"), keys(LocalDate.of(2026, 12, 1), kids = true))
    }

    @Test fun `christmas joins tag and genre, halloween falls back to horror`() {
        assertEquals(listOf(1, 2, 3), Seasons.CHRISTMAS.combine(listOf(1, 2), listOf(2, 3)) { it })
        assertEquals(listOf(1, 2), Seasons.HALLOWEEN.combine(listOf(1, 2), listOf(3)) { it })
        assertEquals(listOf(3), Seasons.HALLOWEEN.combine(emptyList(), listOf(3)) { it })
    }
}
