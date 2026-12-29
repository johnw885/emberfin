package com.johnw.emberfin.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.johnw.emberfin.home.HomeRowGroup
import com.johnw.emberfin.home.HomeRowPrefs
import com.johnw.emberfin.playback.AudioOutputMode
import com.johnw.emberfin.playback.FrameRateMode
import com.johnw.emberfin.playback.PassthroughCodecs
import com.johnw.emberfin.playback.PlaybackSettings
import com.johnw.emberfin.playback.SegmentAction
import com.johnw.emberfin.playback.TimingRange
import android.util.Log
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.jellyfin.sdk.model.api.MediaSegmentType

/**
 * Every user setting, as one profile sees it. No secrets, so DataStore `emberfin_settings` may be
 * backed up. Two kinds of field:
 * - **This TV** ([maxBitrate], [preferAtmos], [audioOutputMode], [passthroughCodecs],
 *   [ffmpegAudioEnabled], [frameRateMode], [watchNext], [audioDelayMs]): about the TV, the network and the
 *   sound system, so one value for everybody, stored under the plain key.
 * - **Per profile** (the rest, see [Keys.PROFILE]): taste. Stored under `p/<profile key>/<key>`
 *   and, until a profile changes one, falling back to the plain key (the value from before
 *   settings were split), so every profile starts from the old settings without a migration.
 */
