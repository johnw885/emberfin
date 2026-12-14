package com.johnw.emberfin.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Remembers one value per key for [ttlMs], and shares a load in progress: callers that ask while
 * it runs all wait for the same result instead of starting their own. Loads run in [scope], so a
 * caller that goes away (a refresh cancelled by the next one) doesn't cancel the load for the
 * others. A failed load isn't kept: the next caller tries again.
 *
 * With [staleWhileRevalidate], an expired value is still returned at once while one background
 * load replaces it; a failed background load keeps the old value (the next caller tries again).
 */
class SharedLoadCache<K, V>(
    private val scope: CoroutineScope,
    private val ttlMs: Long,
    private val clock: () -> Long = System::currentTimeMillis,
    private val staleWhileRevalidate: Boolean = false,
) {
    private class Entry<V>(val startedAt: Long, val value: Deferred<V>) {
        /** A background reload of this expired entry is running (stale-while-revalidate). */
        var revalidating = false
    }

    private val lock = Mutex()
    private val entries = HashMap<K, Entry<V>>()

    suspend fun get(key: K, load: suspend () -> V): V {
        val deferred = lock.withLock {
            val now = clock()
            val e = entries[key]
            val live = e != null && !e.value.isCancelled
            when {
                live && (!e.value.isCompleted || now - e.startedAt < ttlMs) -> e.value
                live && staleWhileRevalidate -> e.value.also { if (!e.revalidating) revalidate(key, e, now, load) }
                else -> scope.async { load() }.also { entries[key] = Entry(now, it) }
            }
        }
        return deferred.await()
    }

    /** Called under [lock]: reloads [stale] in the background and swaps the result in if it's still current. */
    private fun revalidate(key: K, stale: Entry<V>, now: Long, load: suspend () -> V) {
        stale.revalidating = true
        scope.launch {
            val fresh: Result<V> = try {
                Result.success(load())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            lock.withLock {
                if (entries[key] !== stale) return@withLock // cleared or replaced meanwhile
                fresh.fold(
                    onSuccess = { entries[key] = Entry(now, CompletableDeferred(it)) },
                    onFailure = { stale.revalidating = false },
                )
            }
        }
    }

    suspend fun clear() = lock.withLock { entries.clear() }
}
