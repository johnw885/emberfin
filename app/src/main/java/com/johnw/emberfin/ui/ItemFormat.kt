package com.johnw.emberfin.ui

import com.johnw.emberfin.data.ImageRef
import com.johnw.emberfin.data.ImageUrls
import com.johnw.emberfin.playback.AudioTrackPolicy
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType

/** Turns SDK items into the strings and art the browse screens show. */
object ItemFormat {
    fun ImageRef?.art(): Art? = this?.let { Art(it.url, it.blurHash) }

    fun landscape(api: ApiClient, item: BaseItemDto, large: Boolean = false): Art? =
        ImageUrls.landscape(api, item, if (large) ImageUrls.Width.LANDSCAPE_LARGE else ImageUrls.Width.LANDSCAPE).art()
    fun poster(api: ApiClient, item: BaseItemDto): Art? = ImageUrls.poster(api, item).art()
    fun backdrop(api: ApiClient, item: BaseItemDto): Art? = ImageUrls.backdrop(api, item).art()
    fun logo(api: ApiClient, item: BaseItemDto): Art? = ImageUrls.logo(api, item).art()

    /** Tile caption: the series name for episodes and seasons, otherwise the item name. */
    fun title(item: BaseItemDto): String = when (item.type) {
        BaseItemKind.EPISODE, BaseItemKind.SEASON -> item.seriesName ?: item.name.orEmpty()
        else -> item.name.orEmpty()
    }

    /** "S2:E5 · Episode name" for episodes, or the season name when a season is shown under its series title. */
    fun subtitleLine(item: BaseItemDto): String? = when (item.type) {
        BaseItemKind.EPISODE -> episodeLine(item)
        BaseItemKind.SEASON -> item.name?.takeIf { it.isNotBlank() && it != item.seriesName }
        else -> null
    }

    /** "S2:E5 · Episode name" for episodes, null otherwise. */
    fun episodeLine(item: BaseItemDto): String? {
        if (item.type != BaseItemKind.EPISODE) return null
        return listOfNotNull(episodeCode(item), item.name).joinToString("  ·  ").ifEmpty { null }
    }

    /** "S2:E5" for an episode with both numbers, null otherwise. */
    fun episodeCode(item: BaseItemDto): String? {
        if (item.type != BaseItemKind.EPISODE) return null
        val s = item.parentIndexNumber ?: return null
        val e = item.indexNumber ?: return null
        return "S$s:E$e"
    }

    fun progress(item: BaseItemDto): Float? =
        item.userData?.playedPercentage?.takeIf { it > 0.5 && it < 99.5 }?.let { (it / 100).toFloat() }

    /**
     * Whether a tile gets the watched check. A movie or episode: the server's played flag. A
     * series or season: everything in it watched, i.e. the played flag or no unwatched episodes
     * left (and it holds some).
     */
    fun played(item: BaseItemDto): Boolean {
        val data = item.userData ?: return false
        if (data.played) return true
        if (!isEpisodeContainer(item)) return false
        val episodes = item.recursiveItemCount ?: item.childCount ?: 0
        return data.unplayedItemCount == 0 && episodes > 0
    }

    /**
     * The season a series page opens on when there's no next episode to point at: the first real
     * season, not "Specials" (season 0, which Jellyfin sorts first). Only specials: 0.
     */
    fun defaultSeasonIndex(seasons: List<BaseItemDto>): Int =
        seasons.indexOfFirst { it.indexNumber != 0 }.takeIf { it >= 0 } ?: 0

    /** Things that can be marked watched or unwatched by hand. */
    fun canMarkPlayed(item: BaseItemDto): Boolean = item.type in Markable

    /** Series and seasons: marking one marks every episode inside, so the app asks first. */
    fun isEpisodeContainer(item: BaseItemDto): Boolean =
        item.type == BaseItemKind.SERIES || item.type == BaseItemKind.SEASON

