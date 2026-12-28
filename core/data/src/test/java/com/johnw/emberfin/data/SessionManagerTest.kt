package com.johnw.emberfin.data

import com.johnw.emberfin.data.db.SeriesTracksDao
import com.johnw.emberfin.data.db.SeriesTracksEntity
import com.johnw.emberfin.data.db.SeriesTracksKeys
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SessionManagerTest {
    private class FakeSeriesTracksDao : SeriesTracksDao {
        val rows = LinkedHashMap<String, SeriesTracksEntity>()

        override suspend fun get(key: String): SeriesTracksEntity? = rows[key]

        override suspend fun put(entity: SeriesTracksEntity) {
            rows[entity.key] = entity
        }

        override suspend fun deletePrefix(prefix: String) {
            // Simulate SQL LIKE '<prefix>%' ESCAPE '\' accurately.
            val unescaped = buildString {
                var i = 0
                while (i < prefix.length) {
                    if (prefix[i] == '\\' && i + 1 < prefix.length) {
                        append(prefix[i + 1])
                        i += 2
                    } else {
                        append(prefix[i])
                        i++
                    }
                }
            }
            rows.keys.removeAll { it.startsWith(unescaped) }
        }
    }

    @Test fun `likePrefix escapes SQL wildcards and appends slash separator`() {
        assertEquals("srv/1/", SeriesTracksKeys.likePrefix("srv/1"))
        assertEquals("srv\\_a/1\\%2\\\\3/", SeriesTracksKeys.likePrefix("srv_a/1%2\\3"))
    }

    @Test fun `clearProfileData removes row cache, series tracks, and invokes callback for that profile only`() = runBlocking {
        val me = "srv1/1"
        val similar = "srv1/10"
        val cache = MemoryRowCache()
        cache.save(ScreenCacheKeys.home(me, kids = false), null, emptyList())
        cache.save(ScreenCacheKeys.home(similar, kids = false), null, emptyList())

        val dao = FakeSeriesTracksDao()
        dao.put(SeriesTracksEntity("$me/series-a", audioSet = true))
        dao.put(SeriesTracksEntity("$me/series-b", subtitleOff = true))
        dao.put(SeriesTracksEntity("$similar/series-a", audioSet = true))

        val clearedCallbacks = mutableListOf<String>()

        SessionManager.clearProfileData(
            profileKey = me,
            rowCache = cache,
            seriesTracks = dao,
            onProfileCleared = { clearedCallbacks += it },
        )

        assertNull(cache.load(ScreenCacheKeys.home(me, kids = false)))
        assertNotNull(cache.load(ScreenCacheKeys.home(similar, kids = false)))

        assertNull(dao.get("$me/series-a"))
        assertNull(dao.get("$me/series-b"))
        assertNotNull(dao.get("$similar/series-a"))

        assertEquals(listOf(me), clearedCallbacks)
    }
}
