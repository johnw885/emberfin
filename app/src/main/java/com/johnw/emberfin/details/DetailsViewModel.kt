package com.johnw.emberfin.details

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.SeriesPlayTarget
import com.johnw.emberfin.data.Thumbs
import com.johnw.emberfin.data.UserDataVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.johnw.emberfin.ui.ItemFormat
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.serializer.toUUID

data class DetailsState(
    /** The movie or series the page is about (for an episode, its series). */
    val title: BaseItemDto? = null,
    /** What Play/Resume plays: the movie, the episode that was opened, or the series' next episode. */
    val playTarget: BaseItemDto? = null,
    val seasons: List<BaseItemDto> = emptyList(),
    val seasonIndex: Int = 0,
    val episodes: List<BaseItemDto> = emptyList(),
    val similar: List<BaseItemDto> = emptyList(),
    val trailerId: String? = null,
    val inMyList: Boolean = false,
    val thumbs: Thumbs = Thumbs.None,
    /** The title is watched (a series: every episode). */
    val played: Boolean = false,
    /** What a collection or playlist holds. */
    val children: List<BaseItemDto> = emptyList(),
    val error: String? = null,
)

class DetailsViewModel(
    private val library: LibraryRepository,
    val session: ActiveSession,
    private val versions: UserDataVersion,
    private val itemId: String,
) : ViewModel() {
    private val _state = MutableStateFlow(DetailsState())
    val state: StateFlow<DetailsState> = _state.asStateFlow()
    private var episodesJob: Job? = null
    private var loadJob: Job? = null

    /** The user-data version on screen; the screen reloads when it's behind. */
    val loaded = UserDataVersion.Loaded()

    /** Key of the element focused last ("play", "ep:<id>", "sim:<id>", "cast:<id>"), restored on return. */
    var focusKey: String = "play"

    init { load() }

    /** Called on first load and whenever the user's data changed (back from the player: progress and Next Up). */
    fun load() {
        loadJob?.cancel()
        loaded.mark(versions.version.value)
        loadJob = viewModelScope.launch {
            try {
                val opened = library.item(session, itemId.toUUID())
                val title = if (opened.type == BaseItemKind.EPISODE || opened.type == BaseItemKind.SEASON) {
                    opened.seriesId?.let { library.item(session, it) } ?: opened
                } else opened
                val isSeries = title.type == BaseItemKind.SERIES
                if (title.type == BaseItemKind.BOX_SET || title.type == BaseItemKind.PLAYLIST) {
                    loadContainer(title)
                    return@launch
                }
                coroutineScope {
                    val similar = async { runCatching { library.similar(session, title.id) }.getOrDefault(emptyList()) }
                    val trailers = async { if ((title.localTrailerCount ?: 0) > 0) runCatching { library.localTrailers(session, title.id) }.getOrNull() else null }
                    // Seasons and the series' next episode in parallel (they don't depend on each other).
                    val seasonsLoad = async { if (isSeries) runCatching { library.seasons(session, title.id) }.getOrDefault(emptyList()) else emptyList() }
                    val target = when {
                        !isSeries -> title.takeUnless { it.type == BaseItemKind.SEASON }
                        opened.type == BaseItemKind.EPISODE && _state.value.playTarget == null -> opened
                        else -> seriesTarget(title.id)
                    }
                    val seasons = seasonsLoad.await()
                    val seasonIndex = pickSeasonIndex(
                        opened = opened,
                        target = target,
                        seasons = seasons,
                        previousIndex = _state.value.seasonIndex,
                        firstLoad = _state.value.seasons.isEmpty(),
                    )
                    _state.update {
                        it.copy(
                            title = title, seasons = seasons, seasonIndex = seasonIndex,
                            similar = similar.await(), trailerId = trailers.await()?.firstOrNull()?.id?.toString(),
                            inMyList = title.userData?.isFavorite == true, thumbs = Thumbs.of(title.userData), error = null,
                            played = ItemFormat.played(title),
                            playTarget = target ?: it.playTarget,
                        )
                    }
                    if (isSeries && seasons.isNotEmpty()) loadEpisodes(seasonIndex, pickTarget = target == null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = com.johnw.emberfin.home.loadError("this title", e)) }
            }
        }
    }

    /** A series' Play: the half-watched episode or Next Up, whichever was played more recently ([SeriesPlayTarget]). */
    private suspend fun seriesTarget(seriesId: org.jellyfin.sdk.model.UUID): BaseItemDto? = coroutineScope {
        val resumable = async { runCatching { library.resume(session, limit = 1, seriesId = seriesId).firstOrNull() }.getOrNull() }
        val nextUp = async { runCatching { library.nextUp(session, limit = 1, seriesId = seriesId, includeResumable = true).firstOrNull() }.getOrNull() }
        val lastFinished = async { runCatching { library.lastFinishedEpisode(session, seriesId) }.getOrNull() }
        SeriesPlayTarget.choose(resumable.await(), nextUp.await(), lastFinished.await())
    }

    /** A collection or playlist: its items, and Play starts the first one not watched yet. */
    private suspend fun loadContainer(title: BaseItemDto) {
        val children = library.children(session, title)
        val target = children.firstOrNull { it.userData?.played != true } ?: children.firstOrNull()
        _state.update {
            it.copy(
                title = title, children = children, playTarget = target,
                inMyList = title.userData?.isFavorite == true, thumbs = Thumbs.of(title.userData), error = null,
            )
        }
    }

    fun setThumbs(thumbs: Thumbs) {
        val title = _state.value.title ?: return
        val before = _state.value.thumbs
        _state.update { it.copy(thumbs = thumbs) }
        viewModelScope.launch {
            runCatching { library.setThumbs(session, title.id, thumbs) }
                .onSuccess { data -> _state.update { it.copy(thumbs = Thumbs.of(data)) }; versions.bumpFrom(loaded) }
                .onFailure { if (it !is CancellationException) _state.update { s -> s.copy(thumbs = before) } }
        }
    }

    fun selectSeason(index: Int) {
        if (index == _state.value.seasonIndex && _state.value.episodes.isNotEmpty()) return
        _state.update { it.copy(seasonIndex = index) }
        loadEpisodes(index, pickTarget = false)
    }

    private fun loadEpisodes(index: Int, pickTarget: Boolean) {
        val st = _state.value
        val series = st.title ?: return
        val season = st.seasons.getOrNull(index) ?: return
        episodesJob?.cancel()
        episodesJob = viewModelScope.launch {
            val eps = runCatching { library.episodes(session, series.id, season.id) }.getOrDefault(emptyList())
            _state.update { s ->
                if (s.seasonIndex != index) s
                else s.copy(episodes = eps, playTarget = if (pickTarget && s.playTarget == null) eps.firstOrNull() else s.playTarget)
            }
        }
    }

    /**
     * Marks the title watched or unwatched (a series: all its episodes, which the screen confirms
     * first), then reloads so the episode checks, Play/Resume and Next Up follow.
     */
    fun setPlayed(played: Boolean) {
        val title = _state.value.title ?: return
        val before = _state.value.played
        _state.update { it.copy(played = played) }
        viewModelScope.launch {
            runCatching { library.setPlayed(session, title.id, played) }
                .onSuccess { versions.bump(); load() }
                .onFailure { if (it !is CancellationException) _state.update { s -> s.copy(played = before) } }
        }
    }

    fun toggleMyList() {
        val title = _state.value.title ?: return
        val target = !_state.value.inMyList
        _state.update { it.copy(inMyList = target) }
        viewModelScope.launch {
            runCatching { library.setFavorite(session, title.id, target) }
                .onSuccess { v -> _state.update { it.copy(inMyList = v) }; versions.bumpFrom(loaded) }
                .onFailure { if (it !is CancellationException) _state.update { s -> s.copy(inMyList = !target) } }
        }
    }
}

