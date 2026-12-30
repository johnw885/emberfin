package com.johnw.emberfin.search

import android.app.SearchManager
import com.johnw.emberfin.ui.ItemFormat
import com.johnw.emberfin.ui.SpoilerGuard
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind

/** Something another app asked Emberfin to open: a title's page or a search. */
sealed interface DeepLink {
    data class Details(val itemId: String) : DeepLink
    data class Search(val query: String) : DeepLink
    /** Resume playback (Google TV's "Continue watching" row). */
    data class Play(val itemId: String) : DeepLink
}

/** Reads Google TV's search intents. Pure (strings in), so it's unit-tested. */
object DeepLinks {
    const val SCHEME = "emberfin"
    const val ITEM_HOST = "item"
    const val PLAY_HOST = "play"
    /** Assistant's "search for X on <app>"; just an action string, no Play Services library. */
    const val ASSISTANT_SEARCH = "com.google.android.gms.actions.SEARCH_ACTION"
    private val ItemId = Regex("^[0-9a-fA-F]{32}$|^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$")

    fun itemUri(itemId: String) = "$SCHEME://$ITEM_HOST/$itemId"
    fun playUri(itemId: String) = "$SCHEME://$PLAY_HOST/$itemId"

    fun parse(action: String?, data: String?, query: String?): DeepLink? = when (action) {
        "android.intent.action.VIEW" -> data?.let(::parseItem)
        "android.intent.action.SEARCH", ASSISTANT_SEARCH -> query?.trim()?.takeIf { it.isNotEmpty() }?.let { DeepLink.Search(it.take(SearchKeyboard.MAX_LENGTH)) }
        else -> null
    }

    private fun parseItem(data: String): DeepLink? {
        val host = listOf(ITEM_HOST, PLAY_HOST).firstOrNull { data.startsWith("$SCHEME://$it/", ignoreCase = true) } ?: return null
        val id = data.substring("$SCHEME://$host/".length).substringBefore('?').trimEnd('/')
        if (!ItemId.matches(id)) return null
        return if (host == PLAY_HOST) DeepLink.Play(id) else DeepLink.Details(id)
    }
}

/** One row of the system search's results. */
data class SuggestRow(
    val id: String,
    val title: String,
    val subtitle: String?,
    val image: String?,
    val year: Int?,
    val durationMs: Long?,
)

object VoiceSearchRows {
    /** The cursor's columns, in [values] order. */
    val COLUMNS = arrayOf(
        "_id",
        SearchManager.SUGGEST_COLUMN_TEXT_1,
        SearchManager.SUGGEST_COLUMN_TEXT_2,
        SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE,
        SearchManager.SUGGEST_COLUMN_CONTENT_TYPE,
        SearchManager.SUGGEST_COLUMN_IS_LIVE,
        SearchManager.SUGGEST_COLUMN_PRODUCTION_YEAR,
        SearchManager.SUGGEST_COLUMN_DURATION,
        SearchManager.SUGGEST_COLUMN_INTENT_DATA_ID,
    )

    /**
     * Movies and series first (what a voice search usually means), then episodes and videos.
     * [spoilers]: the profile's; a hidden episode comes without its own picture and synopsis.
     */
    fun from(items: List<BaseItemDto>, image: (BaseItemDto) -> String?, limit: Int = 20, spoilers: SpoilerGuard = SpoilerGuard()): List<SuggestRow> =
        items.sortedBy { if (it.type == BaseItemKind.MOVIE || it.type == BaseItemKind.SERIES) 0 else 1 }
            .take(limit)
            .map { item ->
                SuggestRow(
                    id = item.id.toString().replace("-", ""),
                    title = ItemFormat.title(item),
                    subtitle = ItemFormat.episodeLine(item) ?: spoilers.overview(item)?.take(120),
                    image = image(spoilers.forLauncher(item)),
                    year = item.productionYear,
                    durationMs = item.runTimeTicks?.div(10_000)?.takeIf { item.type != BaseItemKind.SERIES },
                )
            }

    fun values(index: Int, row: SuggestRow): Array<Any?> = arrayOf(
        index, row.title, row.subtitle, row.image, "video/mp4", 0, row.year, row.durationMs, row.id,
    )
}
