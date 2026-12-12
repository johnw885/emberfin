package com.johnw.emberfin.watchnext

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class WatchNextPlannerTest {
    private val now = 1_800_000_000_000L
    private fun id(n: Long) = UUID(0, n)
    private fun hex(n: Long) = id(n).toString().replace("-", "")
    private fun data(n: Long, positionTicks: Long = 0, played: Boolean = false, last: LocalDateTime? = null) = UserItemDataDto(
        playbackPositionTicks = positionTicks, playCount = 0, isFavorite = false, played = played, key = "k", itemId = id(n), lastPlayedDate = last,
    )
    private fun movie(n: Long, pos: Long = 600_000_000L, played: Boolean = false) = BaseItemDto(
        id = id(n), type = BaseItemKind.MOVIE, name = "Movie $n", runTimeTicks = 72_000_000_000L,
        userData = data(n, pos, played, LocalDateTime.of(2026, 12, 1, 20, 0)),
    )
    private fun episode(n: Long, series: Long, pos: Long = 0) = BaseItemDto(
        id = id(n), type = BaseItemKind.EPISODE, name = "Ep $n", seriesName = "Series $series", seriesId = id(1000 + series),
        parentIndexNumber = 2, indexNumber = 5, runTimeTicks = 26_400_000_000L, userData = data(n, pos),
    )

    @Test fun continueThenNextUp() {
        val e = WatchNextPlanner.entries(
            resume = listOf(movie(1), episode(2, series = 7, pos = 1_000_000_000L)),
            nextUp = listOf(episode(3, series = 7), episode(4, series = 8)),
            nowMs = now, image = { "img" }, zone = java.time.ZoneId.of("America/New_York"),
        )
        // Series 7 is already in Continue Watching, so its Next Up episode stays out.
        assertEquals(listOf(hex(1), hex(2), hex(4)), e.map { it.itemId })
        assertEquals(listOf(true, true, false), e.map { it.continuing })
        assertEquals(60_000L, e[0].positionMs)
        assertEquals("Series 7", e[1].title)
        assertEquals("Ep 2", e[1].episodeTitle)
        assertEquals(5, e[1].episode)
        assertNull(e[2].positionMs)
        // The SDK's 20:00 is New York time: 01:00 UTC the next day.
        assertEquals(java.time.Instant.parse("2026-12-02T01:00:00Z").toEpochMilli(), e[0].engagedMs)
        assertEquals(true, e[2].engagedMs < now)
    }

    @Test fun finishedAndUnstartedAreLeftOut() {
        val e = WatchNextPlanner.entries(listOf(movie(1, played = true), movie(2, pos = 0)), emptyList(), now, { null })
        assertEquals(emptyList<String>(), e.map { it.itemId })
    }

    @Test fun limit() {
        val e = WatchNextPlanner.entries((1L..20).map { movie(it) }, emptyList(), now, { null })
        assertEquals(WatchNextPlanner.LIMIT, e.size)
    }

    @Test fun diff() {
        val wanted = WatchNextPlanner.entries(listOf(movie(1), movie(2), movie(3)), emptyList(), now, { null })
        val published = listOf(
            PublishedProgram(10, hex(1), browsable = true),   // update
            PublishedProgram(11, hex(1), browsable = true),   // duplicate: delete
            PublishedProgram(12, hex(2), browsable = false),  // removed by the user: leave alone
            PublishedProgram(13, hex(9), browsable = true),   // finished or another profile's: delete
            PublishedProgram(14, null, browsable = true),     // not ours: delete
        )
        val d = WatchNextPlanner.diff(published, wanted)
        assertEquals(listOf(hex(3)), d.inserts.map { it.itemId })
        assertEquals(listOf(10L), d.updates.map { it.first })
        assertEquals(listOf(11L, 13L, 14L), d.deletes)
    }

    @Test fun clearingDeletesEverything() {
        val d = WatchNextPlanner.diff(listOf(PublishedProgram(1, hex(1), true), PublishedProgram(2, hex(2), false)), emptyList())
        assertEquals(listOf(1L, 2L), d.deletes)
    }
}
