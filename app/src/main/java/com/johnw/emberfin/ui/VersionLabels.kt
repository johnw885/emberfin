package com.johnw.emberfin.ui

import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStreamType
import kotlin.math.roundToInt

/** How a title's versions are named on the details page and in the player. Pure, so it's unit-tested. */
object VersionLabels {
    private const val GB = 1_073_741_824.0
    private const val SEPARATOR = " · "

    /**
     * One label per source: "4K · Dolby Vision · 58 GB". Versions with the same kind of picture also get
     * their name (a size alone doesn't tell which one is the director's cut), and a number if they
     * still read the same.
     */
    fun of(sources: List<MediaSourceInfo>): List<String> {
        val picture = sources.map(::picture)
        val named = sources.mapIndexed { i, source ->
            val name = source.name?.trim().orEmpty()
            val short = (picture[i] + listOfNotNull(source.size?.let(::size))).joinToString(SEPARATOR)
            when {
                short.isEmpty() -> name.ifEmpty { "Version" }
                name.isEmpty() || picture.count { it == picture[i] } == 1 -> short
                else -> short + SEPARATOR + name
            }
        }
        return named.mapIndexed { i, label ->
            if (named.count { it == label } == 1) label else label + SEPARATOR + (named.take(i).count { it == label } + 1)
        }
    }

    /** Resolution and HDR type, as far as they're known. */
    private fun picture(source: MediaSourceInfo): List<String> {
        val video = source.mediaStreams?.firstOrNull { it.type == MediaStreamType.VIDEO }
        return listOfNotNull(
            resolution(video?.width ?: 0, video?.height ?: 0),
            ItemFormat.videoRange(video),
        )
    }

    /** By width or height, whichever says more: films are often cropped to one of them. */
    internal fun resolution(width: Int, height: Int): String? = when {
        width <= 0 && height <= 0 -> null
        width >= 3200 || height >= 2000 -> "4K"
        width >= 2400 || height >= 1400 -> "1440p"
        width >= 1800 || height >= 1000 -> "1080p"
        width >= 1200 || height >= 700 -> "720p"
        else -> "SD"
    }

    internal fun size(bytes: Long): String? {
        val gb = bytes / GB
        return when {
            bytes <= 0 -> null
            gb >= 9.95 -> "${gb.roundToInt()} GB"
            gb >= 0.95 -> "%.1f GB".format(gb)
            else -> "${(gb * 1024).roundToInt().coerceAtLeast(1)} MB"
        }
    }
}
