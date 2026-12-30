package com.johnw.emberfin.data

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.genreApi
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.movieApi
import org.jellyfin.sdk.api.client.extensions.personApi
import org.jellyfin.sdk.api.client.extensions.playlistApi
import org.jellyfin.sdk.api.client.extensions.showApi
import org.jellyfin.sdk.api.client.extensions.userDataApi
import org.jellyfin.sdk.api.client.extensions.userViewApi
import org.jellyfin.sdk.api.client.extensions.videoApi
import org.jellyfin.sdk.model.api.RecommendationDto
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.ItemFilter
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.LocationType
import org.jellyfin.sdk.model.api.MediaType
import org.jellyfin.sdk.model.api.SortOrder
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import org.jellyfin.sdk.model.api.request.GetLatestMediaRequest
import org.jellyfin.sdk.model.api.request.GetNextUpRequest
import org.jellyfin.sdk.model.api.request.GetResumeItemsRequest

data class HomeRow(val title: String, val items: List<BaseItemDto>)

/** Sort choices for the library grids. */
enum class LibrarySort(val label: String, val sortBy: ItemSortBy, val order: SortOrder) {
    Name("A–Z", ItemSortBy.SORT_NAME, SortOrder.ASCENDING),
    Added("Recently added", ItemSortBy.DATE_CREATED, SortOrder.DESCENDING),
    Released("Release date", ItemSortBy.PREMIERE_DATE, SortOrder.DESCENDING),
    Rating("Rating", ItemSortBy.COMMUNITY_RATING, SortOrder.DESCENDING),
}

data class LibraryQuery(
    val parentId: UUID? = null,
    val kinds: List<BaseItemKind>,
    val sort: LibrarySort = LibrarySort.Name,
    val unwatchedOnly: Boolean = false,
    val genreId: UUID? = null,
)

data class Page(val items: List<BaseItemDto>, val total: Int)

/**
 * A whole paged list: asks [fetch] (start, limit) for page after page until the server's total is
 * reached. [onPage] gets everything loaded so far after each page. An item that moved between two
 * pages while they loaded appears once.
 */
suspend fun loadAllPages(
    pageSize: Int = LibraryRepository.LIST_PAGE,
    onPage: (List<BaseItemDto>) -> Unit = {},
    fetch: suspend (start: Int, limit: Int) -> Page,
): List<BaseItemDto> {
    val all = LinkedHashMap<UUID, BaseItemDto>()
    var start = 0
    while (true) {
        val page = fetch(start, pageSize)
        page.items.forEach { all.putIfAbsent(it.id, it) }
        start += page.items.size
        onPage(all.values.toList())
        // An empty page too: the list may have shrunk since the total was counted.
        if (page.items.isEmpty() || start >= page.total) return all.values.toList()
    }
}

/** Every library read the browse screens make. All calls run on IO. A Koin singleton. */
class LibraryRepository(clock: () -> Long = System::currentTimeMillis) {
    /**
     * Collection membership per account: 1 + one request per collection, so kept for a while and
     * shared. Once expired, the old map is still used while a background load replaces it, so a
     * refresh never waits for those requests again after the first.
     */
    private val membershipCache = SharedLoadCache<String, Map<UUID, BaseItemDto>>(
        CoroutineScope(SupervisorJob() + Dispatchers.IO), MEMBERSHIP_TTL_MS, clock, staleWhileRevalidate = true,
    )
    private val dailyPicks = DailyPicks()
    private val _deletions = MutableSharedFlow<UUID>(extraBufferCapacity = 64)
    /**
     * Ids of titles just deleted, so open screens drop them at once. Events and not a remembered
     * set: Jellyfin gives a file that comes back the same id.
     */
    val deletions: SharedFlow<UUID> = _deletions.asSharedFlow()
    private val imageTypes = listOf(ImageType.PRIMARY, ImageType.THUMB, ImageType.BACKDROP, ImageType.LOGO)
    private val listFields = listOf(ItemFields.OVERVIEW, ItemFields.GENRES, ItemFields.PRIMARY_IMAGE_ASPECT_RATIO)

    suspend fun views(s: ActiveSession): List<BaseItemDto> = io {
        s.api.userViewApi.getUserViews(userId = s.userId).content.items
    }

