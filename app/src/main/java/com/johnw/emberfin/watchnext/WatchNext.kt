package com.johnw.emberfin.watchnext

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.ImageUrls
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.SessionManager
import com.johnw.emberfin.data.UserDataVersion
import com.johnw.emberfin.data.runCatchingCancellable
import com.johnw.emberfin.search.DeepLinks
import com.johnw.emberfin.settings.SettingsStore
import com.johnw.emberfin.ui.SpoilerGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.model.api.BaseItemDto

/**
 * Google TV's home "Continue watching" row (the TV provider's Watch Next programs, androidx.tvprovider,
 * no Play Services): the active profile's Continue Watching and Next Up. Published when Home
 * refreshes and after the player's stop report (the counter in [UserDataVersion]); cleared when no
 * profile is active. Finished titles and other profiles' titles are removed. A tile opens
 * `emberfin://play/<id>`, which resumes it.
 *
 * Off by default (Settings → Home & browsing): Google TV shows Watch Next programs only from partner apps,
 * so a sideloaded build publishes for nothing. While off nothing is published or fetched, and
 * switching it off (or starting with it off) removes the programs already there.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class WatchNext(
    private val context: Context,
    private val sessions: SessionManager,
    private val library: LibraryRepository,
    versions: UserDataVersion,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
) {
    private val lock = Mutex()
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    private val enabled: Boolean get() = settings.snapshot(null).watchNext

    init {
        scope.launch { sessions.current.collect { if (it == null && enabled) publishSafely(emptyList()) } }
        scope.launch { versions.version.drop(1).debounce(REFRESH_DELAY_MS).collect { if (enabled) refresh() } }
        // Spoiler-free mode turned on or off: the pictures already published change too.
        scope.launch {
            sessions.current.flatMapLatest { s ->
                if (s == null) emptyFlow() else settings.settings(s.account.key).map { it.spoilerFree }.distinctUntilChanged().drop(1)
            }.collect { if (enabled) refresh() }
        }
        scope.launch {
            var previousOn: Boolean? = null
            settings.settings(null).map { it.watchNext }.distinctUntilChanged().collect { on ->
                val wasOn = previousOn
                previousOn = on
                if (on) {
                    refresh()
                } else if (shouldClearOnDisabled(wasOn, prefs.getBoolean(KEY_PUBLISHED, false))) {
                    Log.i(TAG, "Watch Next is off: clearing")
                    publishSafely(emptyList())
                }
            }
        }
    }

    /** Home loaded these rows: publish them (no extra server calls). Nothing while the setting is off. */
    fun publish(session: ActiveSession, resume: List<BaseItemDto>, nextUp: List<BaseItemDto>) {
        if (!enabled) return
        scope.launch {
            if (sessions.current.value?.account?.key != session.account.key || !enabled) return@launch
            val spoilers = spoilers(session)
            publishSafely(WatchNextPlanner.entries(resume, nextUp, System.currentTimeMillis(), { image(session, spoilers.forLauncher(it)) }))
        }
    }

    /** Reads the active profile's rows from the server and publishes them. */
    private suspend fun refresh() {
        val session = sessions.current.value ?: return
        val entries = runCatchingCancellable {
            val resume = library.resume(session)
            val nextUp = library.nextUp(session)
            val spoilers = spoilers(session)
            WatchNextPlanner.entries(resume, nextUp, System.currentTimeMillis(), { image(session, spoilers.forLauncher(it)) })
        }.onFailure { Log.w(TAG, "Couldn't load the rows", it) }.getOrNull() ?: return
        if (sessions.current.value?.account?.key != session.account.key || !enabled) return
        publishSafely(entries)
    }

    private suspend fun spoilers(session: ActiveSession) = SpoilerGuard(settings.settings(session.account.key).first().spoilerFree)

    private fun image(session: ActiveSession, item: BaseItemDto): String? =
        (ImageUrls.landscape(session.api, item) ?: ImageUrls.backdrop(session.api, item))?.url

    private suspend fun publishSafely(entries: List<WatchNextEntry>) = lock.withLock {
        withContext(Dispatchers.IO) {
            runCatchingCancellable { apply(entries) }.onFailure { Log.w(TAG, "Watch Next update failed", it) }
        }
    }

    @SuppressLint("RestrictedApi") // WatchNextProgram.fromCursor / PROJECTION are the library's documented way to read rows back.
    private fun apply(entries: List<WatchNextEntry>) {
        val resolver = context.contentResolver
        val published = resolver.query(TvContractCompat.WatchNextPrograms.CONTENT_URI, WatchNextProgram.PROJECTION, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val p = WatchNextProgram.fromCursor(c)
                    add(PublishedProgram(p.id, p.internalProviderId, p.isBrowsable))
                }
            }
        } ?: emptyList()
        val diff = WatchNextPlanner.diff(published, entries)
        if (entries.isNotEmpty() && !prefs.getBoolean(KEY_PUBLISHED, false)) {
            prefs.edit { putBoolean(KEY_PUBLISHED, true) }
        }
        diff.deletes.forEach { resolver.delete(TvContractCompat.buildWatchNextProgramUri(it), null, null) }
        diff.updates.forEach { (id, e) -> resolver.update(TvContractCompat.buildWatchNextProgramUri(id), program(e).toContentValues(), null, null) }
        diff.inserts.forEach { resolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, program(it).toContentValues()) }
        if (entries.isEmpty()) {
            prefs.edit { putBoolean(KEY_PUBLISHED, false) }
        }
        Log.i(TAG, "Watch Next: ${entries.size} tiles (+${diff.inserts.size} ~${diff.updates.size} -${diff.deletes.size})")
    }

    // The public builder's setters come from a base class lint sees as library-internal (a known tvprovider false positive).
    @SuppressLint("RestrictedApi")
    private fun program(e: WatchNextEntry): WatchNextProgram {
        val b = WatchNextProgram.Builder()
            .setType(if (e.isEpisode) TvContractCompat.WatchNextPrograms.TYPE_TV_EPISODE else TvContractCompat.WatchNextPrograms.TYPE_MOVIE)
            .setWatchNextType(
                if (e.continuing) TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE else TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_NEXT,
            )
            .setLastEngagementTimeUtcMillis(e.engagedMs)
            .setTitle(e.title)
            .setInternalProviderId(e.itemId)
            .setIntentUri(DeepLinks.playUri(e.itemId).toUri())
            .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
        e.image?.let { b.setPosterArtUri(it.toUri()) }
        e.episodeTitle?.let { b.setEpisodeTitle(it) }
        e.season?.let { b.setSeasonNumber(it) }
        e.episode?.let { b.setEpisodeNumber(it) }
        e.durationMs?.let { b.setDurationMillis(clampMillis(it)) }
        e.positionMs?.let { b.setLastPlaybackPositionMillis(clampMillis(it)) }
        return b.build()
    }

    internal companion object {
        const val TAG = "WatchNext"
        const val PREFS_FILE = "emberfin_watch_next"
        const val KEY_PUBLISHED = "published"
        /** After the stop report: wait for the server to settle (and batch bursts of changes). */
        const val REFRESH_DELAY_MS = 2_000L

        fun shouldClearOnDisabled(wasEnabled: Boolean?, hasPublished: Boolean): Boolean =
            wasEnabled == true || hasPublished

        fun clampMillis(ms: Long): Int =
            ms.coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
