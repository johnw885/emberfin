package com.johnw.emberfin.ui

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpoilerGuardTest {
    private val guard = SpoilerGuard(on = true)

    private fun data(played: Boolean = false, position: Long = 0) = UserItemDataDto(
        playbackPositionTicks = position, playCount = 0, isFavorite = false, played = played, key = "k", itemId = UUID(0, 1),
    )

    private fun episode(user: UserItemDataDto? = data(), still: Boolean = true) = BaseItemDto(
        id = UUID(0, 1), type = BaseItemKind.EPISODE, name = "The End", overview = "Everyone leaves.", userData = user,
        imageTags = if (still) mapOf(ImageType.PRIMARY to "still") else emptyMap(),
    )

    /** Like ImageUrls: the episode's own still first, else its series' picture (when [series]). */
    private fun art(series: Boolean): (BaseItemDto) -> Art? = { item ->
        when {
            item.imageTags?.containsKey(ImageType.PRIMARY) == true -> Art("own", "blur")
            series -> Art("series", "series-blur")
            else -> null
        }
    }

    @Test fun `only episodes not started or watched are hidden`() {
        assertTrue(guard.hides(episode()))
        assertTrue(guard.hides(episode(user = null)))
        assertFalse(guard.hides(episode(data(position = 1))))
        assertFalse(guard.hides(episode(data(played = true))))
        BaseItemKind.entries.filter { it != BaseItemKind.EPISODE }.forEach { assertFalse(guard.hides(episode().copy(type = it))) }
    }

    @Test fun `nothing is hidden while the mode is off`() {
        val off = SpoilerGuard()
        assertFalse(off.hides(episode()))
        assertEquals("Everyone leaves.", off.overview(episode()))
        assertEquals(Art("own", "blur"), off.blurOwn(episode(), art(series = true)))
        assertEquals(episode(), off.forLauncher(episode()))
    }

    @Test fun `a hidden synopsis is replaced, and a missing one stays missing`() {
        assertEquals(SpoilerGuard.HIDDEN_OVERVIEW, guard.overview(episode()))
        assertNull(guard.overview(episode().copy(overview = null)))
        assertEquals("Everyone leaves.", guard.overview(episode(data(played = true))))
    }

    @Test fun `tiles blur the episode's own still but show the series' picture`() {
        assertEquals(Art(null, "blur"), guard.blurOwn(episode(), art(series = true)))
        assertEquals(Art("series", "series-blur"), guard.blurOwn(episode(still = false), art(series = true)))
        assertEquals(Art("own", "blur"), guard.blurOwn(episode(data(position = 1)), art(series = true)))
        assertNull(guard.blurOwn(episode(still = false), art(series = false)))
    }

    @Test fun `backdrops prefer the series' picture to a blur`() {
        assertEquals(Art("series", "series-blur"), guard.pickBackdrop(episode(), art(series = true)))
        assertEquals(Art(null, "blur"), guard.pickBackdrop(episode(), art(series = false)))
        assertEquals(Art("own", "blur"), guard.pickBackdrop(episode(data(played = true)), art(series = true)))
    }

    @Test fun `the launcher never gets a hidden episode's own pictures`() {
        val item = episode().copy(
            imageTags = mapOf(ImageType.PRIMARY to "a", ImageType.THUMB to "b", ImageType.LOGO to "c"), backdropImageTags = listOf("d"),
        )
        val safe = guard.forLauncher(item)
        assertEquals(mapOf(ImageType.LOGO to "c"), safe.imageTags)
        assertNull(safe.backdropImageTags)
        assertEquals(item.copy(userData = data(played = true)), guard.forLauncher(item.copy(userData = data(played = true))))
    }
}