    /** Continue Watching, most recently played first; [seriesId] limits it to that series' episodes. */
    suspend fun resume(s: ActiveSession, limit: Int = 24, seriesId: UUID? = null): List<BaseItemDto> = io {
        s.api.libraryApi.getResumeItems(
            GetResumeItemsRequest(
                userId = s.userId, limit = limit, mediaTypes = listOf(MediaType.VIDEO), fields = listFields,
                parentId = seriesId, includeItemTypes = seriesId?.let { listOf(BaseItemKind.EPISODE) },
                enableUserData = true, enableImageTypes = imageTypes, imageTypeLimit = 1,
            ),
        ).content.items
    }

    /** The series' episode watched to the end most recently (its date tells Next Up's age), or null. */
    suspend fun lastFinishedEpisode(s: ActiveSession, seriesId: UUID): BaseItemDto? = items(
        s, kinds = listOf(BaseItemKind.EPISODE), parentId = seriesId, filters = listOf(ItemFilter.IS_PLAYED),
        sortBy = listOf(ItemSortBy.DATE_PLAYED), order = SortOrder.DESCENDING, limit = 1,
    ).items.firstOrNull()

    /**
     * The next episodes to watch. Home's Next Up row leaves out half-watched episodes (they're in
     * Continue Watching); a series' Play button passes [includeResumable] so it resumes one instead
     * of skipping past it.
     */
    suspend fun nextUp(s: ActiveSession, limit: Int = 24, seriesId: UUID? = null, includeResumable: Boolean = false): List<BaseItemDto> = io {
        s.api.showApi.getNextUp(
            GetNextUpRequest(
                userId = s.userId, limit = limit, seriesId = seriesId, fields = listFields, enableUserData = true,
                enableImageTypes = imageTypes, imageTypeLimit = 1, enableResumable = includeResumable, enableRewatching = false,
            ),
        ).content.items
    }

    /**
     * Recently added in one library. Episodes are grouped into their series, like Jellyfin web.
     * [kinds] limits a mixed library to one type (null = everything in it).
     */
    suspend fun latest(s: ActiveSession, parentId: UUID, limit: Int = 24, kinds: List<BaseItemKind>? = null): List<BaseItemDto> = io {
        s.api.libraryApi.getLatestMedia(
            GetLatestMediaRequest(
                userId = s.userId, parentId = parentId, includeItemTypes = kinds, limit = limit, fields = listFields, enableUserData = true,
                enableImageTypes = imageTypes, imageTypeLimit = 1, groupItems = true,
            ),
        ).content
    }

    /** "My List" = the user's favourites (see [FavoriteKinds]), newest first. */
    suspend fun favorites(s: ActiveSession, limit: Int = 40): List<BaseItemDto> = items(
        s, kinds = FavoriteKinds,
        filters = listOf(ItemFilter.IS_FAVORITE), sortBy = listOf(ItemSortBy.DATE_CREATED), order = SortOrder.DESCENDING, limit = limit,
    ).items

    /** One page of My List. The name breaks ties, so pages don't overlap. */
    suspend fun favoritesPage(s: ActiveSession, start: Int, limit: Int): Page = items(
        s, kinds = FavoriteKinds,
        filters = listOf(ItemFilter.IS_FAVORITE), sortBy = listOf(ItemSortBy.DATE_CREATED, ItemSortBy.SORT_NAME),
        order = SortOrder.DESCENDING, start = start, limit = limit, total = true,
    )

    /** Genres that have items of [kinds], most populated first. */
    suspend fun genres(s: ActiveSession, kinds: List<BaseItemKind>, parentId: UUID? = null): List<BaseItemDto> = io {
        s.api.genreApi.getGenres(
            userId = s.userId, includeItemTypes = kinds, parentId = parentId, fields = listOf(ItemFields.ITEM_COUNTS),
            enableImages = false, enableTotalRecordCount = false,
        ).content.items
    }

    suspend fun byGenre(s: ActiveSession, genreId: UUID, kinds: List<BaseItemKind>, parentId: UUID? = null, limit: Int = 24): List<BaseItemDto> =
        items(s, kinds = kinds, parentId = parentId, genreIds = listOf(genreId), sortBy = listOf(ItemSortBy.RANDOM), limit = limit).items

