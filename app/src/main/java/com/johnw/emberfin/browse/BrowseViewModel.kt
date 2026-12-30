package com.johnw.emberfin.browse

import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.CollectionGrouping
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.UserDataVersion
import com.johnw.emberfin.data.isUnreachable
import com.johnw.emberfin.data.runCatchingCancellable
import com.johnw.emberfin.data.without
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto

/**
 * A row as the server sent it, and when a collection replaces its members in it: from
 * [groupMinMembers] members up, or never when null.
 */
data class RawRow(val row: RowUi, val groupMinMembers: Int?)

/** The rows with collections shown as one tile. Pure, so it's unit-tested. */
internal fun collapseRows(rawRows: List<RawRow>, membership: Map<UUID, BaseItemDto>): List<RowUi> =
    rawRows.map { raw ->
        val min = raw.groupMinMembers
        if (min == null) raw.row
        else raw.row.copy(items = CollectionGrouping.collapse(raw.row.items, membership, min))
    }

/** The rows without a deleted title; a row it leaves empty goes too. */
internal fun List<RowUi>.withoutTitle(id: UUID): List<RowUi> = mapNotNull { row ->
    val left = row.items.without(id)
    if (left.size == row.items.size) row else row.copy(items = left).takeIf { left.isNotEmpty() }
}

/**
 * What every browse screen shares: the hero's full-item lookups (for badges), My List toggling,
 * the saved focus position, and one refresh at a time that remembers the [UserDataVersion] it
 * loaded.
 */
