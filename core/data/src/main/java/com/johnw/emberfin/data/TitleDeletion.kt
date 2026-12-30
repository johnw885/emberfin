package com.johnw.emberfin.data

import kotlinx.coroutines.delay
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.TimeoutException
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import java.io.InterruptedIOException

/** The server doesn't let this profile delete the title, so it wasn't asked to. */
class NotDeletableException : IllegalStateException("The server doesn't allow deleting this item")

/** One delete, without the client (so it's unit-tested). */
internal object TitleDeletion {
    const val CHECK_EVERY_MS = 3_000L
    const val CHECKS = 40

    /**
     * Runs [send] for [item]. The server answers once every file is gone, which for a big show can
     * take longer than the client waits: after a timeout, [find] is asked until the item is gone.
     */
    suspend fun run(item: BaseItemDto, send: suspend () -> Unit, find: suspend () -> Unit) {
        if (item.canDelete != true) throw NotDeletableException()
        try {
            send()
        } catch (e: InvalidStatusException) {
            if (e.status != 404) throw e
        } catch (e: Exception) {
            if (!e.isTimeout()) throw e
            repeat(CHECKS) {
                delay(CHECK_EVERY_MS)
                if (isGone(find)) return
            }
            throw e
        }
    }

    /** The items of a film's other versions: a media source has the id of the item it belongs to. */
    fun otherVersions(item: BaseItemDto): List<UUID> =
        if (item.type != BaseItemKind.MOVIE) emptyList()
        else item.mediaSources.orEmpty().mapNotNull { it.id?.toUUIDOrNull() }.distinct() - item.id

    private suspend fun isGone(find: suspend () -> Unit): Boolean = try {
        find()
        false
    } catch (e: InvalidStatusException) {
        e.status == 404
    } catch (e: Exception) {
        if (!e.isUnreachable()) throw e
        false
    }

    private fun Throwable.isTimeout(): Boolean =
        generateSequence(this) { it.cause }.any { it is TimeoutException || it is InterruptedIOException }
}

/** The list without a deleted title, and without the episodes and seasons that went with it. */
fun List<BaseItemDto>.without(id: UUID): List<BaseItemDto> = filterNot { it.goneWith(id) }

/** Whether deleting [id] deleted this item too. */
fun BaseItemDto.goneWith(id: UUID): Boolean = this.id == id || seriesId == id || seasonId == id
