package com.johnw.emberfin.player

import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.runCatchingCancellable
import com.johnw.emberfin.ui.Art
import com.johnw.emberfin.ui.ItemFormat
import com.johnw.emberfin.ui.SpoilerGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.serializer.toUUID

/** One episode in the player's Episodes panel. */
data class EpisodeCard(
    val id: String,
    val number: String,
    val title: String,
    val overview: String?,
    val runtime: String?,
    val progress: Float?,
    val played: Boolean,
    val art: Art?,
    val current: Boolean,
)

data class SeasonTab(val id: String, val name: String)

/** The Episodes panel: the series' seasons and the chosen season's episodes. */
data class EpisodesPanel(
    val seasons: List<SeasonTab> = emptyList(),
    val season: Int = 0,
    val episodes: List<EpisodeCard> = emptyList(),
    val loading: Boolean = true,
)

/**
 * The player's Episodes panel for the episode that's playing ([current]): its seasons, one
 * season's episodes at a time (kept until [forget]), and which one is open. [spoilers] hides the
 * still and synopsis of episodes not started yet; the one playing always shows.
 */
class EpisodesPanelController(
    private val library: LibraryRepository,
    private val session: ActiveSession,
    private val scope: CoroutineScope,
    private val spoilers: SpoilerGuard = SpoilerGuard(),
    private val current: () -> BaseItemDto?,
) {
    private val _panel = MutableStateFlow<EpisodesPanel?>(null)
    /** Non-null while the panel is open. */
    val panel: StateFlow<EpisodesPanel?> = _panel.asStateFlow()

    private val seasonEpisodes = mutableMapOf<String, List<BaseItemDto>>()

    fun open() {
        val item = current()?.takeIf { it.type == BaseItemKind.EPISODE } ?: return
        val seriesId = item.seriesId ?: return
        _panel.value = EpisodesPanel(loading = true)
        scope.launch {
            val seasons = runCatchingCancellable { library.seasons(session, seriesId) }.getOrDefault(emptyList())
            val tabs = seasons.map { SeasonTab(it.id.toString(), it.name ?: "Season ${it.indexNumber ?: ""}".trim()) }
            val selected = tabs.indexOfFirst { it.id == (item.seasonId ?: item.parentId)?.toString() }.coerceAtLeast(0)
            if (_panel.value == null) return@launch
            _panel.value = EpisodesPanel(seasons = tabs, season = selected, loading = true)
            loadSeason(selected)
        }
    }

    fun close() {
        _panel.value = null
    }

    fun showSeason(index: Int) {
        val panel = _panel.value ?: return
        if (index !in panel.seasons.indices || index == panel.season) return
        _panel.value = panel.copy(season = index, episodes = emptyList(), loading = true)
        loadSeason(index)
    }

    /** Drops the loaded seasons (watched state changes as episodes play). */
    fun forget() = seasonEpisodes.clear()

    private fun loadSeason(index: Int) {
        val item = current() ?: return
        val seriesId = item.seriesId ?: return
        val season = _panel.value?.seasons?.getOrNull(index) ?: run {
            _panel.update { it?.copy(loading = false) }
            return
        }
        scope.launch {
            val list = seasonEpisodes[season.id] ?: runCatchingCancellable { library.episodes(session, seriesId, season.id.toUUID()) }
                .onSuccess { seasonEpisodes[season.id] = it }
                .getOrDefault(emptyList())
            val panel = _panel.value ?: return@launch
            if (panel.season != index) return@launch
            _panel.value = panel.copy(episodes = list.map { it.toCard(item.id, if (it.id == item.id) SpoilerGuard() else spoilers) }, loading = false)
        }
    }

    private fun BaseItemDto.toCard(currentId: UUID, spoilers: SpoilerGuard) = EpisodeCard(
        id = id.toString(),
        number = indexNumber?.toString() ?: "",
        title = name.orEmpty(),
        overview = spoilers.overview(this),
        runtime = ItemFormat.remaining(this) ?: ItemFormat.runtime(runTimeTicks),
        progress = ItemFormat.progress(this),
        played = ItemFormat.played(this),
        art = spoilers.landscape(session.api, this),
        current = id == currentId,
    )
}