data class AppSettings(
    // This TV
    val maxBitrate: Int = PlaybackSettings.DEFAULT_MAX_BITRATE,
    val preferAtmos: Boolean = true,
    val audioOutputMode: AudioOutputMode = AudioOutputMode.AUTO,
    val passthroughCodecs: PassthroughCodecs = PassthroughCodecs(),
    val ffmpegAudioEnabled: Boolean = true,
    val frameRateMode: FrameRateMode = FrameRateMode.SEAMLESS,
    /** Publish Continue Watching / Next Up to Google TV's "Continue watching" row (Google TV shows only partner apps there). */
    val watchNext: Boolean = false,
    /** Sound later than the picture (negative: earlier), set in the player to make up for the TV or receiver. */
    val audioDelayMs: Int = 0,
    // Per profile
    val segmentActions: Map<MediaSegmentType, SegmentAction> = PlaybackSettings.DEFAULT_SEGMENT_ACTIONS,
    val autoplayNext: Boolean = true,
    /** "Are you still watching?" after 3 episodes or 2 hours without input (the prompt itself is Session 5b). */
    val stillWatching: Boolean = true,
    val subtitleScale: Float = 1f,
    val subtitleBackground: Boolean = true,
    /** The server draws ASS/SSA subtitles into the picture, with all their styling. */
    val burnInStyledSubtitles: Boolean = false,
    /** Muted trailers on the billboard (Session 5a plays them). */
    val billboardTrailers: Boolean = true,
    /** The title's theme song, quietly, on series and movie pages. */
    val themeMusic: Boolean = true,
    /** Home's seasonal rows: Christmas Movies and Halloween Movies (see [com.johnw.emberfin.data.Seasons]). */
    val seasonalRows: Boolean = true,
    /** Home's rows from the top; empty = the default mix. Read and change them through [homeRows]. */
    val homeRowOrder: List<HomeRowGroup> = emptyList(),
    /** The rows hidden on Home, except the seasonal ones ([seasonalRows], which is older). */
    val homeRowsHidden: Set<HomeRowGroup> = emptySet(),
    /** Hide the picture and synopsis of episodes that weren't started yet (see [com.johnw.emberfin.ui.SpoilerGuard]). */
    val spoilerFree: Boolean = false,
) {
    /** How Home is arranged, with [seasonalRows] as one of the hidden rows. */
    val homeRows: HomeRowPrefs
        get() = HomeRowPrefs(homeRowOrder, if (seasonalRows) homeRowsHidden else homeRowsHidden + HomeRowGroup.Seasonal)

    fun withHomeRows(rows: HomeRowPrefs) = copy(
        homeRowOrder = rows.order,
        homeRowsHidden = rows.hidden - HomeRowGroup.Seasonal,
        seasonalRows = rows.shows(HomeRowGroup.Seasonal),
    )

    fun playback() = PlaybackSettings(
        maxStreamingBitrate = maxBitrate,
        preferAtmos = preferAtmos,
        autoplayNext = autoplayNext,
        segmentActions = segmentActions,
        frameRateMode = frameRateMode,
        subtitleScale = subtitleScale,
        subtitleBackground = subtitleBackground,
        audioOutputMode = audioOutputMode,
        passthroughCodecs = passthroughCodecs,
        ffmpegAudioEnabled = ffmpegAudioEnabled,
        audioDelayMs = audioDelayMs,
        burnInStyledSubtitles = burnInStyledSubtitles,
    )

    companion object {
        /** The segment types the settings screen offers, in display order. */
        val SEGMENT_TYPES = listOf(MediaSegmentType.INTRO, MediaSegmentType.RECAP, MediaSegmentType.PREVIEW, MediaSegmentType.COMMERCIAL, MediaSegmentType.OUTRO)

        /** The settings [profile] sees (null: the plain keys, as before the split). */
        fun read(p: Preferences, profile: String? = null): AppSettings {
            val d = AppSettings()
            fun <T> mine(key: Preferences.Key<T>, scoped: (Preferences.Key<T>, String) -> Preferences.Key<T>): T? =
                profile?.let { p[scoped(key, it)] } ?: p[key]
            val preferAtmos = p[Keys.PREFER_ATMOS] ?: d.preferAtmos
            return AppSettings(
                maxBitrate = p[Keys.MAX_BITRATE]?.takeIf { it > 0 } ?: d.maxBitrate,
                preferAtmos = preferAtmos,
                audioOutputMode = p[Keys.AUDIO_OUTPUT_MODE]?.let { v -> AudioOutputMode.entries.firstOrNull { it.name == v } } ?: d.audioOutputMode,
                passthroughCodecs = PassthroughCodecs(
                    ac3 = p[Keys.PASSTHROUGH_AC3] ?: d.passthroughCodecs.ac3,
                    eac3 = p[Keys.PASSTHROUGH_EAC3] ?: d.passthroughCodecs.eac3,
                    atmos = p[Keys.PASSTHROUGH_ATMOS] ?: preferAtmos,
                    dts = p[Keys.PASSTHROUGH_DTS] ?: d.passthroughCodecs.dts,
                    dtsHd = p[Keys.PASSTHROUGH_DTS_HD] ?: d.passthroughCodecs.dtsHd,
                    trueHd = p[Keys.PASSTHROUGH_TRUEHD] ?: d.passthroughCodecs.trueHd,
                ),
                ffmpegAudioEnabled = p[Keys.FFMPEG_AUDIO_ENABLED] ?: d.ffmpegAudioEnabled,
                frameRateMode = p[Keys.FRAME_RATE]?.let { v -> FrameRateMode.entries.firstOrNull { it.name == v } } ?: d.frameRateMode,
                watchNext = p[Keys.WATCH_NEXT] ?: d.watchNext,
                audioDelayMs = p[Keys.AUDIO_DELAY]?.let(TimingRange.AUDIO_DELAY::clean) ?: d.audioDelayMs,
                segmentActions = SEGMENT_TYPES.associateWith { type ->
                    mine(Keys.segment(type), Keys::scopedString)?.let { v -> SegmentAction.entries.firstOrNull { it.name == v } }
                        ?: d.segmentActions[type] ?: SegmentAction.IGNORE
                },
                autoplayNext = mine(Keys.AUTOPLAY_NEXT, Keys::scopedBoolean) ?: d.autoplayNext,
                stillWatching = mine(Keys.STILL_WATCHING, Keys::scopedBoolean) ?: d.stillWatching,
                subtitleScale = mine(Keys.SUBTITLE_SCALE, Keys::scopedFloat) ?: d.subtitleScale,
                subtitleBackground = mine(Keys.SUBTITLE_BACKGROUND, Keys::scopedBoolean) ?: d.subtitleBackground,
                burnInStyledSubtitles = mine(Keys.BURN_IN_STYLED_SUBTITLES, Keys::scopedBoolean) ?: d.burnInStyledSubtitles,
                billboardTrailers = mine(Keys.BILLBOARD_TRAILERS, Keys::scopedBoolean) ?: d.billboardTrailers,
                themeMusic = mine(Keys.THEME_MUSIC, Keys::scopedBoolean) ?: d.themeMusic,
                seasonalRows = mine(Keys.SEASONAL_ROWS, Keys::scopedBoolean) ?: d.seasonalRows,
                homeRowOrder = mine(Keys.HOME_ROW_ORDER, Keys::scopedString)?.let(::rowGroups) ?: d.homeRowOrder,
                homeRowsHidden = mine(Keys.HOME_ROWS_HIDDEN, Keys::scopedString)?.let(::rowGroups)?.toSet() ?: d.homeRowsHidden,
                spoilerFree = mine(Keys.SPOILER_FREE, Keys::scopedBoolean) ?: d.spoilerFree,
            )
        }

        /** Stored as "resume,nextup,…"; ids this version doesn't know are skipped. */
        private fun rowGroups(stored: String): List<HomeRowGroup> = stored.split(',').mapNotNull(HomeRowGroup::fromId).distinct()
        private fun stored(groups: Collection<HomeRowGroup>): String = groups.joinToString(",") { it.id }

        /** True when [profile] (or shared preferences) explicitly customized subtitle scale or background. */
        fun hasCustomSubtitles(p: Preferences, profile: String? = null): Boolean {
            val hasScale = (profile != null && Keys.scopedFloat(Keys.SUBTITLE_SCALE, profile) in p) || Keys.SUBTITLE_SCALE in p
            val hasBg = (profile != null && Keys.scopedBoolean(Keys.SUBTITLE_BACKGROUND, profile) in p) || Keys.SUBTITLE_BACKGROUND in p
            return hasScale || hasBg
        }

        /**
         * Writes [s]: the TV fields always under the plain keys, the profile fields under
         * [profile]'s keys (plain keys when null). Only values that differ from what [profile]
         * already sees are written, so a profile's untouched settings keep following the old
         * shared value.
         */
        fun write(p: MutablePreferences, s: AppSettings, profile: String? = null) {
            val before = read(p, profile)
            fun <T> mine(key: Preferences.Key<T>, scoped: (Preferences.Key<T>, String) -> Preferences.Key<T>, value: T, old: T?) {
                if (profile == null) {
                    if (value != old || key in p) p[key] = value
                } else if (value != old) {
                    p[scoped(key, profile)] = value
                }
            }
            p[Keys.MAX_BITRATE] = s.maxBitrate
            p[Keys.PREFER_ATMOS] = s.preferAtmos
            p[Keys.AUDIO_OUTPUT_MODE] = s.audioOutputMode.name
            p[Keys.PASSTHROUGH_AC3] = s.passthroughCodecs.ac3
            p[Keys.PASSTHROUGH_EAC3] = s.passthroughCodecs.eac3
            p[Keys.PASSTHROUGH_ATMOS] = s.passthroughCodecs.atmos
            p[Keys.PASSTHROUGH_DTS] = s.passthroughCodecs.dts
            p[Keys.PASSTHROUGH_DTS_HD] = s.passthroughCodecs.dtsHd
            p[Keys.PASSTHROUGH_TRUEHD] = s.passthroughCodecs.trueHd
            p[Keys.FFMPEG_AUDIO_ENABLED] = s.ffmpegAudioEnabled
            p[Keys.FRAME_RATE] = s.frameRateMode.name
            p[Keys.WATCH_NEXT] = s.watchNext
            p[Keys.AUDIO_DELAY] = s.audioDelayMs
            s.segmentActions.forEach { (type, action) -> mine(Keys.segment(type), Keys::scopedString, action.name, before.segmentActions[type]?.name) }
            mine(Keys.AUTOPLAY_NEXT, Keys::scopedBoolean, s.autoplayNext, before.autoplayNext)
            mine(Keys.STILL_WATCHING, Keys::scopedBoolean, s.stillWatching, before.stillWatching)
            mine(Keys.SUBTITLE_SCALE, Keys::scopedFloat, s.subtitleScale, before.subtitleScale)
            mine(Keys.SUBTITLE_BACKGROUND, Keys::scopedBoolean, s.subtitleBackground, before.subtitleBackground)
            mine(Keys.BURN_IN_STYLED_SUBTITLES, Keys::scopedBoolean, s.burnInStyledSubtitles, before.burnInStyledSubtitles)
            mine(Keys.BILLBOARD_TRAILERS, Keys::scopedBoolean, s.billboardTrailers, before.billboardTrailers)
            mine(Keys.THEME_MUSIC, Keys::scopedBoolean, s.themeMusic, before.themeMusic)
            mine(Keys.SEASONAL_ROWS, Keys::scopedBoolean, s.seasonalRows, before.seasonalRows)
            mine(Keys.HOME_ROW_ORDER, Keys::scopedString, stored(s.homeRowOrder), stored(before.homeRowOrder))
            mine(Keys.HOME_ROWS_HIDDEN, Keys::scopedString, stored(s.homeRowsHidden), stored(before.homeRowsHidden))
            mine(Keys.SPOILER_FREE, Keys::scopedBoolean, s.spoilerFree, before.spoilerFree)
        }

        /** Removes every per-profile key belonging to [profileKey]. */
        fun clearProfile(p: MutablePreferences, profileKey: String) {
            val prefix = Keys.profilePrefix(profileKey)
            p.asMap().keys.filter { it.name.startsWith(prefix) }.forEach { p.remove(it) }
        }
    }

    object Keys {
        /** Same name and type as Session 2's SharedPreferences key, so the migration carries it over. */
        val MAX_BITRATE = intPreferencesKey("max_bitrate")
        val PREFER_ATMOS = booleanPreferencesKey("prefer_atmos")
        val AUDIO_OUTPUT_MODE = stringPreferencesKey("audio_output_mode")
        val PASSTHROUGH_AC3 = booleanPreferencesKey("passthrough_ac3")
        val PASSTHROUGH_EAC3 = booleanPreferencesKey("passthrough_eac3")
        val PASSTHROUGH_ATMOS = booleanPreferencesKey("passthrough_atmos")
        val PASSTHROUGH_DTS = booleanPreferencesKey("passthrough_dts")
        val PASSTHROUGH_DTS_HD = booleanPreferencesKey("passthrough_dts_hd")
        val PASSTHROUGH_TRUEHD = booleanPreferencesKey("passthrough_truehd")
        val FFMPEG_AUDIO_ENABLED = booleanPreferencesKey("ffmpeg_audio_enabled")
        val FRAME_RATE = stringPreferencesKey("frame_rate_mode")
        val WATCH_NEXT = booleanPreferencesKey("watch_next")
        val AUDIO_DELAY = intPreferencesKey("audio_delay_ms")
        val AUTOPLAY_NEXT = booleanPreferencesKey("autoplay_next")
        val STILL_WATCHING = booleanPreferencesKey("still_watching")
        val SUBTITLE_SCALE = floatPreferencesKey("subtitle_scale")
        val SUBTITLE_BACKGROUND = booleanPreferencesKey("subtitle_background")
        val BURN_IN_STYLED_SUBTITLES = booleanPreferencesKey("burn_in_styled_subtitles")
        val BILLBOARD_TRAILERS = booleanPreferencesKey("billboard_trailers")
        val THEME_MUSIC = booleanPreferencesKey("theme_music")
        val SEASONAL_ROWS = booleanPreferencesKey("seasonal_rows")
        val HOME_ROW_ORDER = stringPreferencesKey("home_row_order")
        val HOME_ROWS_HIDDEN = stringPreferencesKey("home_rows_hidden")
        val SPOILER_FREE = booleanPreferencesKey("spoiler_free")
        fun segment(type: MediaSegmentType) = stringPreferencesKey("segment_${type.name.lowercase()}")

        /** The per-profile keys (the TV-wide ones are stored at top level). */
        val PROFILE: List<Preferences.Key<*>> =
            listOf(AUTOPLAY_NEXT, STILL_WATCHING, SUBTITLE_SCALE, SUBTITLE_BACKGROUND, BURN_IN_STYLED_SUBTITLES, BILLBOARD_TRAILERS, THEME_MUSIC, SEASONAL_ROWS, HOME_ROW_ORDER, HOME_ROWS_HIDDEN, SPOILER_FREE) + SEGMENT_TYPES.map(::segment)

        fun profilePrefix(profile: String): String = "p/$profile/"

        fun scopedBoolean(key: Preferences.Key<Boolean>, profile: String): Preferences.Key<Boolean> =
            booleanPreferencesKey("${profilePrefix(profile)}${key.name}")

        fun scopedFloat(key: Preferences.Key<Float>, profile: String): Preferences.Key<Float> =
            floatPreferencesKey("${profilePrefix(profile)}${key.name}")

        fun scopedString(key: Preferences.Key<String>, profile: String): Preferences.Key<String> =
            stringPreferencesKey("${profilePrefix(profile)}${key.name}")

        fun scopedInt(key: Preferences.Key<Int>, profile: String): Preferences.Key<Int> =
            intPreferencesKey("${profilePrefix(profile)}${key.name}")
    }
}

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "emberfin_settings",
    // Session 2 kept the quality cap in SharedPreferences `emberfin_playback`.
    produceMigrations = { context -> listOf(SharedPreferencesMigration(context, "emberfin_playback")) },
)

