package com.johnw.emberfin.data

import org.jellyfin.sdk.model.UUID
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/**
 * Today's titles for the rows the server fills at random (genre rows, seasonal rows), in memory,
 * keyed `<account>/<row key>/<epoch day>`. The day's first load picks at random and keeps the ids;
 * later refreshes that day ask for those ids, so the row doesn't reshuffle under the viewer every
 * time Home reloads. A new day (or an app restart without a cached screen from today) picks again.
 */
class DailyPicks {
    private val picks = ConcurrentHashMap<String, List<UUID>>()

    fun get(account: String, rowKey: String, day: Long): List<UUID>? = picks[key(account, rowKey, day)]

    fun put(account: String, rowKey: String, day: Long, ids: List<UUID>) {
        if (ids.isEmpty()) return
        // Only today's picks are ever read again: drop other days' as the day changes.
        val suffix = "/$day"
        picks.keys.removeAll { !it.endsWith(suffix) }
        picks[key(account, rowKey, day)] = ids
    }

    /** Seeds a pick (from a screen cached earlier today) unless the row already has one. */
    fun seed(account: String, rowKey: String, day: Long, ids: List<UUID>) {
        if (ids.isEmpty() || picks.containsKey(key(account, rowKey, day))) return
        put(account, rowKey, day, ids)
    }

    companion object {
        fun key(account: String, rowKey: String, day: Long) = "$account/$rowKey/$day"

        /** Whether a screen cached at [savedAtMs] was saved on [today] (local date in [zone]), so its rows can seed today's picks. */
        fun savedOn(today: LocalDate, savedAtMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean =
            savedAtMs > 0 && Instant.ofEpochMilli(savedAtMs).atZone(zone).toLocalDate() == today

        /**
         * [fetched] in the order of [ids] (titles the server no longer returns are left out), or
         * null when fewer than half came back: then the row is better picked afresh.
         */
        fun <T> reorder(ids: List<UUID>, fetched: List<T>, id: (T) -> UUID): List<T>? {
            val byId = fetched.associateBy(id)
            val ordered = ids.distinct().mapNotNull { byId[it] }
            return ordered.takeIf { it.isNotEmpty() && it.size * 2 >= ids.distinct().size }
        }
    }
}
