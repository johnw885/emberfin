package com.johnw.emberfin

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowRgb565
import coil3.request.crossfade
import com.johnw.emberfin.data.ApiHealth
import com.johnw.emberfin.data.JellyfinClientFactory
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.SessionManager
import com.johnw.emberfin.data.SharedHttp
import com.johnw.emberfin.data.UserDataVersion
import com.johnw.emberfin.diagnostics.PlaybackErrorLog
import com.johnw.emberfin.player.SeriesTracks
import com.johnw.emberfin.remote.RemoteControl
import com.johnw.emberfin.playback.SerialQueue
import com.johnw.emberfin.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.koin.android.ext.android.inject
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class EmberfinApp : Application(), SingletonImageLoader.Factory {
    /** Outlives screens, so a final "stopped" report still goes out after the player closes. */
    val appScope = CoroutineScope(SupervisorJob())
    /** Playback reports of every stream, in order (see ProgressReporter). */
    val playbackReports = SerialQueue(appScope)

    // Used by the player (Session 2), which builds its ViewModel without Koin's help.
    val clients: JellyfinClientFactory by inject()
    val sessions: SessionManager by inject()
    val library: LibraryRepository by inject()
    val settings: SettingsStore by inject()
    val seriesTracks: SeriesTracks by inject()
    val remote: RemoteControl by inject()
    val userData: UserDataVersion by inject()
    val health: ApiHealth by inject()
    val playbackErrors: PlaybackErrorLog by inject()

    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@EmberfinApp)
            modules(appModule(this@EmberfinApp))
        }
        remote.start()
    }

    /** Art-heavy TV UI: a bigger memory cache, RGB_565 for photos and a short crossfade by default. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.30).build() }
            .allowRgb565(true)
            .crossfade(180)
            // Images share the app-wide OkHttp base (one connection pool with the SDK and ExoPlayer).
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { SharedHttp.base.newBuilder().build() })) }
            .build()
}