/**
 * Settings on disk, as one profile sees them (profile key = [com.johnw.emberfin.data.Account.key];
 * null = the shared values only, e.g. for adb debug intents that change TV-wide fields). Screens
 * observe [settings]; the player takes a [snapshot] when it opens.
 *
 * The file is read once, off the main thread, as soon as the app starts ([scope]), and kept in
 * memory: [snapshot] never touches the disk. MainActivity shows nothing until [ready], a few
 * milliseconds on a cold start, so every screen finds the settings loaded.
 */
class SettingsStore(context: Context, scope: CoroutineScope) {
    private val store = context.applicationContext.settingsDataStore
    private val current: StateFlow<Preferences?> = store.data.stateIn(scope, SharingStarted.Eagerly, null)

    /** True once the settings are in memory. */
    val ready: Flow<Boolean> = current.map { it != null }.distinctUntilChanged()

    fun settings(profileKey: String?): Flow<AppSettings> =
        store.data.map { AppSettings.read(it, profileKey) }.distinctUntilChanged()

    /** The current settings, from memory (never blocks: defaults if they somehow haven't loaded yet). */
    fun snapshot(profileKey: String?): AppSettings {
        val p = current.value ?: emptyPreferences().also { Log.w("SettingsStore", "Settings read before they loaded; using defaults") }
        return AppSettings.read(p, profileKey)
    }

    fun hasCustomSubtitles(profileKey: String?): Boolean {
        val p = current.value ?: return false
        return AppSettings.hasCustomSubtitles(p, profileKey)
    }

    suspend fun update(profileKey: String?, change: (AppSettings) -> AppSettings) {
        store.edit { p -> AppSettings.write(p, change(AppSettings.read(p, profileKey)), profileKey) }
    }

    suspend fun clearProfile(profileKey: String) {
        store.edit { p -> AppSettings.clearProfile(p, profileKey) }
    }
}