    fun markPlayedLabel(played: Boolean): String = if (played) "Mark as unwatched" else "Mark as watched"

    /** The confirmation for marking a whole series or season. */
    fun markAllQuestion(item: BaseItemDto, played: Boolean): String {
        val what = containerName(item)
        return "Mark every episode of $what as ${if (played) "unwatched" else "watched"}?"
    }

    private fun containerName(item: BaseItemDto): String =
        if (item.type == BaseItemKind.SEASON) listOfNotNull(item.seriesName, item.name).joinToString(" · ") else item.name.orEmpty()

    /** The kinds that can be deleted from the server. Never a collection, playlist or folder. */
    fun canDelete(item: BaseItemDto): Boolean = item.type in Deletable

    /** "Delete Yesterday (2019)?" */
    fun deleteQuestion(item: BaseItemDto): String {
        val what = when (item.type) {
            BaseItemKind.SERIES -> "the whole show ${item.name.orEmpty()}"
            BaseItemKind.SEASON -> containerName(item)
            BaseItemKind.EPISODE -> listOfNotNull(item.seriesName, episodeCode(item), item.name).joinToString(" · ")
            BaseItemKind.MOVIE -> item.name.orEmpty() + item.productionYear?.takeUnless { item.name.orEmpty().endsWith("($it)") }?.let { " ($it)" }.orEmpty()
            else -> item.name.orEmpty()
        }
        return "Delete $what?"
    }

    /** What the delete takes with it. [item] is the full item: its versions, sizes and episode count. */
    fun deleteMessage(item: BaseItemDto): String {
        val sources = item.mediaSources.orEmpty()
        // A movie's whole folder goes, so all its versions do.
        val versions = if (item.type == BaseItemKind.MOVIE) sources else sources.take(1)
        val size = fileSize(versions.sumOf { it.size ?: 0L })?.let { " ($it)" }.orEmpty()
        val episodes = if (isEpisodeContainer(item)) item.recursiveItemCount ?: 0 else 0
        val what = when {
            episodes == 1 -> "1 episode"
            episodes > 1 -> "all $episodes episodes"
            isEpisodeContainer(item) -> "every file in it"
            versions.size > 1 -> "all ${versions.size} versions$size"
            else -> "the files$size"
        }
        return "This removes $what from the server for good. It can't be undone."
    }

    /** Why the server won't delete [item]. */
    fun deleteRefused(item: BaseItemDto): String =
        if (item.type == BaseItemKind.SEASON && item.path == null) {
            "This season has no folder of its own on the server, so it can't be deleted by itself. Delete its episodes one by one, or the whole show."
        } else "The server doesn't allow this profile to delete it."

    private fun fileSize(bytes: Long): String? = when {
        bytes <= 0 -> null
        bytes >= 1_073_741_824L -> "%.1f GB".format(bytes / 1_073_741_824.0)
        else -> "${(bytes / 1_048_576L).coerceAtLeast(1)} MB"
    }

    private val Deletable = setOf(BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.SEASON, BaseItemKind.EPISODE, BaseItemKind.VIDEO)

    private val Markable = setOf(BaseItemKind.MOVIE, BaseItemKind.EPISODE, BaseItemKind.SERIES, BaseItemKind.SEASON, BaseItemKind.VIDEO)

    fun runtime(ticks: Long?): String? {
        val minutes = ((ticks ?: return null) / 600_000_000L).toInt()
        if (minutes <= 0) return null
        val h = minutes / 60
        val m = minutes % 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    /** Time left for something in progress: "23 min left", null when it isn't in progress. */
    fun remaining(item: BaseItemDto): String? {
        if (progress(item) == null) return null
        val total = item.runTimeTicks ?: return null
        val pos = item.userData?.playbackPositionTicks ?: return null
        return timeLeft(total - pos)
    }

    /**
     * Whole minutes left, rounded: "23 min left", "1 h 12 min left", "2 h left". Anything under
     * a minute (but not nothing) reads "1 min left".
     */
    fun timeLeft(ticks: Long): String? {
        if (ticks <= 0) return null
        val minutes = ((ticks + 300_000_000L) / 600_000_000L).coerceAtLeast(1)
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0L -> "$m min left"
            m == 0L -> "$h h left"
            else -> "$h h $m min left"
        }
    }