/**
 * Which season tab Details should show: on first load of a Season tile, that season; otherwise
 * the play target's season; otherwise the first real season on first load or the current tab on
 * a reload.
 */
internal fun pickSeasonIndex(
    opened: BaseItemDto,
    target: BaseItemDto?,
    seasons: List<BaseItemDto>,
    previousIndex: Int,
    firstLoad: Boolean,
): Int {
    if (firstLoad && opened.type == BaseItemKind.SEASON) {
        seasons.indexOfFirst { it.id == opened.id }.takeIf { it >= 0 }?.let { return it }
    }
    target?.seasonId?.let { sid -> seasons.indexOfFirst { it.id == sid } }?.takeIf { it >= 0 }?.let { return it }
    return if (firstLoad) ItemFormat.defaultSeasonIndex(seasons)
    else previousIndex.coerceAtMost((seasons.size - 1).coerceAtLeast(0))
}

class PersonViewModel(private val library: LibraryRepository, val session: ActiveSession, personId: String) : ViewModel() {
    private val _person = MutableStateFlow<BaseItemDto?>(null)
    val person: StateFlow<BaseItemDto?> = _person.asStateFlow()
    private val _titles = MutableStateFlow<List<BaseItemDto>?>(null)
    val titles: StateFlow<List<BaseItemDto>?> = _titles.asStateFlow()
    var lastFocused = 0

    init {
        viewModelScope.launch {
            val id = personId.toUUID()
            _person.value = runCatching { library.item(session, id) }.getOrNull()
            _titles.value = runCatching { library.filmography(session, id) }.getOrDefault(emptyList())
        }
    }
}
