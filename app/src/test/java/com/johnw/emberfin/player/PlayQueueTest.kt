package com.johnw.emberfin.player

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayQueueTest {
    private val a = UUID(0, 1)
    private val b = UUID(0, 2)
    private val c = UUID(0, 3)
    private val d = UUID(0, 4)

    @Test fun `starts on the requested item`() {
        val q = PlayQueue(listOf(a, b, c), b, 5_000)
        assertEquals(b, q.current)
        assertEquals(1, q.index)
        assertEquals(5_000, q.startMs)
        assertEquals(c, q.peekNext)
    }

    @Test fun `an empty queue is just the item`() {
        val q = PlayQueue(emptyList(), a)
        assertEquals(listOf(a), q.items)
        assertNull(q.peekNext)
        assertFalse(q.hasPrevious)
    }

    @Test fun `an item missing from the queue is put first`() {
        val q = PlayQueue(listOf(b, c), a)
        assertEquals(a, q.current)
        assertEquals(listOf(a, b, c), q.items)
    }

    @Test fun `advancing inserts the next episode, so Previous goes back`() {
        val q = PlayQueue(emptyList(), a, 0)
        assertEquals(b, q.advanceTo(b))
        assertEquals(listOf(a, b), q.items)
        assertEquals(PlayerArgs.RESUME, q.startMs)
        assertEquals(a, q.previous())
        assertEquals(0, q.startMs)
        assertNull(q.previous())
    }

    @Test fun `advancing to the queued next item doesn't duplicate it`() {
        val q = PlayQueue(listOf(a, b), a)
        q.advanceTo(b)
        assertEquals(listOf(a, b), q.items)
        assertEquals(1, q.index)
    }

    @Test fun `enqueue next and last, skipping items already queued`() {
        val q = PlayQueue(listOf(a, b), a)
        assertTrue(q.enqueue(listOf(c), next = true))
        assertEquals(listOf(a, c, b), q.items)
        assertTrue(q.enqueue(listOf(b, d), next = false))
        assertEquals(listOf(a, c, b, d), q.items)
        assertFalse(q.enqueue(listOf(a, d), next = true))
    }

    @Test fun `replace starts a fresh queue`() {
        val q = PlayQueue(listOf(a, b, c), c)
        assertEquals(d, q.replaceWith(d))
        assertEquals(listOf(d), q.items)
        assertEquals(0, q.index)
    }

    @Test fun `retry replays the loaded item from the player's position`() {
        val q = PlayQueue(emptyList(), a, PlayerArgs.RESUME)
        assertEquals(a to 42_000L, q.retryTarget(planItemId = a, playerPositionMs = 42_000))
    }

    @Test fun `retry after the next item failed to load plays that item, not the old one`() {
        val q = PlayQueue(emptyList(), a, 0)
        q.advanceTo(b)
        // The player still holds episode A's stream and position.
        assertEquals(b to PlayerArgs.RESUME, q.retryTarget(planItemId = a, playerPositionMs = 2_500_000))
    }

    @Test fun `retry before anything loaded uses the requested start`() {
        val q = PlayQueue(emptyList(), a, 90_000)
        assertEquals(a to 90_000L, q.retryTarget(planItemId = null, playerPositionMs = 0))
    }

    @Test fun `a shuffled queue plays in the order given and then ends`() {
        val q = PlayQueue(listOf(c, a, b), c, shuffled = true)
        assertEquals(a, q.advanceTo(q.peekNext!!))
        assertEquals(b, q.advanceTo(q.peekNext!!))
        // Nothing after the last one, and still shuffled: the player doesn't look up the series' next episode.
        assertNull(q.peekNext)
        assertTrue(q.shuffled)
        assertEquals(a, q.previous())
    }

    @Test fun `an episode picked by hand ends the shuffle`() {
        val q = PlayQueue(listOf(c, a), c, shuffled = true)
        q.replaceWith(d)
        assertFalse(q.shuffled)
        assertFalse(PlayQueue(listOf(a, b), a).shuffled)
    }
}
