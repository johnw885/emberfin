package com.johnw.emberfin.data

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class SeriesPlayTargetTest {
    private fun episode(n: Long, lastPlayed: LocalDateTime? = null, positionTicks: Long = 0, played: Boolean = false) = BaseItemDto(
        id = UUID(0L, n), type = BaseItemKind.EPISODE,
        userData = UserItemDataDto(
            playbackPositionTicks = positionTicks, playCount = if (played) 1 else 0, isFavorite = false,
            played = played, key = "ep$n", itemId = UUID(0L, n), lastPlayedDate = lastPlayed,
        ),
    )

    private val nov23 = LocalDateTime.of(2026, 11, 23, 20, 0)
    private val nov25 = LocalDateTime.of(2026, 11, 25, 20, 0)

    // The Expanse case: S1E1 half-watched on the 25th, S1E10 finished on the 23rd, Next Up S2E1.
    private val s1e1 = episode(1, lastPlayed = nov25, positionTicks = 1241L * 10_000_000)
    private val s1e10 = episode(10, lastPlayed = nov23, played = true)
    private val s2e1 = episode(11)

    @Test fun `resumable played after the episode Next Up follows wins`() {
        assertEquals(s1e1, SeriesPlayTarget.choose(s1e1, s2e1, s1e10))
    }

    @Test fun `Next Up wins when its episode was finished more recently`() {
        val older = episode(3, lastPlayed = nov23, positionTicks = 5_000_000_000)
        val finished = episode(10, lastPlayed = nov25, played = true)
        assertEquals(s2e1, SeriesPlayTarget.choose(older, s2e1, finished))
    }

    @Test fun `Next Up wins when the Next Up episode itself was played more recently`() {
        val older = episode(3, lastPlayed = nov23, positionTicks = 5_000_000_000)
        val next = episode(11, lastPlayed = nov25)
        assertEquals(next, SeriesPlayTarget.choose(older, next, null))
    }

    @Test fun `no resumable episode plays Next Up`() {
        assertEquals(s2e1, SeriesPlayTarget.choose(null, s2e1, s1e10))
    }

    @Test fun `no Next Up plays the resumable episode`() {
        assertEquals(s1e1, SeriesPlayTarget.choose(s1e1, null, s1e10))
    }

    @Test fun `nothing finished yet resumes`() {
        assertEquals(s1e1, SeriesPlayTarget.choose(s1e1, s2e1, null))
    }

    @Test fun `same episode from both is that episode`() {
        assertEquals(s1e1, SeriesPlayTarget.choose(s1e1, s1e1, s1e10))
    }

    @Test fun `nothing at all is null`() {
        assertNull(SeriesPlayTarget.choose(null, null, null))
    }
}
