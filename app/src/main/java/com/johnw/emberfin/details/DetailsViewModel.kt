package com.johnw.emberfin.details

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.johnw.emberfin.browse.EchoSuppressor
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.SeriesPlayTarget
import com.johnw.emberfin.data.Thumbs
import com.johnw.emberfin.data.UserDataVersion
import com.johnw.emberfin.data.goneWith
import com.johnw.emberfin.data.runCatchingCancellable
import com.johnw.emberfin.data.without
import com.johnw.emberfin.playback.MediaVersions
import com.johnw.emberfin.shell.isContainerKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.random.Random
import com.johnw.emberfin.ui.ItemFormat
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.serializer.toUUID

/** Version [sourceId] picked for the title [itemId]. */
data class VersionPick(val itemId: UUID, val sourceId: String)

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
    /** Playable item IDs for a playlist (used for PlayerRoute.queue). */
    val playQueue: List<String> = emptyList(),
    val error: String? = null,
    /** The version last picked, for as long as its title is the [playTarget] (see [pickedVersion]). */
    val versionPick: VersionPick? = null,
    /** The page's own title was deleted: the screen closes. */
    val deleted: Boolean = false,
    /** The element to focus now, because the focused tile was deleted (see [DetailsViewModel.focusKey]). */
    val refocus: String? = null,
) {
    /** The page after [id] was deleted, until the reload. The tab stays on its season, or on the one that took its place. */
    fun without(id: UUID): DetailsState {
        if (title?.goneWith(id) == true) return copy(deleted = true)
        val left = seasons.without(id)
        val season = seasons.getOrNull(seasonIndex)?.id
        val index = left.indexOfFirst { it.id == season }.takeIf { it >= 0 } ?: seasonIndex.coerceAtMost(left.lastIndex.coerceAtLeast(0))
        return copy(
            playTarget = playTarget?.takeUnless { it.goneWith(id) },
            seasons = left, seasonIndex = index, episodes = episodes.without(id),
            similar = similar.without(id), children = children.without(id), playQueue = playQueue - id.toString(),
        )
    }

    /** The versions of [playTarget] to choose from; empty when there's only one. */
    val versions: List<MediaSourceInfo> get() = playTarget?.let(MediaVersions::choices).orEmpty()

    /** The media source id Play should ask for; null = the usual version. */
    val pickedVersion: String? get() = versionPick?.let { pick ->
        playTarget?.takeIf { it.id == pick.itemId }?.let { MediaVersions.pick(it, pick.sourceId) }
    }

    /** [playTarget] as the picked version: badges, file details and length are that one's. */
    val playable: BaseItemDto? get() = playTarget?.let { MediaVersions.asVersion(it, pickedVersion) }

    /** Whether Shuffle has something to mix: a series with a regular season, or a list of two or more playable titles. */
    val canShuffle: Boolean get() = when (title?.type) {
        BaseItemKind.SERIES -> seasons.any { it.indexNumber != 0 }
        BaseItemKind.BOX_SET, BaseItemKind.PLAYLIST -> ContainerPlayback.playable(children).size > 1
        else -> false
    }
}

/** [DetailsViewModel.focusKey] of the tiles that can be deleted. */
internal object DetailsKeys {
    fun episode(item: BaseItemDto) = "ep:${item.id}"
    fun child(item: BaseItemDto, index: Int) = "child:${item.playlistItemId ?: "${item.id}-$index"}"
    fun similar(item: BaseItemDto) = "sim:${item.id}"

    private fun rows(s: DetailsState): List<List<Pair<BaseItemDto, String>>> = listOf(
        s.episodes.map { it to episode(it) },
        s.children.mapIndexed { i, it -> it to child(it, i) },
        s.similar.map { it to similar(it) },
    )

    /** Where the focus goes when the tile [focused] was deleted with [id]: the one in its place, or Play. Null when it's still there. */
    fun afterDelete(before: DetailsState, after: DetailsState, focused: String, id: UUID): String? {
        rows(before).zip(rows(after)).forEach { (old, new) ->
            val at = old.indexOfFirst { it.second == focused }
            if (at >= 0 && old[at].first.goneWith(id)) return new.getOrNull(at.coerceAtMost(new.lastIndex))?.second ?: "play"
        }
        return null
    }
}

internal object ContainerPlayback {
    fun playlistQueue(titleType: BaseItemKind, children: List<BaseItemDto>): List<String> =
        if (titleType == BaseItemKind.PLAYLIST) playable(children)
        else emptyList()

