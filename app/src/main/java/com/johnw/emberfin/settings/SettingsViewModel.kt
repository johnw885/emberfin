package com.johnw.emberfin.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.johnw.emberfin.BuildConfig
import com.johnw.emberfin.data.Account
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.ApiHealth
import com.johnw.emberfin.data.AuthRepository
import com.johnw.emberfin.data.PinGuard
import com.johnw.emberfin.data.ProfileLock
import com.johnw.emberfin.data.ServerRepository
import com.johnw.emberfin.data.SessionManager
import com.johnw.emberfin.playback.AudioOutputMode
import com.johnw.emberfin.playback.FrameRateMode
import com.johnw.emberfin.playback.PassthroughCodecs
import com.johnw.emberfin.playback.PlaybackSettings
import com.johnw.emberfin.playback.SegmentAction
import com.johnw.emberfin.profiles.ConnectError
import com.johnw.emberfin.profiles.changeServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.extensions.systemApi
import org.jellyfin.sdk.model.api.MediaSegmentType

/** One choice in a settings list: what's stored and what the viewer reads. */
data class Option<T>(val value: T, val label: String)

/** The option lists and labels the settings screen shows. Pure, so it's unit-tested. */
object SettingsOptions {
    val bitrates: List<Option<Int>> = PlaybackSettings.BITRATE_OPTIONS.map { bps ->
        Option(bps, if (bps == PlaybackSettings.DEFAULT_MAX_BITRATE) "Maximum (${bps / 1_000_000} Mbps)" else "${bps / 1_000_000} Mbps")
    }

    val frameRates = listOf(
        Option(FrameRateMode.OFF, "Off"),
        Option(FrameRateMode.SEAMLESS, "Seamless only"),
        Option(FrameRateMode.ALWAYS, "Always (screen may blank briefly)"),
    )

    val audioOutputModes = listOf(
        Option(AudioOutputMode.AUTO, "Automatic (TV / HDMI)"),
        Option(AudioOutputMode.OPTICAL_AC3, "Optical / ARC (AC-3 5.1)"),
        Option(AudioOutputMode.DECODE_PCM, "Decode on TV (PCM)"),
        Option(AudioOutputMode.MANUAL, "Manual passthrough"),
    )

    fun audioOutputHint(mode: AudioOutputMode): String = when (mode) {
        AudioOutputMode.AUTO -> "Uses HDMI/TV passthrough and decodes DTS / TrueHD on TV"
        AudioOutputMode.OPTICAL_AC3 -> "For optical S/PDIF or legacy ARC limited to AC-3 5.1"
        AudioOutputMode.DECODE_PCM -> "Decodes surround tracks on the TV instead of bitstream passthrough"
        AudioOutputMode.MANUAL -> "Choose exactly which compressed codecs to pass through"
    }

    fun passthroughSummary(codecs: PassthroughCodecs): String = buildList {
        if (codecs.ac3) add("AC-3")
        if (codecs.eac3) add("E-AC-3")
        if (codecs.allowsAtmos) add("Atmos")
        if (codecs.dts) add("DTS")
        if (codecs.dtsHd) add("DTS-HD")
        if (codecs.trueHd) add("TrueHD")
    }.ifEmpty { listOf("PCM only") }.joinToString(", ")

    val subtitleSizes: List<Option<Float>> = PlaybackSettings.SUBTITLE_SCALES.map { (label, scale) -> Option(scale, label) }

    fun segmentOptions(type: MediaSegmentType): List<Option<SegmentAction>> = when (type) {
        MediaSegmentType.OUTRO -> listOf(
            Option(SegmentAction.NEXT_UP, "Next-episode countdown"),
            Option(SegmentAction.SKIP_BUTTON, "Show a Skip button"),
            Option(SegmentAction.IGNORE, "Do nothing"),
        )
        else -> listOf(
            Option(SegmentAction.SKIP_BUTTON, "Show a Skip button"),
            Option(SegmentAction.AUTO_SKIP, "Skip automatically"),
            Option(SegmentAction.IGNORE, "Do nothing"),
        )
    }

    fun segmentTitle(type: MediaSegmentType): String = when (type) {
        MediaSegmentType.INTRO -> "Intros"
        MediaSegmentType.RECAP -> "Recaps"
        MediaSegmentType.PREVIEW -> "Previews"
        MediaSegmentType.COMMERCIAL -> "Commercials"
        MediaSegmentType.OUTRO -> "Credits"
        else -> type.name.lowercase().replaceFirstChar { it.uppercase() }
    }

    /** The label for [value], or the value itself when it isn't one of the [options] (an old or adb-set value). */
    fun <T> label(options: List<Option<T>>, value: T, fallback: (T) -> String = { it.toString() }): String =
        options.firstOrNull { it.value == value }?.label ?: fallback(value)

    fun bitrateLabel(bps: Int) = label(bitrates, bps) { "${it / 1_000_000.0} Mbps" }
}

/** What About shows of the server: its name and version. Never its address, so Settings is safe to screenshot. */
data class ServerLine(val name: String, val version: String?)

class SettingsViewModel(
    private val store: SettingsStore,
    private val sessions: SessionManager,
    private val auth: AuthRepository,
    val session: ActiveSession,
    private val servers: ServerRepository,
    private val health: ApiHealth,
) : ViewModel() {
    val account: Account = session.account
    /** This TV's settings plus [account]'s own. */
    val settings: StateFlow<AppSettings> = store.settings(account.key)
        .stateIn(viewModelScope, SharingStarted.Eagerly, store.snapshot(account.key))
    val appVersion: String = BuildConfig.VERSION_NAME
    val appBuild: String = AboutFormat.build(BuildConfig.VERSION_CODE, BuildConfig.BUILD_TYPE)

    private val _server = MutableStateFlow(ServerLine(account.serverName, null))
    val server: StateFlow<ServerLine> = _server.asStateFlow()

    init {
        viewModelScope.launch {
            val info = withContext(Dispatchers.IO) { runCatching { session.api.systemApi.getPublicSystemInfo().content }.getOrNull() }
            _server.value = ServerLine(
                name = info?.serverName?.takeIf { it.isNotBlank() } ?: account.serverName,
                version = info?.version,
            )
        }
    }

    fun update(change: (AppSettings) -> AppSettings) {
        viewModelScope.launch { store.update(account.key, change) }
    }

    /** The profile's own lock: whether it may delete titles, and the delete PIN. */
    val lock: StateFlow<ProfileLock> = sessions.lock(account).stateIn(viewModelScope, SharingStarted.Eagerly, ProfileLock())

    fun toggleAllowDelete() {
        viewModelScope.launch { sessions.updateLock(account) { it.copy(allowDelete = !it.allowDelete) } }
    }

    /** Sets the delete PIN; null removes it. */
    fun setDeletePin(pin: String?) {
        viewModelScope.launch { sessions.updateLock(account) { it.withDeletePin(pin) } }
    }

    suspend fun tryDeletePin(pin: String): PinGuard.Outcome = sessions.tryDeletePin(account, pin)

    /** Approves another device's Quick Connect code as this profile. Null when approved, else the error to show. */
    suspend fun approveQuickConnect(code: String): String? = auth.authorizeQuickConnect(session, code)?.message

    /** Moves this profile's server to a new address. Null when done (then go to Home), else what went wrong. */
    suspend fun changeServer(address: String): ConnectError? = changeServer(sessions, servers, health, account, address)

    /** Signs this profile out. Returns whether other profiles remain on the device. */
    suspend fun signOut(): Boolean {
        sessions.remove(account)
        return sessions.accounts.first().isNotEmpty()
    }
}
