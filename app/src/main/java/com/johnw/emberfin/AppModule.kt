package com.johnw.emberfin

import android.content.Context
import com.johnw.emberfin.browse.PreviewPlayer
import com.johnw.emberfin.data.AccountStore
import com.johnw.emberfin.data.ApiHealth
import com.johnw.emberfin.data.AuthRepository
import com.johnw.emberfin.data.JellyfinClientFactory
import com.johnw.emberfin.data.LibraryRepository
import com.johnw.emberfin.data.LocalNetwork
import com.johnw.emberfin.data.RowCache
import com.johnw.emberfin.data.ServerRepository
import com.johnw.emberfin.data.SessionManager
import com.johnw.emberfin.data.SessionStore
import com.johnw.emberfin.data.UserDataVersion
import com.johnw.emberfin.data.db.EmberfinDatabase
import com.johnw.emberfin.data.db.RoomRowCache
import com.johnw.emberfin.details.DetailsViewModel
import com.johnw.emberfin.details.PersonViewModel
import com.johnw.emberfin.details.ThemeMusic
import com.johnw.emberfin.diagnostics.DiagnosticsViewModel
import com.johnw.emberfin.diagnostics.PlaybackErrorLog
import com.johnw.emberfin.home.HomeRowsViewModel
import com.johnw.emberfin.home.HomeViewModel
import com.johnw.emberfin.library.GridKind
import com.johnw.emberfin.library.GridViewModel
import com.johnw.emberfin.library.LibraryTabViewModel
import com.johnw.emberfin.nav.FolderRoute
import com.johnw.emberfin.profiles.AddProfileViewModel
import com.johnw.emberfin.player.SeriesTracks
import com.johnw.emberfin.profiles.ProfilesViewModel
import com.johnw.emberfin.remote.RemoteControl
import com.johnw.emberfin.search.SearchViewModel
import com.johnw.emberfin.settings.SettingsStore
import com.johnw.emberfin.settings.SettingsViewModel
import com.johnw.emberfin.shell.MainViewModel
import com.johnw.emberfin.shell.Tab
import com.johnw.emberfin.watchnext.WatchNext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import java.io.File

/**
 * Koin wiring. Singletons for the data layer; ViewModels for screens behind sign-in take the
 * active session at creation (switching profile pops back to the picker, so they're recreated).
 */
fun appModule(app: EmberfinApp) = module {
    single { app.appScope }
    single { get<Context>().let { context -> ApiHealth(localNetworkMissing = { LocalNetwork.isMissing(context) }) } }
    single { SessionStore(get()) }
    single { AccountStore(get()) }
    // Created at start, so the settings file is read in the background straight away.
    single(createdAtStart = true) { SettingsStore(get(), get()) }
    single { JellyfinClientFactory(get(), get(), BuildConfig.VERSION_NAME, get()) }
    single { ServerRepository(get()) }
    single { AuthRepository(get()) }
    single {
        SessionManager(
            factory = get(),
            store = get(),
            legacy = get(),
            health = get(),
            scope = get(),
            rowCache = get<RowCache>(),
            seriesTracks = get<EmberfinDatabase>().seriesTracks(),
            onProfileCleared = { key -> get<SettingsStore>().clearProfile(key) },
        )
    }
    single { LibraryRepository() }
    single { UserDataVersion() }
    single { EmberfinDatabase.create(get()) }
    single<RowCache> { RoomRowCache(get<EmberfinDatabase>().screenCache()) }
    single { PreviewPlayer(get()) }
    single { SeriesTracks(get<EmberfinDatabase>().seriesTracks()) }
    single { PlaybackErrorLog(File(get<Context>().noBackupFilesDir, PlaybackErrorLog.FILE_NAME)) }
    single { RemoteControl(get(), get(), get()) }
    single(createdAtStart = true) { WatchNext(get(), get(), get(), get(), get(), get()) }
    single { ThemeMusic(get(), get(), get()) }

    viewModel { ProfilesViewModel(get(), get(), get(), get()) }
    viewModel { AddProfileViewModel(get(), get(), get(), get()) }
    viewModel { MainViewModel(get(), get<SessionManager>().require(), get()) }
    viewModel { HomeViewModel(get(), get<SessionManager>().require(), get(), get(), get(), get(), get()) }
    viewModel { (tab: Tab) -> LibraryTabViewModel(get(), get<SessionManager>().require(), get(), get(), tab) }
    viewModel { p -> GridViewModel(get(), get<SessionManager>().require(), get(), p.get<GridKind>(), p.getOrNull<FolderRoute>()) }
    viewModel { (itemId: String) -> DetailsViewModel(get(), get<SessionManager>().require(), get(), itemId) }
    viewModel { (personId: String) -> PersonViewModel(get(), get<SessionManager>().require(), personId) }
    viewModel { SearchViewModel(get(), get<SessionManager>().require()) }
    viewModel { SettingsViewModel(get(), get(), get(), get<SessionManager>().require(), get(), get()) }
    viewModel { HomeRowsViewModel(get(), get<SessionManager>().require()) }
    viewModel { DiagnosticsViewModel(get(), get<SessionManager>().require(), get(), get(), get()) }
}
