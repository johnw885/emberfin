package com.johnw.emberfin.watchnext

import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import java.time.ZoneId

/** One tile in Google TV's "Continue watching" row. */
data class WatchNextEntry(
    val itemId: String,
    /** true: partly watched (Continue Watching); false: the next episode (Next Up). */
    val continuing: Boolean,
    val isEpisode: Boolean,
    /** The series name for an episode, else the title. */
    val title: String,
    val episodeTitle: String?,
    val season: Int?,
    val episode: Int?,
    val durationMs: Long?,
    val positionMs: Long?,
    val engagedMs: Long,
    val image: String?,
)

/** A Watch Next row this app already published. */
data class PublishedProgram(val programId: Long, val itemId: String?, val browsable: Boolean)

data class WatchNextDiff(
    val inserts: List<WatchNextEntry>,
    val updates: List<Pair<Long, WatchNextEntry>>,
    val deletes: List<Long>,
)

/** What goes in Google TV's row and how to get there from what's published. Pure, so it's unit-tested. */
object WatchNextPlanner {
    const val LIMIT = 12
    private const val TICKS_PER_MS = 10_000L
    private val Playable = setOf(BaseItemKind.MOVIE, BaseItemKind.EPISODE, BaseItemKind.VIDEO)

    /**
     * Continue Watching first (most recently played first), then Next Up for series that aren't
     * already there, at most [limit] in all.
     */
    /** [zone]: the SDK hands dates over as local date-times in the device's zone. */
    fun entries(
        resume: List<BaseItemDto>, nextUp: List<BaseItemDto>, nowMs: Long, image: (BaseItemDto) -> String?,
        limit: Int = LIMIT, zone: ZoneId = ZoneId.systemDefault(),
    ): List<WatchNextEntry> {
        val continuing = resume.filter { it.type in Playable && (it.userData?.playbackPositionTicks ?: 0) > 0 && it.userData?.played != true }
        val seriesThere = continuing.mapNotNull { it.seriesId }.toSet()
        val ids = continuing.map { it.id }.toSet()
        val next = nextUp.filter { it.type == BaseItemKind.EPISODE && it.id !in ids && it.seriesId !in seriesThere && it.userData?.played != true }
        val out = continuing.map { entry(it, continuing = true, engagedMs = played(it, zone) ?: nowMs, image = image) } +
            next.mapIndexed { i, it ->
                // Next Up has no "last played" of its own: keep the server's order, behind recent plays.
                entry(it, continuing = false, engagedMs = played(it, zone) ?: (nowMs - NEXT_UP_AGE_MS - i * 1_000L), image = image)
            }
        return out.distinctBy { it.itemId }.take(limit)
    }

    private fun played(item: BaseItemDto, zone: ZoneId): Long? = item.userData?.lastPlayedDate?.atZone(zone)?.toInstant()?.toEpochMilli()

    private fun entry(item: BaseItemDto, continuing: Boolean, engagedMs: Long, image: (BaseItemDto) -> String?): WatchNextEntry {
        val episode = item.type == BaseItemKind.EPISODE
        return WatchNextEntry(
            itemId = item.id.toString().replace("-", ""),
            continuing = continuing,
            isEpisode = episode,
            title = if (episode) item.seriesName ?: item.name.orEmpty() else item.name.orEmpty(),
            episodeTitle = item.name.takeIf { episode },
            season = item.parentIndexNumber.takeIf { episode },
            episode = item.indexNumber.takeIf { episode },
            durationMs = item.runTimeTicks?.div(TICKS_PER_MS),
            positionMs = item.userData?.playbackPositionTicks?.div(TICKS_PER_MS)?.takeIf { continuing && it > 0 },
            engagedMs = engagedMs,
            image = image(item),
        )
    }

    /**
     * Inserts, updates and deletes that turn [published] into [wanted]. A tile the user removed
     * from Google TV's row (not browsable) is left alone while it's still wanted, as the TV
     * provider asks; anything not wanted (finished, another profile's) and duplicates go.
     */
    fun diff(published: List<PublishedProgram>, wanted: List<WatchNextEntry>): WatchNextDiff {
        val wantedIds = wanted.map { it.itemId }.toSet()
        val deletes = mutableListOf<Long>()
        val kept = mutableMapOf<String, PublishedProgram>()
        for (p in published) {
            val id = p.itemId
            if (id == null || id !in wantedIds || id in kept) deletes += p.programId else kept[id] = p
        }
        val inserts = wanted.filter { it.itemId !in kept }
        val updates = wanted.mapNotNull { e -> kept[e.itemId]?.takeIf { it.browsable }?.let { it.programId to e } }
        return WatchNextDiff(inserts, updates, deletes)
    }

    private const val NEXT_UP_AGE_MS = 7L * 24 * 60 * 60 * 1000
}
