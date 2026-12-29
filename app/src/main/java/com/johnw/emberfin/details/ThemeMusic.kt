package com.johnw.emberfin.details

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.SessionManager
import com.johnw.emberfin.playback.ServerDataSource
import com.johnw.emberfin.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.extensions.audioApi
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.koin.compose.koinInject

/** The theme-song fades. Pure, so it's unit-tested. */
object ThemeFade {
    /** Quiet: under the menus, not over the room. */
    const val VOLUME = 0.3f
    const val IN_MS = 1_500L
    const val OUT_MS = 800L
    const val STEP_MS = 50L

    /** The volume [elapsedMs] into a fade from [from] to [to] over [durationMs] (linear, clamped). */
    fun volume(elapsedMs: Long, durationMs: Long, from: Float, to: Float): Float {
        if (durationMs <= 0) return to
        val t = (elapsedMs.toFloat() / durationMs).coerceIn(0f, 1f)
        return from + (to - from) * t
    }
}

/**
 * The item's Jellyfin theme song (`ThemeSongs`), played quietly on a series or movie page and faded
 * out on leaving it (Back, Play, or the app going to the background). One at a time; audio only,
 * so it costs no GPU. Audio focus is on, so the film's player taking focus also silences it.
 */
class ThemeMusic(private val context: Context, private val sessions: SessionManager, private val scope: CoroutineScope) {
    private var player: ExoPlayer? = null
    private var job: Job? = null
    private var fadeOutJob: Job? = null
    private var fadingPlayer: ExoPlayer? = null
    private var playing: UUID? = null

    /** Starts [itemId]'s theme song (fading in), unless it's already the one playing. Main thread. */
    fun start(itemId: UUID) {
        if (playing == itemId && player != null) return
        stop()
        playing = itemId
        job = scope.launch(Dispatchers.Main) {
            val session = sessions.current.value ?: return@launch
            val url = withContext(Dispatchers.IO) { themeSongUrl(session, itemId) } ?: return@launch
            val p = newPlayer(session)
            p.volume = 0f
            p.setMediaItem(MediaItem.fromUri(url))
            p.prepare()
            p.playWhenReady = true
            player = p
            fade(p, 0f, ThemeFade.VOLUME, ThemeFade.IN_MS)
        }
    }

    /** Fades [itemId]'s theme song out, unless another page's has taken over (the new page starts before the old one leaves). */
    fun stop(itemId: UUID) {
        if (playing == itemId) stop()
    }

    /** Fades the theme song out and releases its player. Main thread. */
    fun stop() {
        job?.cancel()
        job = null
        playing = null
        val p = player ?: return
        player = null
        releaseFading()
        fadingPlayer = p
        fadeOutJob = scope.launch(Dispatchers.Main) {
            try {
                fade(p, p.volume, 0f, ThemeFade.OUT_MS)
            } finally {
                if (fadingPlayer === p) {
                    fadingPlayer = null
                    p.release()
                }
            }
        }
    }

    /** Immediately stops and releases the theme player so audio focus is freed before playback starts. Main thread. */
    fun stopNow() {
        job?.cancel()
        job = null
        playing = null
        releaseFading()
        val p = player ?: return
        player = null
        p.release()
    }

    private fun releaseFading() {
        val fp = fadingPlayer
        fadingPlayer = null
        fadeOutJob?.cancel()
        fadeOutJob = null
        fp?.release()
    }

    private suspend fun fade(p: ExoPlayer, from: Float, to: Float, durationMs: Long) {
        var elapsed = 0L
        while (elapsed < durationMs) {
            p.volume = ThemeFade.volume(elapsed, durationMs, from, to)
            delay(ThemeFade.STEP_MS)
            elapsed += ThemeFade.STEP_MS
        }
        p.volume = to
    }

    /** Call on IO: the SDK reads response bodies on the calling thread. */
    private suspend fun themeSongUrl(session: ActiveSession, itemId: UUID): String? = runCatching {
        session.api.libraryApi.getThemeSongs(itemId = itemId, userId = session.userId, inheritFromParent = true).content.items
            .firstOrNull()?.let { song -> session.api.audioApi.getAudioStreamUrl(itemId = song.id, static = true) }
    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w(TAG, "No theme song", it) }.getOrNull()

    @OptIn(UnstableApi::class)
    private fun newPlayer(session: ActiveSession): ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(ServerDataSource.factory(session.api.baseUrl, sessions.authorizationHeader())))
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            /* handleAudioFocus = */ true,
        )
        .build()
        .also { p ->
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED && player === p) stop()
                }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    Log.w(TAG, "Theme song failed: ${error.errorCodeName}")
                    if (player === p) stop()
                }
            })
        }

    private companion object {
        const val TAG = "ThemeMusic"
    }
}

/**
 * Plays [title]'s theme song while its page is on screen, if it's a series or movie and the
 * profile's "Theme music" setting is on. Once per visit: coming back from the player doesn't
 * start it again.
 */
@Composable
fun ThemeMusicEffect(title: BaseItemDto?, session: ActiveSession) {
    val music: ThemeMusic = koinInject()
    val store: SettingsStore = koinInject()
    val settingsFlow = remember(session.account.key) { store.settings(session.account.key) }
    val enabled by settingsFlow.collectAsStateWithLifecycle(
        initialValue = remember(session.account.key) { store.snapshot(session.account.key) },
    )
    val itemId = title?.takeIf { it.type == BaseItemKind.MOVIE || it.type == BaseItemKind.SERIES }?.id
    var played by rememberSaveable(itemId) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(itemId, enabled.themeMusic, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (itemId != null && enabled.themeMusic && !played) {
                    played = true
                    music.start(itemId)
                }
                Lifecycle.Event.ON_STOP -> itemId?.let(music::stop)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            itemId?.let(music::stop)
        }
    }
}
