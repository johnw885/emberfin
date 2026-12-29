package com.johnw.emberfin.diagnostics

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.zxing.common.BitMatrix
import com.johnw.emberfin.BuildConfig
import com.johnw.emberfin.data.ActiveSession
import com.johnw.emberfin.data.ApiHealth
import com.johnw.emberfin.player.PlayerViewModel
import com.johnw.emberfin.settings.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.sdk.api.client.extensions.systemApi

/** What the Diagnostics screen shows: the report, and the QR code of its bug-form link (null if it can't be drawn). */
data class DiagnosticsState(val text: String, val qr: BitMatrix?)

/** Collects the facts once, when the screen opens. Nothing leaves the device but the question for the server's version. */
class DiagnosticsViewModel(
    private val context: Context,
    private val session: ActiveSession,
    private val settings: SettingsStore,
    private val health: ApiHealth,
    private val errors: PlaybackErrorLog,
) : ViewModel() {
    private val _state = MutableStateFlow<DiagnosticsState?>(null)
    /** Null while the facts are read. */
    val state: StateFlow<DiagnosticsState?> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            _state.value = withContext(Dispatchers.IO) {
                // A server that's down is a likely reason to be here: don't wait long for it.
                val version = withTimeoutOrNull(SERVER_WAIT_MS) {
                    runCatching { session.api.systemApi.getPublicSystemInfo().content.version }.getOrNull()
                }
                val report = DiagnosticsReport(facts(version))
                DiagnosticsState(report.text, runCatching { QrCode.encode(report.link()) }.getOrNull())
            }
        }
    }

    private fun facts(serverVersion: String?): DiagnosticsFacts {
        val s = settings.snapshot(session.account.key)
        val mode = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.mode
        return DiagnosticsFacts(
            appVersion = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            buildType = BuildConfig.BUILD_TYPE,
            maker = Build.MANUFACTURER,
            model = Build.MODEL,
            androidVersion = Build.VERSION.RELEASE,
            apiLevel = Build.VERSION.SDK_INT,
            abis = Build.SUPPORTED_ABIS.toList(),
            display = mode?.let { DisplayFacts(it.physicalWidth, it.physicalHeight, it.refreshRate) },
            capabilities = PlayerViewModel.refreshCapabilities(context),
            audioOutputMode = s.audioOutputMode,
            manualCodecs = s.passthroughCodecs,
            ffmpegAvailable = PlayerViewModel.isFfmpegLibraryAvailable(),
            ffmpegEnabled = s.ffmpegAudioEnabled,
            frameRateMode = s.frameRateMode,
            maxBitrate = s.maxBitrate,
            serverVersion = serverVersion,
            https = session.account.serverUrl.startsWith("https://", ignoreCase = true),
            lastProblem = health.lastProblem.value,
            errors = errors.recent(),
        )
    }

    private companion object {
        const val SERVER_WAIT_MS = 5_000L
    }
}
