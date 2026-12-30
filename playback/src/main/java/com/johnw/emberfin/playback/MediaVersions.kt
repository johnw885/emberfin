package com.johnw.emberfin.playback

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.serializer.toUUID

/** A title's versions (4K, 1080p, a director's cut...): Jellyfin's media sources. Pure, so it's unit-tested. */
object MediaVersions {
    /** After switching to a shorter version, playback starts at least this long before its end. */
    const val END_MARGIN_MS = 10_000L

    /** The versions to choose from; empty when there's only one. */
    fun choices(item: BaseItemDto): List<MediaSourceInfo> =
        item.mediaSources.orEmpty()
            .filter { it.id != null && it.type != MediaSourceType.PLACEHOLDER }
            .distinctBy { it.id }
            .takeIf { it.size > 1 }.orEmpty()

    /** [wanted] as the server spells it, or null (the usual version) when [item] doesn't have it (any more). */
    fun pick(item: BaseItemDto, wanted: String?): String? =
        wanted?.let { id -> item.mediaSources?.firstOrNull { sameId(it.id, id) }?.id }

    /** [item] with version [id] as its first source, the one everything that describes a title goes by. */
    fun asVersion(item: BaseItemDto, id: String?): BaseItemDto {
        val sources = item.mediaSources.orEmpty()
        val source = sources.firstOrNull { sameId(it.id, id) } ?: return item
        return item.copy(mediaSources = listOf(source) + (sources - source), runTimeTicks = source.runTimeTicks ?: item.runTimeTicks)
    }

    /** Jellyfin writes the same id with and without dashes. */
    fun sameId(a: String?, b: String?): Boolean =
        a != null && b != null && a.replace("-", "").equals(b.replace("-", ""), ignoreCase = true)

    /**
     * The item that holds a version's own chapters and media segments: each version is an item of
     * its own, whose id is the media source's. Null when that can't be told, so that another
     * version's aren't shown.
     */
    fun itemId(item: BaseItemDto, mediaSourceId: String?): UUID? {
        if (mediaSourceId == null) return item.id
        return runCatching { mediaSourceId.toUUID() }.getOrNull() ?: item.id.takeIf { choices(item).isEmpty() }
    }

    /** Where to go on in a version of [runTimeTicks]: the same position, unless that version is over by then. */
    fun startIn(positionMs: Long, runTimeTicks: Long?): Long {
        val lengthMs = (runTimeTicks ?: 0L) / PlaybackNegotiator.TICKS_PER_MS
        val position = positionMs.coerceAtLeast(0)
        return if (lengthMs <= 0) position else position.coerceAtMost((lengthMs - END_MARGIN_MS).coerceAtLeast(0))
    }
}

/** The quality picked in the player, for as long as it's open. Pure, so it's unit-tested. */
object SessionQuality {
    /** The cap to ask the server for: [picked], or the TV's setting when nothing is picked. */
    fun maxBitrate(picked: Int?, settings: PlaybackSettings): Int = picked ?: settings.maxStreamingBitrate

    /** [bitrate] when it's one of the choices, else null (the TV's setting). */
    fun clean(bitrate: Int?): Int? = bitrate?.takeIf { it in PlaybackSettings.BITRATE_OPTIONS }

    /** Whether [maxBitrate] changes anything for the stream that's playing: an original file under the cap stays as it is. */
    fun needsNewStream(plan: StreamPlan, maxBitrate: Int): Boolean =
        plan.isTranscoding || plan.sourceBitrate == null || plan.sourceBitrate > maxBitrate
}