abstract class BrowseViewModel(
    protected val library: LibraryRepository,
    val session: ActiveSession,
    protected val versions: UserDataVersion,
) : ViewModel() {
    val focus = BrowseFocus()

    /** The user-data version the screen shows (see [RefreshOnUserData]). */
    val loaded = UserDataVersion.Loaded()
    private var refreshJob: Job? = null

    init {
        viewModelScope.launch {
            library.deletions.collect { id ->
                rawRows = rawRows.mapNotNull { raw -> listOf(raw.row).withoutTitle(id).firstOrNull()?.let { raw.copy(row = it) } }
                onDeleted(id)
            }
        }
    }

    /** [id] was deleted from the server: take it off the screen now. The refresh that follows brings the rest. */
    protected abstract fun onDeleted(id: UUID)

    /**
     * Runs [block] as the screen's refresh: a newer refresh cancels an older one still running,
     * so two can't race to write the state. My List overrides are dropped once fresh rows are in.
     */
    protected fun launchRefresh(block: suspend () -> Unit): Job {
        refreshJob?.cancel()
        loaded.mark(versions.version.value)
        return launchSafely {
            block()
            listOverrides.clear()
        }.also { refreshJob = it }
    }

    /** Which collection each title is in, as last loaded (empty until then). */
    private var membership: Map<UUID, BaseItemDto> = emptyMap()
    private var membershipJob: Job? = null
    /** The rows on screen before grouping, to group them again when [membership] arrives. */
    private var rawRows: List<RawRow> = emptyList()

    /** [raw] grouped with what's known now; [onRegrouped] gets them again if collection data arrives later. */
    protected fun groupRows(raw: List<RawRow>): List<RowUi> {
        rawRows = raw
        return collapseRows(raw, membership)
    }

    /**
     * Kicks off collection-membership loading in [viewModelScope] and waits briefly ([MEMBERSHIP_WAIT_MS]).
     * When cached in [LibraryRepository], it returns immediately; on a cold 200-collection load,
     * the screen renders right away and re-collapses in place once membership arrives.
     */
    protected suspend fun ensureMembership() {
        val job = membershipJob?.takeIf { it.isActive } ?: viewModelScope.launch {
            // A failure (offline included) keeps the last known collections; the rows report the error.
            val loaded = runCatchingCancellable { library.collectionMembership(session) }.getOrNull() ?: return@launch
            if (loaded != membership) {
                membership = loaded
                if (rawRows.isNotEmpty() && loaded.isNotEmpty()) onRegrouped(collapseRows(rawRows, loaded))
            }
        }.also { membershipJob = it }
        if (membership.isEmpty()) {
            withTimeoutOrNull(MEMBERSHIP_WAIT_MS) { job.join() }
        }
    }

    /** Collection data arrived after the rows were shown: show and cache [rows] instead. */
    protected open suspend fun onRegrouped(rows: List<RowUi>) {}

    /** Full items (media streams for badges), fetched once per item the hero shows. */
    private val detailCache = mutableStateMapOf<String, BaseItemDto>()
    /** [detailCache]'s keys, oldest first: full items are large, so only the last [DETAIL_CACHE_SIZE] stay. */
    private val detailOrder = ArrayDeque<String>()
    private val pending = mutableSetOf<String>()

    /** Overrides for My List after a toggle, until the next refresh. */
    private val listOverrides = mutableStateMapOf<String, Boolean>()

    fun details(item: BaseItemDto): BaseItemDto? {
        val key = item.id.toString()
        detailCache[key]?.let { return it }
        if (pending.add(key)) {
            viewModelScope.launch {
                try {
                    runCatchingCancellable { library.item(session, item.id) }.onSuccess {
                        detailCache[key] = it
                        detailOrder.addLast(key)
                        while (detailOrder.size > DETAIL_CACHE_SIZE) detailCache.remove(detailOrder.removeFirst())
                    }
                } finally {
                    pending.remove(key)
                }
            }
        }
        return null
    }

    /** The rows' own data wins over [details]' copy, which isn't fetched again after a refresh. */
    fun inMyList(item: BaseItemDto): Boolean =
        listOverrides[item.id.toString()] ?: item.userData?.isFavorite ?: detailCache[item.id.toString()]?.userData?.isFavorite ?: false

    open fun toggleMyList(item: BaseItemDto) {
        val key = item.id.toString()
        val target = !inMyList(item)
        listOverrides[key] = target
        viewModelScope.launch {
            runCatchingCancellable { library.setFavorite(session, item.id, target) }
                .onSuccess {
                    listOverrides[key] = it
                    versions.bumpFrom(loaded)
                    EchoSuppressor.recordLocal(versions.version.value)
                    onMyListChanged()
                }
                .onFailure { listOverrides[key] = !target }
        }
    }

    protected open fun onMyListChanged() {}

    /** Billboard trailers looked up so far (null = the title has none). */
    private val trailerUrls = mutableMapOf<String, String?>()

    /**
     * The stream URL of [item]'s first local trailer. The list endpoints don't return
     * `LocalTrailerCount`, so this asks `/Items/{id}/LocalTrailers` once per title.
     */
    suspend fun trailerUrl(item: BaseItemDto): String? {
        val key = item.id.toString()
        if (trailerUrls.containsKey(key)) return trailerUrls[key]
        val url = try {
            library.localTrailers(session, item.id).firstOrNull()?.let { library.trailerStreamUrl(session, it.id) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null // Not cached: try again next time.
        }
        trailerUrls[key] = url
        return url
    }

    protected fun launchSafely(block: suspend () -> Unit): Job = viewModelScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e)
        }
    }

    protected open fun onError(e: Exception) {}

    /**
     * A part of a screen that may fail on its own (one row, the billboard): [default] on an
     * ordinary error. A lost connection is rethrown so the whole refresh fails and keeps what's on
     * screen and in the cache, instead of replacing it with empty rows.
     */
    protected suspend fun <T> optional(default: T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (e.isUnreachable()) throw e
        default
    }

    private companion object {
        /** Full items kept for the hero's badges (a few rows' worth of focus moves). */
        const val DETAIL_CACHE_SIZE = 60
        const val MEMBERSHIP_WAIT_MS = 150L
    }
}
