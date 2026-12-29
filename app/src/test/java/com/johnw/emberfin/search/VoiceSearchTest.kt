package com.johnw.emberfin.search

import com.johnw.emberfin.ui.SpoilerGuard
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceSearchTest {
    private val id = "0123456789abcdef0123456789abcdef"

    @Test fun viewOpensDetails() {
        assertEquals(DeepLink.Details(id), DeepLinks.parse("android.intent.action.VIEW", DeepLinks.itemUri(id), null))
        assertEquals(DeepLink.Details("01234567-89ab-cdef-0123-456789abcdef"),
            DeepLinks.parse("android.intent.action.VIEW", "emberfin://item/01234567-89ab-cdef-0123-456789abcdef", null))
    }

    @Test fun playLinkResumes() {
        assertEquals(DeepLink.Play(id), DeepLinks.parse("android.intent.action.VIEW", DeepLinks.playUri(id), null))
    }

    @Test fun badLinksAreIgnored() {
        assertNull(DeepLinks.parse("android.intent.action.VIEW", "emberfin://item/../settings", null))
        assertNull(DeepLinks.parse("android.intent.action.VIEW", "https://example.com/item/$id", null))
        assertNull(DeepLinks.parse("android.intent.action.MAIN", null, "x"))
    }

    @Test fun searchIntents() {
        assertEquals(DeepLink.Search("the expanse"), DeepLinks.parse("android.intent.action.SEARCH", null, "  the expanse "))
        assertEquals(DeepLink.Search("elf"), DeepLinks.parse(DeepLinks.ASSISTANT_SEARCH, null, "elf"))
        assertNull(DeepLinks.parse("android.intent.action.SEARCH", null, "  "))
    }

    @Test fun rowsPutTitlesFirst() {
        val episode = BaseItemDto(id = UUID(0, 1), type = BaseItemKind.EPISODE, name = "Dulcinea", seriesName = "The Expanse",
            parentIndexNumber = 1, indexNumber = 1, runTimeTicks = 44 * 60 * 10_000_000L)
        val series = BaseItemDto(id = UUID(0, 2), type = BaseItemKind.SERIES, name = "The Expanse", productionYear = 2015,
            overview = "x".repeat(300), runTimeTicks = 1)
        val rows = VoiceSearchRows.from(listOf(episode, series), { "img-${it.name}" })
        assertEquals(listOf("The Expanse", "The Expanse"), rows.map { it.title })
        assertEquals(BaseItemKind.SERIES.let { "00000000000000000000000000000002" }, rows[0].id)
        assertEquals(120, rows[0].subtitle?.length)
        assertNull(rows[0].durationMs)
        assertEquals("S1:E1  ·  Dulcinea", rows[1].subtitle)
        assertEquals(44 * 60_000L, rows[1].durationMs)
        assertEquals(VoiceSearchRows.COLUMNS.size, VoiceSearchRows.values(0, rows[0]).size)
    }

    @Test fun `spoiler-free mode keeps a hidden episode's still and synopsis out of system search`() {
        val episode = BaseItemDto(
            id = UUID(0, 7), type = BaseItemKind.EPISODE, seriesName = "Show", overview = "Everyone leaves.",
            imageTags = mapOf(ImageType.PRIMARY to "still"),
        )
        fun row(on: Boolean) = VoiceSearchRows.from(listOf(episode), { it.imageTags?.get(ImageType.PRIMARY) }, spoilers = SpoilerGuard(on)).single()
        assertEquals("still", row(on = false).image)
        assertEquals("Everyone leaves.", row(on = false).subtitle)
        assertEquals(null, row(on = true).image)
        assertEquals(SpoilerGuard.HIDDEN_OVERVIEW, row(on = true).subtitle)
    }
}