    /** The ids of what can be played directly, in order (a series or season in the list can't). */
    fun playable(children: List<BaseItemDto>): List<String> =
        children.filterNot { isContainerKind(it.type) }.map { it.id.toString() }

    /** Everything playable, each title once, in random order. */
    fun shuffleQueue(children: List<BaseItemDto>, random: Random = Random.Default): List<String> =
        playable(children).distinct().shuffled(random)

    fun pickTarget(children: List<BaseItemDto>): BaseItemDto? =
        children.firstOrNull { it.userData?.played != true } ?: children.firstOrNull()
}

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

    /** An episode's page: that episode stays on Play until something of the series was watched (see [reloadTarget]). */
    private var stayOnOpened = true
    private var openedPlayed: Boolean? = null
    /** The item the page is about; its show once the episode or season it was opened on is deleted. */
    private var openedId = itemId.toUUID()
    /** After a delete, a new play target doesn't move the season tab under the viewer. */
    private var keepTab = false
    private var seriesNext: BaseItemDto? = null

    /** Key of the element focused last ("play", "ep:<id>", "sim:<id>", "cast:<id>"), restored on return. */
    var focusKey: String = "play"

    init {
        load()
        viewModelScope.launch { library.deletions.collect(::onDeleted) }
    }

    /** The screen reloads after this (see ItemMenuHost), or when it's back on screen. */
    private fun onDeleted(id: UUID) {
        val before = _state.value
        val after = before.without(id)
        keepTab = true
        // The reload may have started before this event arrived: it starts over instead of being lost.
        val reloading = loadJob?.isActive == true
        loadJob?.cancel()
        episodesJob?.cancel()
        _state.value = after.copy(refocus = DetailsKeys.afterDelete(before, after, focusKey, id))
        if (reloading && !after.deleted) load()
    }

    fun refocused() = _state.update { it.copy(refocus = null) }

    /** Called on first load and whenever the user's data changed (back from the player: progress and Next Up). */
    fun load() {
        loadJob?.cancel()
        loaded.mark(versions.version.value)
        loadJob = viewModelScope.launch {
            try {
                val opened = openedItem()
                val title = if (opened.type == BaseItemKind.EPISODE || opened.type == BaseItemKind.SEASON) {
                    opened.seriesId?.let { library.item(session, it) } ?: opened
                } else opened
                val isSeries = title.type == BaseItemKind.SERIES
                if (title.type == BaseItemKind.BOX_SET || title.type == BaseItemKind.PLAYLIST) {
                    loadContainer(title)
                    return@launch
                }
                coroutineScope {
                    val similar = async { runCatchingCancellable { library.similar(session, title.id) }.getOrDefault(emptyList()) }
                    val trailers = async { if ((title.localTrailerCount ?: 0) > 0) runCatchingCancellable { library.localTrailers(session, title.id) }.getOrNull() else null }
                    // Seasons and the series' next episode in parallel (they don't depend on each other).
                    val seasonsLoad = async { if (isSeries) runCatchingCancellable { library.seasons(session, title.id) }.getOrDefault(emptyList()) else emptyList() }
                    val target = when {
                        !isSeries -> title.takeUnless { it.type == BaseItemKind.SEASON }
                        opened.type == BaseItemKind.EPISODE && _state.value.title == null -> opened
                        else -> reloadTarget(opened, title.id)
                    }
                    val seasons = seasonsLoad.await()
                    val before = _state.value
                    val seasonIndex = pickSeasonIndex(
                        opened = opened,
                        target = target,
                        seasons = seasons,
                        previousIndex = before.seasonIndex,
                        firstLoad = before.seasons.isEmpty(),
                        previousTarget = if (keepTab) target else before.playTarget,
                    )
                    keepTab = false
                    _state.update {
                        it.copy(
                            title = title, seasons = seasons, seasonIndex = seasonIndex,
                            similar = similar.await(), trailerId = trailers.await()?.firstOrNull()?.id?.toString(),
                            inMyList = title.userData?.isFavorite == true, thumbs = Thumbs.of(title.userData), error = null,
                            played = ItemFormat.played(title),
                            playTarget = target?.let { t -> withKnownVersions(t, it.playTarget) } ?: it.playTarget,
                        )
                    }
                    if (isSeries && seasons.isNotEmpty()) loadEpisodes(seasonIndex, pickTarget = target == null)
                    launch { loadVersions() }
                    // For the next reload; the page is up already.
                    if (isSeries && opened.type == BaseItemKind.EPISODE && openedPlayed == null) {
                        seriesNext = seriesTarget(title.id)
                        openedPlayed = ItemFormat.played(opened)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = com.johnw.emberfin.home.loadError("this title", e)) }
            }
        }
    }

    /** The item the page was opened on. Deleted since then (an episode of a show that's still there): the show itself. */
    private suspend fun openedItem(): BaseItemDto = try {
        library.item(session, openedId)
    } catch (e: InvalidStatusException) {
        val title = _state.value.title?.takeIf { e.status == 404 && it.id != openedId } ?: throw e
        openedId = title.id
        library.item(session, openedId)
    }

    /**
     * Play's target after a reload: the series' next episode. An episode's own page only moves on
     * to it once that changed or the episode was watched; a tile added to My List isn't a reason to.
     */
    private suspend fun reloadTarget(opened: BaseItemDto, seriesId: org.jellyfin.sdk.model.UUID): BaseItemDto? {
        val upcoming = seriesTarget(seriesId)
        if (opened.type != BaseItemKind.EPISODE || !stayOnOpened) return upcoming
        val played = openedPlayed
        val unchanged = played != null && played == ItemFormat.played(opened) && sameProgress(upcoming, seriesNext)
        if (!unchanged) stayOnOpened = false
        return if (unchanged) opened else upcoming
    }

    /** A series' Play: the half-watched episode or Next Up, whichever was played more recently ([SeriesPlayTarget]). */
    private suspend fun seriesTarget(seriesId: org.jellyfin.sdk.model.UUID): BaseItemDto? = coroutineScope {
        val resumable = async { runCatchingCancellable { library.resume(session, limit = 1, seriesId = seriesId).firstOrNull() }.getOrNull() }
        val nextUp = async { runCatchingCancellable { library.nextUp(session, limit = 1, seriesId = seriesId, includeResumable = true).firstOrNull() }.getOrNull() }
        val lastFinished = async { runCatchingCancellable { library.lastFinishedEpisode(session, seriesId) }.getOrNull() }
        SeriesPlayTarget.choose(resumable.await(), nextUp.await(), lastFinished.await())
    }

    /** A collection or playlist: its items, and Play starts the first one not watched yet. */
    private suspend fun loadContainer(title: BaseItemDto) {
        val children = library.children(session, title)
        val picked = ContainerPlayback.pickTarget(children)
        val resolvedTarget = if (picked?.type == BaseItemKind.SERIES) {
            seriesTarget(picked.id) ?: picked
        } else {
            picked
        }
        val playQueue = ContainerPlayback.playlistQueue(title.type, children)
        _state.update {
            it.copy(
                title = title, children = children, playTarget = resolvedTarget?.let { t -> withKnownVersions(t, it.playTarget) }, playQueue = playQueue,
                inMyList = title.userData?.isFavorite == true, thumbs = Thumbs.of(title.userData), error = null,
            )
        }
        loadVersions()
    }

    /**
     * Lists (Next Up, a collection's items) don't say which versions a title has, so they're looked up
     * once the page is there. A title with only one changes nothing.
     */
    private suspend fun loadVersions() {
        val target = _state.value.playTarget?.takeIf { it.mediaSources == null && !isContainerKind(it.type) } ?: return
        val full = runCatchingCancellable { library.item(session, target.id) }.getOrNull() ?: return
        if (MediaVersions.choices(full).isEmpty()) return
        _state.update { if (it.playTarget?.id == full.id) it.copy(playTarget = full) else it }
    }

    /** Play and Resume use this version (an id from [DetailsState.versions]) of the current target. */
    fun pickVersion(sourceId: String) =
        _state.update { it.copy(versionPick = it.playTarget?.let { target -> VersionPick(target.id, sourceId) }) }

    /** What Shuffle plays, in order: a series' episodes, or a collection's or playlist's titles. Empty when they can't load. */
    suspend fun shuffleQueue(): List<String> {
        val st = _state.value
        val title = st.title ?: return emptyList()
        if (title.type != BaseItemKind.SERIES) return ContainerPlayback.shuffleQueue(st.children)
        return runCatchingCancellable { library.shuffledEpisodes(session, title.id) }.getOrDefault(emptyList()).map { it.id.toString() }
    }

    fun setThumbs(thumbs: Thumbs) {
        val title = _state.value.title ?: return
        val before = _state.value.thumbs
        _state.update { it.copy(thumbs = thumbs) }
        viewModelScope.launch {
            runCatchingCancellable { library.setThumbs(session, title.id, thumbs) }
                .onSuccess { data ->
                    _state.update { it.copy(thumbs = Thumbs.of(data)) }
                    versions.bumpFrom(loaded)
                    EchoSuppressor.recordLocal(versions.version.value)
                }
                .onFailure { _state.update { s -> s.copy(thumbs = before) } }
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
            val eps = runCatchingCancellable { library.episodes(session, series.id, season.id) }.getOrDefault(emptyList())
            _state.update { s ->
                if (s.seasonIndex != index) s
                else s.copy(episodes = eps, playTarget = if (pickTarget && s.playTarget == null) eps.firstOrNull() else s.playTarget)
            }
            if (pickTarget) loadVersions()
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
            runCatchingCancellable { library.setPlayed(session, title.id, played) }
                .onSuccess {
                    versions.bumpFrom(loaded)
                    EchoSuppressor.recordLocal(versions.version.value)
                    load()
                }
                .onFailure { _state.update { s -> s.copy(played = before) } }
        }
    }

    fun toggleMyList() {
        val title = _state.value.title ?: return
        val target = !_state.value.inMyList
        _state.update { it.copy(inMyList = target) }
        viewModelScope.launch {
            runCatchingCancellable { library.setFavorite(session, title.id, target) }
                .onSuccess { v ->
                    _state.update { it.copy(inMyList = v) }
                    versions.bumpFrom(loaded)
                    EchoSuppressor.recordLocal(versions.version.value)
                }
                .onFailure { _state.update { s -> s.copy(inMyList = !target) } }
        }
    }
}