    /** A landscape tile's second line: [resumeLine] when in progress, else [episodeLine]. */
    fun tileLine(item: BaseItemDto): String? = resumeLine(item) ?: episodeLine(item)

    /**
     * The line under a resume tile's progress bar: "S2:E5 · 23 min left" for an episode,
     * "23 min left" otherwise. Null when the item isn't in progress.
     */
    fun resumeLine(item: BaseItemDto): String? {
        val left = remaining(item) ?: return null
        return listOfNotNull(episodeCode(item), left).joinToString("  ·  ")
    }

    /** "2019 · 2h 14m · ★ 7.4" (or "3 Seasons" for a series). The age rating is a badge: [ageRating]. */
    fun metaParts(item: BaseItemDto): List<String> = buildList {
        item.productionYear?.let { add(it.toString()) }
        when (item.type) {
            BaseItemKind.SERIES -> item.childCount?.takeIf { it > 0 }?.let { add(if (it == 1) "1 Season" else "$it Seasons") }
            else -> runtime(item.runTimeTicks)?.let { add(it) }
        }
        item.communityRating?.takeIf { it > 0f }?.let { add("★ %.1f".format(it)) }
    }

    /** The critic score as a whole percent (Rotten Tomatoes style), null when missing. */
    fun criticScore(item: BaseItemDto): Int? =
        item.criticRating?.takeIf { it > 0f && it <= 100f }?.let { kotlin.math.round(it).toInt() }

    /** The age rating ("PG-13", "TV-MA"), null when missing. */
    fun ageRating(item: BaseItemDto): String? = item.officialRating?.trim()?.takeIf { it.isNotEmpty() }

    /** "Dolby Vision", "HDR10+", "HDR10" or "HLG": what [video] plays as. Null for a normal picture. */
    fun videoRange(video: MediaStream?): String? = when (val range = video?.videoRangeType?.toString().orEmpty()) {
        "DOVI", "DOVIWithHDR10", "DOVIWithHLG", "DOVIWithSDR", "DOVIWithHDR10Plus" -> "Dolby Vision"
        "HDR10Plus" -> "HDR10+"
        "HDR10", "DOVIWithEL", "DOVIWithELHDR10Plus", "DOVIInvalid" -> "HDR10"
        "HLG" -> "HLG"
        else -> if (range.startsWith("DOVI")) "HDR10" else null
    }

    /**
     * Quality badges from the first media source: 4K/HD, Dolby Vision / HDR10+ / HDR10 / HLG,
     * Atmos, 5.1 and CC.
     */
    fun badges(item: BaseItemDto): List<String> {
        val streams = item.mediaSources?.firstOrNull()?.mediaStreams ?: item.mediaStreams ?: return emptyList()
        val video = streams.firstOrNull { it.type == MediaStreamType.VIDEO }
        val audio = streams.filter { it.type == MediaStreamType.AUDIO }
        return buildList {
            val w = video?.width ?: 0
            if (w >= 3200) add("4K") else if (w >= 1200) add("HD")
            videoRange(video)?.let { add(it) }
            val atmos = audio.any { a ->
                AudioTrackPolicy.isAtmos(a) || a.title?.contains("Atmos", ignoreCase = true) == true
            }
            if (atmos) add("Atmos")
            if (audio.any { (it.channels ?: 0) >= 6 }) add("5.1")
            if (streams.any { it.type == MediaStreamType.SUBTITLE }) add("CC")
        }
    }
}
