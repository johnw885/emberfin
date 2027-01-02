package com.johnw.emberfin.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.johnw.emberfin.data.ProfileLock
import com.johnw.emberfin.nav.AppNavigator
import com.johnw.emberfin.playback.AudioOutputMode
import com.johnw.emberfin.playback.PassthroughCodecs
import com.johnw.emberfin.profiles.ChangeServerDialog
import com.johnw.emberfin.profiles.PinPad
import com.johnw.emberfin.ui.ChoiceDialog
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/** A list dialog that's open: its title, labels, the current index and what picking does. */
private data class OpenChoice(val title: String, val labels: List<String>, val selected: Int, val onPick: (Int) -> Unit)

/** Opens the list of [options] for a setting; picking one saves it. */
private class Picker(private val vm: SettingsViewModel, private val show: (OpenChoice?) -> Unit) {
    fun <T> pick(title: String, options: List<Option<T>>, current: T, apply: (AppSettings, T) -> AppSettings) =
        show(
            OpenChoice(title, options.map { it.label }, options.indexOfFirst { it.value == current }) { i ->
                vm.update { apply(it, options[i].value) }
                show(null)
            },
        )
}

/**
 * Settings: categories on the left, their rows on the right (see [SettingsPanes]). OK on a row
 * either flips an on/off setting or opens a list of choices. Changes are saved at once and the
 * player picks them up the next time it opens.
 */
@Composable
fun SettingsScreen(nav: AppNavigator, vm: SettingsViewModel = koinViewModel()) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val server by vm.server.collectAsStateWithLifecycle()
    var choice by remember { mutableStateOf<OpenChoice?>(null) }
    var approving by remember { mutableStateOf(false) }
    var changingServer by remember { mutableStateOf(false) }
    val lock by vm.lock.collectAsStateWithLifecycle()
    var deletePin by remember { mutableStateOf<DeletePinPrompt?>(null) }
    val scope = rememberCoroutineScope()
    var category by rememberSaveable { mutableStateOf(SettingsCategory.Profile) }
    // Back from a screen opened here: the focus returns to its row.
    val openedRow = rememberSaveable { mutableStateOf<String?>(null) }
    val returning = remember { openedRow.value != null }
    val picker = remember(vm) { Picker(vm) { choice = it } }
    val userName = vm.account.userName.ifBlank { "this profile" }

    SettingsPanes(
        selected = category, onSelect = { category = it }, onBack = nav::back, returning = returning,
        scopeLine = {
            when (it) {
                SettingsCategory.Profile -> "Who's signed in, and how"
                SettingsCategory.PictureSound -> EVERYONE
                SettingsCategory.About -> null
                else -> "Only for $userName"
            }
        },
    ) { open ->
        when (open) {
            SettingsCategory.Profile -> ProfileSettings(
                vm, server, nav, openedRow,
                onApprove = { approving = true },
                onChangeServer = { changingServer = true },
                onSignOut = {
                    choice = OpenChoice("Sign out of ${vm.account.userName} on this TV?", listOf("Sign out", "Cancel"), 1) { i ->
                        choice = null
                        if (i == 0) scope.launch {
                            val others = vm.signOut()
                            if (others) nav.profilesFresh() else nav.signInFresh()
                        }
                    }
                },
            )
            SettingsCategory.PictureSound -> PictureSoundSettings(s, vm, picker)
            SettingsCategory.Playback -> PlaybackCategory(s, vm, picker)
            SettingsCategory.Subtitles -> SubtitleSettings(s, vm, picker)
            SettingsCategory.Home -> HomeSettings(s, vm, nav, openedRow)
            SettingsCategory.Deleting -> DeleteSettings(vm, lock) {
                deletePin = if (lock.hasDeletePin) DeletePinPrompt.Unlock else DeletePinPrompt.New()
            }
            SettingsCategory.About -> AboutSection(vm, server, nav, openedRow) { title, labels, selected, onPick ->
                choice = OpenChoice(title, labels, selected) { i -> choice = null; onPick(i) }
            }
        }
    }

    choice?.let { c -> ChoiceDialog(c.title, c.labels, c.selected, onPick = c.onPick, onDismiss = { choice = null }) }
    deletePin?.let { p -> DeletePinDialogs(p, lock, vm::tryDeletePin, vm::setDeletePin, show = { deletePin = it }) }
    if (changingServer) {
        ChangeServerDialog(
            serverName = server.name,
            currentUrl = vm.account.serverUrl,
            onSave = vm::changeServer,
            onDone = { changingServer = false; nav.main() },
            onDismiss = { changingServer = false },
        )
    }
    if (approving) {
        PinPad(
            title = "Sign in another device",
            subtitle = "Enter the code that Quick Connect shows on the phone or browser. It signs in as ${vm.account.userName}.",
            length = QUICK_CONNECT_CODE_LENGTH,
            masked = false,
            success = "Approved",
            onComplete = vm::approveQuickConnect,
            onDismiss = { approving = false },
        )
    }
}