    /**
     * A random row that keeps its order for the day (see [DailyPicks]): the day's first call runs
     * [random] and remembers the ids; later calls fetch those ids and keep their order, unless
     * fewer than half come back. [rowKey] must differ between rows whose queries differ.
     */
    suspend fun daily(s: ActiveSession, rowKey: String, epochDay: Long, random: suspend () -> List<BaseItemDto>): List<BaseItemDto> {
        val account = s.account.key
        dailyPicks.get(account, rowKey, epochDay)?.let { ids ->
            DailyPicks.reorder(ids, byIds(s, ids)) { it.id }?.let {
                Log.d(TAG, "Daily row $rowKey: kept today's order (${it.size} of ${ids.size})")
                return it
            }
            Log.d(TAG, "Daily row $rowKey: fewer than half of ${ids.size} came back, picking again")
        }
        return random().also {
            dailyPicks.put(account, rowKey, epochDay, it.map { item -> item.id })
            Log.d(TAG, "Daily row $rowKey: picked ${it.size} at random for day $epochDay")
        }
    }

    /** Seeds [daily]'s pick for a row from a screen cached earlier today. */
    fun seedDaily(accountKey: String, rowKey: String, epochDay: Long, ids: List<UUID>) =
        dailyPicks.seed(accountKey, rowKey, epochDay, ids)

    /** These items (any kind), with the same fields as the rows. */
    private suspend fun byIds(s: ActiveSession, ids: List<UUID>): List<BaseItemDto> = io {
        s.api.libraryApi.getItems(
            GetItemsRequest(
                userId = s.userId, ids = ids, fields = listFields, enableUserData = true,
                enableImageTypes = imageTypes, imageTypeLimit = 1, enableTotalRecordCount = false,
            ),
        ).content.items
    }

    /** Billboard candidates: unwatched titles that have both a backdrop and a clear logo. */
    suspend fun featured(s: ActiveSession, kinds: List<BaseItemKind>, parentId: UUID? = null, limit: Int = 8): List<BaseItemDto> {
        val withArt = items(
            s, kinds = kinds, parentId = parentId, filters = listOf(ItemFilter.IS_UNPLAYED),
            imageTypesFilter = listOf(ImageType.BACKDROP, ImageType.LOGO), sortBy = listOf(ItemSortBy.RANDOM), limit = limit,
        ).items
        if (withArt.isNotEmpty()) return withArt
        // Everything watched or no logos: any title with a backdrop.
        return items(
            s, kinds = kinds, parentId = parentId, imageTypesFilter = listOf(ImageType.BACKDROP),
            sortBy = listOf(ItemSortBy.RANDOM), limit = limit,
        ).items
    }

    /** One page of a library grid. */
    suspend fun page(s: ActiveSession, q: LibraryQuery, start: Int, limit: Int): Page {
        val r = items(
            s, kinds = q.kinds, parentId = q.parentId, genreIds = q.genreId?.let { listOf(it) },
            filters = if (q.unwatchedOnly) listOf(ItemFilter.IS_UNPLAYED) else null,
            sortBy = listOf(q.sort.sortBy, ItemSortBy.SORT_NAME), order = q.sort.order,
            start = start, limit = limit, total = true,
            // Like Jellyfin's "group movies into collections": only the plain, unfiltered grid.
            collapseBoxSets = q.genreId == null && !q.unwatchedOnly,
        )
        return r
    }

    /** One page of what's directly inside a folder: folders first, then by name. */
    suspend fun folderPage(s: ActiveSession, folderId: UUID, start: Int, limit: Int): Page = io {
        val r = s.api.libraryApi.getItems(folderRequest(s.userId, folderId, start, limit)).content
        Page(r.items, r.totalRecordCount)
    }

    internal fun folderRequest(userId: UUID, folderId: UUID, start: Int, limit: Int) = GetItemsRequest(
        userId = userId, parentId = folderId, recursive = false, excludeItemTypes = NotInFolders,
        // The files as they are on disk, not grouped into collections.
        collapseBoxSetItems = false,
        sortBy = FolderSort, sortOrder = sortOrders(FolderSort, SortOrder.ASCENDING),
        startIndex = start, limit = limit, fields = listFields, enableUserData = true,
        enableImageTypes = imageTypes, imageTypeLimit = 1, enableTotalRecordCount = true,
    )

    // The lists below are keyed by item id on screen, where a duplicate would crash the row.

    suspend fun seasons(s: ActiveSession, seriesId: UUID): List<BaseItemDto> = io {
        s.api.showApi.getSeasons(seriesId = seriesId, userId = s.userId, fields = listOf(ItemFields.CAN_DELETE), enableUserData = true, enableImageTypes = imageTypes, imageTypeLimit = 1)
            .content.items.distinctBy { it.id }
    }

