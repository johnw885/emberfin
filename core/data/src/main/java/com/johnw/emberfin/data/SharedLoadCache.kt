package com.johnw.emberfin.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Remembers one value per key for [ttlMs], and shares a load in progress: callers that ask while
 * it runs all wait for the same result instead of starting their own. Loads run in [scope], so a
 * caller that goes away (a refresh cancelled by the next one) doesn't cancel the load for the
 * others. A failed load isn't kept: the next caller tries again.
 */
class SharedLoadCache<K, V>(
    private val scope: CoroutineScope,
    private val ttlMs: Long,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry<V>(val startedAt: Long, val value: Deferred<V>)

    private val lock = Mutex()
    private val entries = HashMap<K, Entry<V>>()

    suspend fun get(key: K, load: suspend () -> V): V {
        val deferred = lock.withLock {
            val now = clock()
            val e = entries[key]
            val usable = e != null && !e.value.isCancelled && (!e.value.isCompleted || now - e.startedAt < ttlMs)
            if (usable) e!!.value
            else scope.async { load() }.also { entries[key] = Entry(now, it) }
        }
        return deferred.await()
    }

    suspend fun clear() = lock.withLock { entries.clear() }
}