/** Jellyfin's Quick Connect codes are six digits. */
private const val QUICK_CONNECT_CODE_LENGTH = 6

private const val EVERYONE = "For everyone on this TV"

@Composable
private fun ProfileSettings(
    vm: SettingsViewModel,
    server: ServerLine,
    nav: AppNavigator,
    openedRow: MutableState<String?>,
    onApprove: () -> Unit,
    onChangeServer: () -> Unit,
    onSignOut: () -> Unit,
) {
    SettingsCard {
        ScreenRow("Signed in as ${vm.account.userName}", openedRow, nav::profiles, value = "Switch profile")
        ScreenRow("Kids profiles and PINs", openedRow, nav::profiles, value = "Manage profiles", hint = "On the profile picker")
        ScreenRow("Add a profile", openedRow, nav::addProfile)
    }
    SettingsCard {
        SettingRow(
            "Sign in another device", value = "Enter a code", opens = true,
            hint = "Enter the Quick Connect code shown on the phone or browser", onClick = onApprove,
        )
        // Never shows the address, so Settings stays safe to screenshot.
        SettingRow(
            "Change the server's address", value = server.name, opens = true,
            hint = "When your server moved; profiles and settings are kept", onClick = onChangeServer,
        )
        SettingRow("Sign out of ${vm.account.userName}", value = null, onClick = onSignOut)
    }
}

@Composable
private fun PictureSoundSettings(s: AppSettings, vm: SettingsViewModel, picker: Picker) {
    fun codecs(change: (PassthroughCodecs) -> PassthroughCodecs) = vm.update { it.copy(passthroughCodecs = change(it.passthroughCodecs)) }
    fun toggleAtmos(now: (AppSettings) -> Boolean) = vm.update {
        val next = !now(it)
        it.copy(preferAtmos = next, passthroughCodecs = it.passthroughCodecs.copy(atmos = next))
    }
    SettingsCard("Picture") {
        SettingRow("Maximum streaming quality", SettingsOptions.bitrateLabel(s.maxBitrate), opens = true) {
            picker.pick("Maximum streaming quality", SettingsOptions.bitrates, s.maxBitrate) { a, v -> a.copy(maxBitrate = v) }
        }
        SettingRow("Match the video's frame rate", SettingsOptions.label(SettingsOptions.frameRates, s.frameRateMode), opens = true) {
            picker.pick("Match the video's frame rate", SettingsOptions.frameRates, s.frameRateMode) { a, v -> a.copy(frameRateMode = v) }
        }
    }
    SettingsCard("Sound") {
        SettingRow(
            "Audio output", SettingsOptions.label(SettingsOptions.audioOutputModes, s.audioOutputMode), opens = true,
            hint = SettingsOptions.audioOutputHint(s.audioOutputMode),
        ) {
            picker.pick("Audio output", SettingsOptions.audioOutputModes, s.audioOutputMode) { a, v -> a.copy(audioOutputMode = v) }
        }
        if (s.audioOutputMode == AudioOutputMode.MANUAL) {
            val c = s.passthroughCodecs
            SwitchRow("Passthrough: AC-3 (Dolby Digital)", c.ac3) { codecs { it.copy(ac3 = !it.ac3) } }
            SwitchRow("Passthrough: E-AC-3 (Dolby Digital Plus)", c.eac3) { codecs { it.copy(eac3 = !it.eac3) } }
            SwitchRow("Passthrough: Dolby Atmos (E-AC-3 JOC)", c.atmos) { toggleAtmos { it.passthroughCodecs.atmos } }
            SwitchRow("Passthrough: DTS", c.dts) { codecs { it.copy(dts = !it.dts) } }
            SwitchRow("Passthrough: DTS-HD / DTS:X", c.dtsHd) { codecs { it.copy(dtsHd = !it.dtsHd) } }
            SwitchRow("Passthrough: Dolby TrueHD", c.trueHd) { codecs { it.copy(trueHd = !it.trueHd) } }
        }
        if (s.audioOutputMode == AudioOutputMode.AUTO || s.audioOutputMode == AudioOutputMode.DECODE_PCM) {
            SwitchRow(
                "On-TV audio decoding (FFmpeg)", s.ffmpegAudioEnabled,
                hint = "Decodes DTS, TrueHD and FLAC on this TV instead of transcoding on the server",
            ) { vm.update { it.copy(ffmpegAudioEnabled = !it.ffmpegAudioEnabled) } }
        }
        SwitchRow("Prefer Dolby Atmos", s.preferAtmos, hint = "Picks an Atmos track over plain surround when both exist") {
            toggleAtmos { it.preferAtmos }
        }
    }
}