    suspend fun episodes(s: ActiveSession, seriesId: UUID, seasonId: UUID): List<BaseItemDto> = io {
        s.api.showApi.getEpisodes(
            seriesId = seriesId, userId = s.userId, seasonId = seasonId, fields = listOf(ItemFields.OVERVIEW),
            enableUserData = true, enableImages = true, enableImageTypes = imageTypes, imageTypeLimit = 1,
        ).content.items.distinctBy { it.id }
    }

    /** Up to [limit] of the series' episodes in random order: no specials, and only ones the server has a file for. */
    suspend fun shuffledEpisodes(s: ActiveSession, seriesId: UUID, limit: Int = SHUFFLE_LIMIT): List<BaseItemDto> = io {
        s.api.libraryApi.getItems(shuffleRequest(s.userId, seriesId, limit)).content.items.let { pickShuffled(it, limit) }
    }

    /** Asks for twice [limit], because the server can't leave the specials out itself. Only ids are needed. */
    internal fun shuffleRequest(userId: UUID, seriesId: UUID, limit: Int) = GetItemsRequest(
        userId = userId, parentId = seriesId, includeItemTypes = listOf(BaseItemKind.EPISODE), recursive = true,
        isMissing = false, excludeLocationTypes = listOf(LocationType.VIRTUAL),
        sortBy = listOf(ItemSortBy.RANDOM), limit = limit * 2,
        enableUserData = false, enableImages = false, enableTotalRecordCount = false,
    )

    suspend fun similar(s: ActiveSession, itemId: UUID, limit: Int = 16): List<BaseItemDto> = io {
        s.api.libraryApi.getSimilarItems(itemId = itemId, userId = s.userId, limit = limit, fields = listFields).content.items.distinctBy { it.id }
    }