/** [target] with the versions already looked up for [before], when it's the same title: a reload mustn't drop the button. */
internal fun withKnownVersions(target: BaseItemDto, before: BaseItemDto?): BaseItemDto =
    if (target.mediaSources == null && before?.id == target.id) target.copy(mediaSources = before.mediaSources) else target

/** The same episode at the same point: nothing was watched in between. */
internal fun sameProgress(a: BaseItemDto?, b: BaseItemDto?): Boolean =
    a?.id == b?.id && (a?.userData?.playbackPositionTicks ?: 0) == (b?.userData?.playbackPositionTicks ?: 0)

/**
 * Which season tab Details should show: on first load of a Season tile, that season; otherwise
 * the play target's season; otherwise the first real season. A reload keeps the tab the viewer is
 * on, unless the play target moved to another season (they watched on).
 */
internal fun pickSeasonIndex(
    opened: BaseItemDto,
    target: BaseItemDto?,
    seasons: List<BaseItemDto>,
    previousIndex: Int,
    firstLoad: Boolean,
    previousTarget: BaseItemDto? = null,
): Int {
    if (firstLoad && opened.type == BaseItemKind.SEASON) {
        seasons.indexOfFirst { it.id == opened.id }.takeIf { it >= 0 }?.let { return it }
    }
    val moved = firstLoad || target?.seasonId != previousTarget?.seasonId
    target?.seasonId?.takeIf { moved }?.let { sid -> seasons.indexOfFirst { it.id == sid } }?.takeIf { it >= 0 }?.let { return it }
    return if (firstLoad) ItemFormat.defaultSeasonIndex(seasons)
    else previousIndex.coerceAtMost((seasons.size - 1).coerceAtLeast(0))
}

class PersonViewModel(private val library: LibraryRepository, val session: ActiveSession, private val personId: String) : ViewModel() {
    private val _person = MutableStateFlow<BaseItemDto?>(null)
    val person: StateFlow<BaseItemDto?> = _person.asStateFlow()
    private val _titles = MutableStateFlow<List<BaseItemDto>?>(null)
    val titles: StateFlow<List<BaseItemDto>?> = _titles.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    /** Why the page couldn't load; null while it's fine. */
    val error: StateFlow<String?> = _error.asStateFlow()
    var lastFocused = 0

    init {
        load()
        viewModelScope.launch { library.deletions.collect { id -> _titles.update { it?.without(id) } } }
    }

    fun load() {
        _error.value = null
        viewModelScope.launch {
            val id = personId.toUUID()
            runCatchingCancellable {
                if (_person.value == null) _person.value = library.item(session, id)
                _titles.value = library.filmography(session, id)
            }.onFailure { _error.value = com.johnw.emberfin.home.loadError("this person", it as? Exception ?: Exception(it)) }
        }
    }
}