@Composable
private fun PlaybackCategory(s: AppSettings, vm: SettingsViewModel, picker: Picker) {
    SettingsCard {
        SwitchRow("Autoplay the next episode or film", s.autoplayNext) { vm.update { it.copy(autoplayNext = !it.autoplayNext) } }
        SwitchRow("Ask \"Are you still watching?\"", s.stillWatching, hint = "After 3 episodes or 2 hours without pressing anything") {
            vm.update { it.copy(stillWatching = !it.stillWatching) }
        }
    }
    SettingsCard("Skipping") {
        AppSettings.SEGMENT_TYPES.forEach { type ->
            val options = SettingsOptions.segmentOptions(type)
            val current = s.segmentActions[type] ?: options.first().value
            val title = SettingsOptions.segmentTitle(type)
            SettingRow(title, SettingsOptions.label(options, current), opens = true) {
                picker.pick(title, options, current) { a, v -> a.copy(segmentActions = a.segmentActions + (type to v)) }
            }
        }
    }
}

@Composable
private fun SubtitleSettings(s: AppSettings, vm: SettingsViewModel, picker: Picker) {
    SettingsCard {
        SettingRow("Subtitle size", SettingsOptions.label(SettingsOptions.subtitleSizes, s.subtitleScale) { "${(it * 100).toInt()} %" }, opens = true) {
            picker.pick("Subtitle size", SettingsOptions.subtitleSizes, s.subtitleScale) { a, v -> a.copy(subtitleScale = v) }
        }
        SwitchRow("Dark background behind subtitles", s.subtitleBackground) { vm.update { it.copy(subtitleBackground = !it.subtitleBackground) } }
        SwitchRow(
            "Burn in styled (ASS) subtitles", s.burnInStyledSubtitles,
            hint = "The server must convert the video: HDR can be lost and 4K can stutter",
        ) { vm.update { it.copy(burnInStyledSubtitles = !it.burnInStyledSubtitles) } }
    }
}

@Composable
private fun HomeSettings(s: AppSettings, vm: SettingsViewModel, nav: AppNavigator, openedRow: MutableState<String?>) {
    SettingsCard {
        ScreenRow(
            "Home rows", openedRow, nav::homeRows,
            value = if (s.homeRows.isDefault) "Default" else "Customized", hint = "Which rows Home shows, and in what order",
        )
        SwitchRow("Play trailers on the billboard", s.billboardTrailers, hint = "Muted, after a few seconds on a title") {
            vm.update { it.copy(billboardTrailers = !it.billboardTrailers) }
        }
        SwitchRow("Theme music on title pages", s.themeMusic, hint = "The show's or film's theme song, quietly, when the server has one") {
            vm.update { it.copy(themeMusic = !it.themeMusic) }
        }
        SwitchRow("Spoiler-free mode", s.spoilerFree, hint = "Hides the picture and synopsis of episodes you haven't started") {
            vm.update { it.copy(spoilerFree = !it.spoilerFree) }
        }
    }
    SettingsCard(EVERYONE) {
        SwitchRow("Show in Google TV's Continue watching", s.watchNext, hint = "Google TV only shows partner apps there") {
            vm.update { it.copy(watchNext = !it.watchNext) }
        }
    }
}

@Composable
private fun DeleteSettings(vm: SettingsViewModel, lock: ProfileLock, onPin: () -> Unit) {
    SettingsCard {
        SwitchRow(
            "Allow deleting", lock.allowDelete,
            hint = "Adds Delete to title pages and the hold-OK menu. Files are removed from the server for good.",
        ) { vm.toggleAllowDelete() }
        if (lock.allowDelete) {
            SwitchRow("Ask for a PIN before deleting", lock.hasDeletePin, hint = "Its own PIN, not the one that opens the profile", onToggle = onPin)
        }
    }
}
