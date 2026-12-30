package com.johnw.emberfin.data

import kotlinx.coroutines.runBlocking
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.TimeoutException
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TitleDeletionTest {
    private fun uuid(n: Long) = UUID(0, n)
    private fun item(canDelete: Boolean?) = BaseItemDto(id = uuid(1), type = BaseItemKind.MOVIE, canDelete = canDelete)

    @Test fun `nothing is sent unless the server allows it`() {
        var sent = 0
        listOf(false, null).forEach { allowed ->
            assertThrows(NotDeletableException::class.java) {
                runBlocking { TitleDeletion.run(item(allowed), send = { sent++ }, find = {}) }
            }
        }
        assertEquals(0, sent)
    }

    @Test fun `already gone counts as deleted`() = runBlocking {
        TitleDeletion.run(item(true), send = { throw InvalidStatusException(404) }, find = {})
    }

    @Test fun `a refusal or server error is reported and not retried`() {
        var looked = 0
        listOf(401, 500).forEach { status ->
            assertThrows(InvalidStatusException::class.java) {
                runBlocking { TitleDeletion.run(item(true), send = { throw InvalidStatusException(status) }, find = { looked++ }) }
            }
        }
        assertEquals(0, looked)
    }

    @Test fun `after a timeout it waits until the item is gone`() = runBlocking {
        var looked = 0
        TitleDeletion.run(
            item(true),
            send = { throw TimeoutException("slow", null) },
            find = { if (++looked == 2) throw InvalidStatusException(404) },
        )
        assertEquals(2, looked)
    }

    @Test fun `a film's other versions go too, an episode's don't`() {
        val sources = listOf(uuid(1), uuid(2)).map { id ->
            MediaSourceInfo(
                id = id.toString().replace("-", ""), protocol = MediaProtocol.FILE, type = MediaSourceType.DEFAULT, isRemote = false,
                readAtNativeFramerate = false, ignoreDts = false, ignoreIndex = false, genPtsInput = false,
                supportsTranscoding = true, supportsDirectStream = true, supportsDirectPlay = true, isInfiniteStream = false,
                requiresOpening = false, requiresClosing = false, requiresLooping = false, supportsProbing = true,
                transcodingSubProtocol = MediaStreamProtocol.HLS, hasSegments = false,
            )
        }
        assertEquals(listOf(uuid(2)), TitleDeletion.otherVersions(item(true).copy(mediaSources = sources)))
        assertEquals(emptyList<UUID>(), TitleDeletion.otherVersions(item(true).copy(type = BaseItemKind.EPISODE, mediaSources = sources)))
        assertEquals(emptyList<UUID>(), TitleDeletion.otherVersions(item(true)))
    }

    @Test fun `a deleted show takes its seasons and episodes along`() {
        val show = uuid(1)
        val season = uuid(2)
        val items = listOf(
            BaseItemDto(id = show, type = BaseItemKind.SERIES),
            BaseItemDto(id = season, type = BaseItemKind.SEASON, seriesId = show),
            BaseItemDto(id = uuid(3), type = BaseItemKind.EPISODE, seriesId = show, seasonId = season),
            BaseItemDto(id = uuid(4), type = BaseItemKind.EPISODE, seriesId = show, seasonId = uuid(9)),
            BaseItemDto(id = uuid(5), type = BaseItemKind.MOVIE),
        )
        assertEquals(listOf(uuid(5)), items.without(show).map { it.id })
        assertEquals(listOf(show, uuid(4), uuid(5)), items.without(season).map { it.id })
        assertEquals(4, items.without(uuid(3)).size)
    }
}