    /** A person's titles in this library, newest first. */
    suspend fun filmography(s: ActiveSession, personId: UUID): List<BaseItemDto> = items(
        s, kinds = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES), personIds = listOf(personId),
        sortBy = listOf(ItemSortBy.PREMIERE_DATE), order = SortOrder.DESCENDING, limit = 100,
    ).items.distinctBy { it.id }

    /** Search titles: movies and series first (posters), then episodes and home videos. */
    suspend fun search(s: ActiveSession, term: String, limit: Int = 60): List<BaseItemDto> = io {
        s.api.libraryApi.getItems(
            GetItemsRequest(
                userId = s.userId, searchTerm = term, recursive = true, limit = limit,
                includeItemTypes = SearchKinds, fields = listFields, enableUserData = true,
                enableImageTypes = imageTypes, imageTypeLimit = 1, enableTotalRecordCount = false,
            ),
        ).content.items.distinctBy { it.id }
    }

    /** Search people (cast and crew) by name. */
    suspend fun searchPeople(s: ActiveSession, term: String, limit: Int = 20): List<BaseItemDto> = io {
        s.api.personApi.getPersons(searchTerm = term, limit = limit, userId = s.userId, enableImages = true).content.items.distinctBy { it.id }
    }

    /** Search suggestions before anything is typed: the newest movies and series. */
    suspend fun recentlyAdded(s: ActiveSession, limit: Int = 21): List<BaseItemDto> = items(
        s, kinds = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES), sortBy = listOf(ItemSortBy.DATE_CREATED),
        order = SortOrder.DESCENDING, limit = limit,
    ).items

    suspend fun item(s: ActiveSession, itemId: UUID): BaseItemDto = item(s.api, s.userId, itemId)

    /** Local trailers (Session S downloads one per title). */
    suspend fun localTrailers(s: ActiveSession, itemId: UUID): List<BaseItemDto> = io {
        s.api.libraryApi.getLocalTrailers(itemId = itemId, userId = s.userId).content
    }

    /**
     * Stream URL for a local trailer. When [static] is true and the container can direct-play,
     * passes `container` so non-MP4 trailers (MKV, WebM, MOV…) stream directly; when [static] is
     * false or the container isn't direct-playable, requests a transcoded H.264/AAC MP4 fallback.
     */
    fun trailerStreamUrl(
        s: ActiveSession,
        trailerId: UUID,
        container: String? = null,
        static: Boolean = true,
    ): String {
        val rawContainer = container?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        return if (static && canDirectPlayTrailerContainer(rawContainer)) {
            s.api.videoApi.getVideoStreamUrl(
                itemId = trailerId,
                container = rawContainer,
                static = true,
            )
        } else {
            s.api.videoApi.getVideoStreamUrl(
                itemId = trailerId,
                container = "mp4",
                static = false,
                videoCodec = "h264",
                audioCodec = "aac",
            )
        }
    }

    fun trailerStreamUrl(
        s: ActiveSession,
        trailer: BaseItemDto,
        static: Boolean = true,
    ): String {
        val source = trailer.mediaSources?.firstOrNull()
        val rawContainer = (trailer.container ?: source?.container)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        return if (static && canDirectPlayTrailerContainer(rawContainer)) {
            s.api.videoApi.getVideoStreamUrl(
                itemId = trailer.id,
                container = rawContainer,
                static = true,
                mediaSourceId = source?.id,
                tag = source?.eTag,
            )
        } else {
            s.api.videoApi.getVideoStreamUrl(
                itemId = trailer.id,
                container = "mp4",
                static = false,
                mediaSourceId = source?.id,
                videoCodec = "h264",
                audioCodec = "aac",
            )
        }
    }

    /**
     * The server's movie recommendations ("Because you watched X", "Starring X"…), one category
     * per recently played or liked title.
     */
    suspend fun movieRecommendations(s: ActiveSession, categories: Int = 3, perCategory: Int = 16): List<RecommendationDto> = io {
        s.api.movieApi.getMovieRecommendations(
            userId = s.userId, fields = listFields, categoryLimit = categories, itemLimit = perCategory,
        ).content
    }

    /** The series played most recently (for "Because you watched <series>"). */
    suspend fun lastPlayedSeries(s: ActiveSession): Pair<UUID, String>? {
        val episode = items(
            s, kinds = listOf(BaseItemKind.EPISODE), filters = listOf(ItemFilter.IS_PLAYED),
            sortBy = listOf(ItemSortBy.DATE_PLAYED), order = SortOrder.DESCENDING, limit = 1,
        ).items.firstOrNull() ?: return null
        val seriesId = episode.seriesId ?: return null
        return seriesId to episode.seriesName.orEmpty()
    }

    /** Collections (box sets) the user can see. */
    suspend fun collections(s: ActiveSession, limit: Int = 24): List<BaseItemDto> = items(
        s, kinds = listOf(BaseItemKind.BOX_SET), sortBy = listOf(ItemSortBy.SORT_NAME), limit = limit,
    ).items

    /**
     * Which collection each title belongs to (title id → collection), for showing a collection as
     * one tile. A title in several collections maps to the first by name. Kept per account for
     * [MEMBERSHIP_TTL_MS]; Home and the tabs share one load.
     */
    suspend fun collectionMembership(s: ActiveSession): Map<UUID, BaseItemDto> =
        membershipCache.get(s.account.key) { loadMembership(s) }

    private suspend fun loadMembership(s: ActiveSession): Map<UUID, BaseItemDto> = coroutineScope {
        val sets = collections(s, limit = 200)
        val permits = Semaphore(MEMBERSHIP_PARALLEL)
        sets.map { set ->
            async {
                permits.withPermit {
                    optionalIo {
                        s.api.libraryApi.getItems(
                            // Only the ids are used: no fields beyond the server's minimum, no images, user data or count.
                            GetItemsRequest(
                                userId = s.userId, parentId = set.id, enableImages = false, enableUserData = false,
                                enableTotalRecordCount = false,
                            ),
                        ).content.items.map { it.id to set }
                    }.orEmpty()
                }
            }
        }.awaitAll().flatten().reversed().toMap()
    }

    /**
     * A seasonal row's titles (see [Season]): tagged, and/or in its genre. A genre that's only a
     * fallback is asked for only when nothing has the tag.
     */
    suspend fun seasonal(s: ActiveSession, season: Season, limit: Int = 60): List<BaseItemDto> = coroutineScope {
        val kinds = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES)
        suspend fun byGenre() = items(s, kinds = kinds, genres = listOf(season.genre), sortBy = listOf(ItemSortBy.RANDOM), limit = limit).items
        val genreAlongside = if (season.genreOnlyAsFallback) null else async { byGenre() }
        val byTag = items(s, kinds = kinds, tags = listOf(season.tag), sortBy = listOf(ItemSortBy.RANDOM), limit = limit).items
        val genre = genreAlongside?.await() ?: if (byTag.isEmpty()) byGenre() else emptyList()
        season.combine(byTag, genre) { it.id }
    }

    /** The user's playlists (video ones only; music isn't supported). */
    suspend fun playlists(s: ActiveSession, limit: Int = 24): List<BaseItemDto> = items(
        s, kinds = listOf(BaseItemKind.PLAYLIST), sortBy = listOf(ItemSortBy.DATE_CREATED), order = SortOrder.DESCENDING, limit = limit,
    ).items.filter { it.mediaType == MediaType.VIDEO || it.mediaType == MediaType.UNKNOWN }

    /** What's inside a collection (by release date) or a playlist (in playlist order). */
    suspend fun children(s: ActiveSession, parent: BaseItemDto, limit: Int = 200): List<BaseItemDto> = io {
        if (parent.type == BaseItemKind.PLAYLIST) {
            s.api.playlistApi.getPlaylistItems(
                playlistId = parent.id, userId = s.userId, limit = limit, fields = listFields,
                enableUserData = true, enableImageTypes = imageTypes, imageTypeLimit = 1,
            ).content.items
        } else {
            s.api.libraryApi.getItems(
                GetItemsRequest(
                    userId = s.userId, parentId = parent.id, limit = limit, fields = listFields,
                    sortBy = listOf(ItemSortBy.PREMIERE_DATE, ItemSortBy.SORT_NAME), enableUserData = true,
                    enableImageTypes = imageTypes, imageTypeLimit = 1,
                ),
            ).content.items
        }
    }

    /**
     * The film after [movie] in its collection (see [CollectionOrder]), or null: not a film, in no
     * collection, or the collection's last film. A film in several collections uses the one
     * [collectionMembership] maps it to.
     */
    suspend fun nextInCollection(s: ActiveSession, movie: BaseItemDto): BaseItemDto? {
        if (movie.type != BaseItemKind.MOVIE) return null
        val set = collectionMembership(s)[movie.id] ?: return null
        return CollectionOrder.next(children(s, set), movie.id)
    }

    /** Sets the user's thumbs rating (see [Thumbs]); returns the server's new user data. */
    suspend fun setThumbs(s: ActiveSession, itemId: UUID, thumbs: Thumbs): UserItemDataDto = io {
        val api = s.api.userDataApi
        when (val rating = thumbs.rating) {
            null -> api.deleteUserItemRating(itemId = itemId, userId = s.userId).content
            else -> api.updateItemUserData(itemId = itemId, userId = s.userId, data = UpdateUserItemDataDto(rating = rating)).content
        }
    }

    /** Screensaver art: random titles that have a backdrop (and a logo when possible). */
    suspend fun screensaver(s: ActiveSession, limit: Int = 40): List<BaseItemDto> {
        val kinds = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES)
        val withLogo = items(s, kinds = kinds, imageTypesFilter = listOf(ImageType.BACKDROP, ImageType.LOGO), sortBy = listOf(ItemSortBy.RANDOM), limit = limit).items
        if (withLogo.size >= 6) return withLogo
        return items(s, kinds = kinds, imageTypesFilter = listOf(ImageType.BACKDROP), sortBy = listOf(ItemSortBy.RANDOM), limit = limit).items
    }

    /** Adds to or removes from My List; returns the new state. */
    suspend fun setFavorite(s: ActiveSession, itemId: UUID, favorite: Boolean): Boolean = io {
        val r = if (favorite) s.api.userDataApi.markFavoriteItem(itemId = itemId, userId = s.userId)
        else s.api.userDataApi.unmarkFavoriteItem(itemId = itemId, userId = s.userId)
        r.content.isFavorite
    }

    /**
     * Marks an item watched or unwatched (`POST`/`DELETE /UserPlayedItems/{id}`). On a series or
     * season the server applies it to every episode inside. Returns the server's new played flag.
     */
    suspend fun setPlayed(s: ActiveSession, itemId: UUID, played: Boolean): Boolean = io {
        val r = if (played) s.api.userDataApi.markPlayedItem(itemId = itemId, userId = s.userId)
        else s.api.userDataApi.markUnplayedItem(itemId = itemId, userId = s.userId)
        r.content.played
    }

    /** The full item, to ask about before deleting it. Null when it's gone already (then it's in [deletions] too). */
    suspend fun itemToDelete(s: ActiveSession, itemId: UUID): BaseItemDto? = try {
        item(s, itemId)
    } catch (e: InvalidStatusException) {
        if (e.status != 404) throw e
        _deletions.tryEmit(itemId)
        null
    }

    /**
     * Deletes [item] and its files from the server, for good; a film with all its versions. [item] must come from [itemToDelete]:
     * a delete the server refuses is answered with 401, which would sign the profile out (see
     * [ApiHealth]), so nothing is sent unless the server said it's allowed. Leaving the screen
     * doesn't stop it.
     */
    suspend fun delete(s: ActiveSession, item: BaseItemDto) = withContext(Dispatchers.IO + NonCancellable) {
        deleteOne(s, item)
        // Jellyfin turns a film's other versions into titles of their own, even though their files went with it.
        TitleDeletion.otherVersions(item).forEach { id -> itemToDelete(s, id)?.let { deleteOne(s, it) } }
    }

    private suspend fun deleteOne(s: ActiveSession, item: BaseItemDto) {
        TitleDeletion.run(
            item,
            send = { s.api.libraryApi.deleteItem(itemId = item.id) },
            find = { item(s, item.id) },
        )
        _deletions.tryEmit(item.id)
    }

    private suspend fun items(
        s: ActiveSession,
        kinds: List<BaseItemKind>,
        parentId: UUID? = null,
        filters: List<ItemFilter>? = null,
        genreIds: List<UUID>? = null,
        personIds: List<UUID>? = null,
        tags: List<String>? = null,
        genres: List<String>? = null,
        collapseBoxSets: Boolean? = null,
        imageTypesFilter: List<ImageType>? = null,
        sortBy: List<ItemSortBy>? = null,
        order: SortOrder = SortOrder.ASCENDING,
        start: Int? = null,
        limit: Int? = null,
        total: Boolean = false,
    ): Page = io {
        val r = s.api.libraryApi.getItems(
            GetItemsRequest(
                userId = s.userId, parentId = parentId, includeItemTypes = kinds, recursive = true,
                filters = filters, genreIds = genreIds, personIds = personIds, imageTypes = imageTypesFilter,
                tags = tags, genres = genres, collapseBoxSetItems = collapseBoxSets,
                sortBy = sortBy, sortOrder = sortOrders(sortBy, order),
                startIndex = start, limit = limit, fields = listFields, enableUserData = true,
                enableImageTypes = imageTypes, imageTypeLimit = 1, enableTotalRecordCount = total,
            ),
        ).content
        Page(r.items, r.totalRecordCount)
    }

    // --- Used by the player (Session 2) -------------------------------------------------------

    /** One item with everything the player and details page need (user data, media sources, people). */
    suspend fun item(api: ApiClient, userId: UUID, itemId: UUID): BaseItemDto = io {
        api.userLibraryItem(userId, itemId)
    }

    /** The episode after [episode] in its series (across seasons), or null for the last one or a non-episode. */
    suspend fun nextEpisode(api: ApiClient, userId: UUID, episode: BaseItemDto): BaseItemDto? = io {
        if (episode.type != BaseItemKind.EPISODE) return@io null
        val seriesId = episode.seriesId ?: return@io null
        val items = api.showApi.getEpisodes(
            seriesId = seriesId,
            userId = userId,
            seasonId = if (isStandaloneSpecial(episode)) episode.seasonId else null,
            startItemId = episode.id,
            limit = 2,
            enableUserData = true,
            enableImages = true,
            enableImageTypes = imageTypes,
            imageTypeLimit = 1,
        ).content.items
        pickNextEpisode(items, episode)
    }

    private suspend fun ApiClient.userLibraryItem(userId: UUID, itemId: UUID): BaseItemDto =
        libraryApi.getItem(itemId = itemId, userId = userId).content

    /** A part that may fail on its own (one collection's members): null on an ordinary error. */
    private suspend fun <T> optionalIo(block: suspend () -> T): T? = try {
        io(block)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        if (e.isUnreachable()) throw e
        null
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    companion object {
        /** `adb logcat -s EmberfinLibrary` */
        private const val TAG = "EmberfinLibrary"
        const val MEMBERSHIP_TTL_MS = 15 * 60 * 1000L
        /** At most this many collection requests at once. */
        const val MEMBERSHIP_PARALLEL = 6
        /** The most episodes one Shuffle queues. */
        const val SHUFFLE_LIMIT = 100
        val MovieKinds = listOf(BaseItemKind.MOVIE)
        val ShowKinds = listOf(BaseItemKind.SERIES)
        val HomeVideoKinds = listOf(BaseItemKind.VIDEO, BaseItemKind.MOVIE)
        val SearchKinds = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.EPISODE, BaseItemKind.VIDEO, BaseItemKind.MUSIC_VIDEO)
        /** Everything that offers "My List", so whatever is added there also shows there. */
        val FavoriteKinds = SearchKinds + listOf(BaseItemKind.SEASON, BaseItemKind.BOX_SET, BaseItemKind.PLAYLIST)
        /** Page size for lists that load whole (see [loadAllPages]). */
        const val LIST_PAGE = 200
        /** Folders first (Jellyfin sorts them before files in ascending order), then by name. */
        internal val FolderSort = listOf(ItemSortBy.IS_FOLDER, ItemSortBy.SORT_NAME)
        /** What the app can't open, so folders don't list it. */
        internal val NotInFolders = listOf(
            BaseItemKind.AUDIO, BaseItemKind.AUDIO_BOOK, BaseItemKind.MUSIC_ALBUM, BaseItemKind.MUSIC_ARTIST,
            BaseItemKind.BOOK, BaseItemKind.PHOTO,
        )
        private val NotInFolderLibraries = setOf(CollectionType.MUSIC, CollectionType.BOOKS, CollectionType.PHOTOS)

        fun isMovies(view: BaseItemDto) = view.collectionType == CollectionType.MOVIES
        fun isShows(view: BaseItemDto) = view.collectionType == CollectionType.TVSHOWS
        fun isHomeVideos(view: BaseItemDto) = view.collectionType == CollectionType.HOMEVIDEOS
        fun isMusicVideos(view: BaseItemDto) = view.collectionType == CollectionType.MUSICVIDEOS
        /** The server's Folders view: only there when its "folder view" display setting is on. */
        fun isFolders(view: BaseItemDto) = view.collectionType == CollectionType.FOLDERS
        /** Whether a folder lists [item]: music, book and photo libraries would open empty. */
        fun showsInFolder(item: BaseItemDto) = item.collectionType !in NotInFolderLibraries
        /** A library with no content type set: it may hold movies and shows. The Folders view isn't one. */
        fun isMixed(view: BaseItemDto) =
            view.collectionType == null || view.collectionType == CollectionType.UNKNOWN

        internal fun sortOrders(sortBy: List<ItemSortBy>?, order: SortOrder): List<SortOrder>? =
            sortBy?.mapIndexed { index, by ->
                if (index > 0 && by == ItemSortBy.SORT_NAME) SortOrder.ASCENDING else order
            }

        internal val DirectPlayTrailerContainers =
            setOf("mp4", "m4v", "mkv", "matroska", "webm", "mov", "ts", "mpegts", "m2ts", "3gp")

        internal fun canDirectPlayTrailerContainer(container: String?): Boolean {
            val raw = container?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return true
            return raw.split(',').any { it.trim() in DirectPlayTrailerContainers }
        }

        internal fun isSpecial(episode: BaseItemDto): Boolean = episode.parentIndexNumber == 0

        /** [items] without specials, duplicates and episodes that have no file; at most [limit]. */
        internal fun pickShuffled(items: List<BaseItemDto>, limit: Int): List<BaseItemDto> =
            items.filterNot { isSpecial(it) || it.locationType == LocationType.VIRTUAL }.distinctBy { it.id }.take(limit)

        internal fun isStandaloneSpecial(episode: BaseItemDto): Boolean =
            isSpecial(episode) &&
                episode.airsBeforeSeasonNumber == null &&
                episode.airsBeforeEpisodeNumber == null &&
                episode.airsAfterSeasonNumber == null

        internal fun pickNextEpisode(items: List<BaseItemDto>, episode: BaseItemDto): BaseItemDto? {
            if (episode.type != BaseItemKind.EPISODE) return null
            val idx = items.indexOfFirst { it.id == episode.id }
            if (idx < 0) return null
            val next = items.getOrNull(idx + 1) ?: return null
            if (isStandaloneSpecial(episode) && !isSpecial(next)) return null
            return next
        }
    }
}
