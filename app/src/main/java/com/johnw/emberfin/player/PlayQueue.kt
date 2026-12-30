package com.johnw.emberfin.player

import java.util.UUID

/**
 * What the player plays, in order, and which item is current. Next episodes are inserted as
 * they play, so Previous goes back through them. Pure, so it's unit-tested.
 *
 * [startMs] is where the current item was asked to start ([PlayerArgs.RESUME] = the server's
 * resume point); [retryTarget] falls back to it when the item never got as far as the player.
 * [shuffled]: the items are in random order, so nothing follows the last one.
 */
class PlayQueue(items: List<UUID>, start: UUID, startMs: Long = PlayerArgs.RESUME, shuffled: Boolean = false) {
    private val list: MutableList<UUID> = items.ifEmpty { listOf(start) }.toMutableList()

    var index: Int = list.indexOf(start).let { if (it >= 0) it else 0.also { list.add(0, start) } }
        private set

    var startMs: Long = startMs
        private set

    /** True until an episode is picked by hand ([replaceWith]): from there the series goes on in order. */
    var shuffled: Boolean = shuffled
        private set

    val items: List<UUID> get() = list.toList()
    val current: UUID get() = list[index]
    /** The queue's own next item (not the series' next episode, which the player looks up). */
    val peekNext: UUID? get() = list.getOrNull(index + 1)
    val hasPrevious: Boolean get() = index > 0

    operator fun contains(id: UUID) = id in list

    /** Moves on to [next], inserting it after the current item unless it's already there. */
    fun advanceTo(next: UUID): UUID {
        if (list.getOrNull(index + 1) != next) list.add(index + 1, next)
        index++
        startMs = PlayerArgs.RESUME
        return current
    }

    /** Back one item, played from its start. Null when this is the first. */
    fun previous(): UUID? {
        if (index == 0) return null
        index--
        startMs = 0
        return current
    }

    /** A fresh queue of just [id] (an episode picked in the Episodes panel). */
    fun replaceWith(id: UUID, fromMs: Long = PlayerArgs.RESUME): UUID {
        list.clear()
        list.add(id)
        index = 0
        startMs = fromMs
        shuffled = false
        return id
    }

    /** "Play next" / "Play last" from another client. Items already queued are skipped. False = nothing added. */
    fun enqueue(ids: List<UUID>, next: Boolean): Boolean {
        val fresh = ids.distinct().filterNot { it in list }
        if (fresh.isEmpty()) return false
        if (next) list.addAll(index + 1, fresh) else list.addAll(fresh)
        return true
    }

    /**
     * What Retry plays: always the current item. The player's position counts only when the
     * loaded stream ([planItemId]) is that item; otherwise the item failed before it loaded and
     * the old player's position belongs to the previous item.
     */
    fun retryTarget(planItemId: UUID?, playerPositionMs: Long): Pair<UUID, Long> =
        current to if (planItemId == current) playerPositionMs.coerceAtLeast(0) else startMs
}
