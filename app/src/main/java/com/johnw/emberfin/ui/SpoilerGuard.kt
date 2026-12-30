package com.johnw.emberfin.ui

import androidx.compose.runtime.compositionLocalOf
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType

/**
 * Spoiler-free mode ([on]: the profile's setting, see AppSettings.spoilerFree). An episode's own
 * picture and synopsis stay hidden until it's started or watched; its title, number and the
 * series' art always show. Everything that draws an episode's art or synopsis asks this one:
 * composables through [LocalSpoilerGuard], other code with one of its own. Unit-tested.
 */
data class SpoilerGuard(val on: Boolean = false) {
    /** Whether [item] is an episode to keep hidden: neither watched nor somewhere in the middle. */
    fun hides(item: BaseItemDto): Boolean {
        if (!on || item.type != BaseItemKind.EPISODE) return false
        val data = item.userData ?: return true
        return !data.played && data.playbackPositionTicks <= 0L
    }

    /** [item]'s synopsis, or [HIDDEN_OVERVIEW] in its place. Null when it has none. */
    fun overview(item: BaseItemDto): String? = item.overview?.let { if (hides(item)) HIDDEN_OVERVIEW else it }

    /** 16:9 tile art; a hidden episode's still is only its blur. */
    fun landscape(api: ApiClient, item: BaseItemDto): Art? = blurOwn(item) { ItemFormat.landscape(api, it) }

    /** Poster art (an episode's is its series' poster, or its own still when the series has none). */
    fun poster(api: ApiClient, item: BaseItemDto): Art? = blurOwn(item) { ItemFormat.poster(api, it) }

    /** Full-screen art; a hidden episode gets its series' backdrop, else the blur of its own. */
    fun backdrop(api: ApiClient, item: BaseItemDto): Art? = pickBackdrop(item) { ItemFormat.backdrop(api, it) }

    /** [item] for places that can't blur (Google TV's rows and search): a hidden episode without its own pictures. */
    fun forLauncher(item: BaseItemDto): BaseItemDto = if (hides(item)) withoutOwnPictures(item) else item

    internal fun blurOwn(item: BaseItemDto, art: (BaseItemDto) -> Art?): Art? {
        val shown = art(item)
        // The series' picture isn't a spoiler, so only the episode's own is blurred.
        if (shown == null || !hides(item) || shown == art(withoutOwnPictures(item))) return shown
        return Art(url = null, blurHash = shown.blurHash)
    }

    internal fun pickBackdrop(item: BaseItemDto, art: (BaseItemDto) -> Art?): Art? =
        if (!hides(item)) art(item)
        else art(withoutOwnPictures(item)) ?: art(item)?.let { Art(url = null, blurHash = it.blurHash) }

    companion object {
        const val HIDDEN_OVERVIEW = "Synopsis hidden until you start this episode."

        private fun withoutOwnPictures(item: BaseItemDto): BaseItemDto = item.copy(
            imageTags = item.imageTags?.minus(setOf(ImageType.PRIMARY, ImageType.THUMB)),
            backdropImageTags = null,
        )
    }
}

/** The active profile's spoiler-free mode (provided by EmberfinNavHost; off without a profile). */
val LocalSpoilerGuard = compositionLocalOf { SpoilerGuard() }
