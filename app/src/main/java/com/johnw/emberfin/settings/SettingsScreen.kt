package com.johnw.emberfin.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.johnw.emberfin.nav.AppNavigator
import com.johnw.emberfin.playback.AudioOutputMode
import com.johnw.emberfin.profiles.ChangeServerDialog
import com.johnw.emberfin.profiles.PinPad
import com.johnw.emberfin.ui.ChoiceDialog
import com.johnw.emberfin.ui.Dimens
import com.johnw.emberfin.ui.Emberfin
import com.johnw.emberfin.ui.EmberfinType
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/** A list dialog that's open: its title, labels, the current index and what picking does. */
private data class OpenChoice(val title: String, val labels: List<String>, val selected: Int, val onPick: (Int) -> Unit)

/**
 * Settings: one D-pad list in sections. A row shows its current value on the right; OK either
 * flips an on/off setting or opens a list of choices. Changes are saved at once and the player
 * picks them up the next time it opens.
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
    val first = remember { FocusRequester() }
    // Back from a screen opened here: the focus returns to its row instead of the top.
    val openedRow = rememberSaveable { mutableStateOf<String?>(null) }
    val returning = remember { openedRow.value != null }
    BackHandler { nav.back() }
    LaunchedEffect(Unit) { if (!returning) runCatching { first.requestFocus() } }

    fun <T> pick(title: String, options: List<Option<T>>, current: T, apply: (AppSettings, T) -> AppSettings) {
        choice = OpenChoice(title, options.map { it.label }, options.indexOfFirst { it.value == current }) { i ->
            vm.update { apply(it, options[i].value) }
            choice = null
        }
    }

    Column(Modifier.fillMaxSize().background(Emberfin.colors.background)) {
        Text(
            "Settings", style = EmberfinType.headline, color = Emberfin.colors.onBackground,
            modifier = Modifier.padding(start = Dimens.ScreenPadding, top = 36.dp, bottom = 6.dp),
        )
        LazyColumn(
            contentPadding = PaddingValues(start = Dimens.ScreenPadding, end = Dimens.ScreenPadding, top = 8.dp, bottom = 60.dp),
            modifier = Modifier.widthIn(max = 720.dp),
        ) {
            section("Profile")
            item {
                ScreenRow(
                    "Signed in as ${vm.account.userName}", openedRow, nav::profiles,
                    value = "Switch profile", modifier = Modifier.focusRequester(first),
                )
            }
            item { ScreenRow("Kids profiles and PINs", openedRow, nav::profiles, value = "Manage profiles", hint = "On the profile picker") }
            item { ScreenRow("Add a profile", openedRow, nav::addProfile) }
            item {
                SettingRow(
                    "Sign in another device", value = "Enter a code",
                    hint = "Enter the Quick Connect code shown on the phone or browser",
                ) { approving = true }
            }
            // Never shows the address, so Settings stays safe to screenshot.
            item { SettingRow("Change the server's address", value = server.name, hint = "When your server moved; profiles and settings are kept") { changingServer = true } }
            item {
                SettingRow("Sign out of ${vm.account.userName}", value = null) {
                    choice = OpenChoice("Sign out of ${vm.account.userName} on this TV?", listOf("Sign out", "Cancel"), 1) { i ->
                        choice = null
                        if (i == 0) scope.launch {
                            val others = vm.signOut()
                            if (others) nav.profilesFresh() else nav.signInFresh()
                        }
                    }
                }
            }

            section("This TV")
            item {
                SettingRow("Maximum streaming quality", SettingsOptions.bitrateLabel(s.maxBitrate)) {
                    pick("Maximum streaming quality", SettingsOptions.bitrates, s.maxBitrate) { a, v -> a.copy(maxBitrate = v) }
                }
            }
            item {
                SettingRow(
                    "Audio output",
                    SettingsOptions.label(SettingsOptions.audioOutputModes, s.audioOutputMode),
                    hint = SettingsOptions.audioOutputHint(s.audioOutputMode),
                ) {
                    pick("Audio output", SettingsOptions.audioOutputModes, s.audioOutputMode) { a, v ->
                        a.copy(audioOutputMode = v)
                    }
                }
            }
            if (s.audioOutputMode == AudioOutputMode.MANUAL) {
                item {
                    SettingRow("Passthrough: AC-3 (Dolby Digital)", onOff(s.passthroughCodecs.ac3)) {
                        vm.update { it.copy(passthroughCodecs = it.passthroughCodecs.copy(ac3 = !it.passthroughCodecs.ac3)) }
                    }
                }
                item {
                    SettingRow("Passthrough: E-AC-3 (Dolby Digital Plus)", onOff(s.passthroughCodecs.eac3)) {
                        vm.update { it.copy(passthroughCodecs = it.passthroughCodecs.copy(eac3 = !it.passthroughCodecs.eac3)) }
                    }
                }
                item {
                    SettingRow("Passthrough: Dolby Atmos (E-AC-3 JOC)", onOff(s.passthroughCodecs.atmos)) {
                        vm.update {
                            val next = !it.passthroughCodecs.atmos
                            it.copy(preferAtmos = next, passthroughCodecs = it.passthroughCodecs.copy(atmos = next))
                        }
                    }
                }
                item {
                    SettingRow("Passthrough: DTS", onOff(s.passthroughCodecs.dts)) {
                        vm.update { it.copy(passthroughCodecs = it.passthroughCodecs.copy(dts = !it.passthroughCodecs.dts)) }
                    }
                }
                item {
                    SettingRow("Passthrough: DTS-HD / DTS:X", onOff(s.passthroughCodecs.dtsHd)) {
                        vm.update {
                            val next = !it.passthroughCodecs.dtsHd
                            it.copy(passthroughCodecs = it.passthroughCodecs.copy(dtsHd = next))
                        }
                    }
                }
                item {
                    SettingRow("Passthrough: Dolby TrueHD", onOff(s.passthroughCodecs.trueHd)) {
                        vm.update { it.copy(passthroughCodecs = it.passthroughCodecs.copy(trueHd = !it.passthroughCodecs.trueHd)) }
                    }
                }
            }
            if (s.audioOutputMode == AudioOutputMode.AUTO || s.audioOutputMode == AudioOutputMode.DECODE_PCM) {
                item {
                    SettingRow(
                        "On-TV audio decoding (FFmpeg)",
                        onOff(s.ffmpegAudioEnabled),
                        hint = "Decodes DTS, TrueHD and FLAC on this TV instead of transcoding on the server",
                    ) {
                        vm.update { it.copy(ffmpegAudioEnabled = !it.ffmpegAudioEnabled) }
                    }
                }
            }
            item {
                SettingRow("Prefer Dolby Atmos", onOff(s.preferAtmos), hint = "Picks an Atmos track over plain surround when both exist") {
                    vm.update {
                        val next = !it.preferAtmos
                        it.copy(preferAtmos = next, passthroughCodecs = it.passthroughCodecs.copy(atmos = next))
                    }
                }
            }
            item {
                SettingRow("Match the video's frame rate", SettingsOptions.label(SettingsOptions.frameRates, s.frameRateMode)) {
                    pick("Match the video's frame rate", SettingsOptions.frameRates, s.frameRateMode) { a, v -> a.copy(frameRateMode = v) }
                }
            }
            item {
                SettingRow(
                    "Show in Google TV's Continue watching", onOff(s.watchNext),
                    hint = "Google TV only shows partner apps there",
                ) {
                    vm.update { it.copy(watchNext = !it.watchNext) }
                }
            }

            // Everything below is this profile's own (see AppSettings).
            section("${vm.account.userName.ifBlank { "This profile" }}'s settings")
            item { SettingRow("Autoplay the next episode or film", onOff(s.autoplayNext)) { vm.update { it.copy(autoplayNext = !it.autoplayNext) } } }
            item {
                SettingRow("Ask \"Are you still watching?\"", onOff(s.stillWatching), hint = "After 3 episodes or 2 hours without pressing anything") {
                    vm.update { it.copy(stillWatching = !it.stillWatching) }
                }
            }
            AppSettings.SEGMENT_TYPES.forEach { type ->
                item {
                    val options = SettingsOptions.segmentOptions(type)
                    val current = s.segmentActions[type] ?: options.first().value
                    val title = SettingsOptions.segmentTitle(type)
                    SettingRow(title, SettingsOptions.label(options, current)) {
                        pick(title, options, current) { a, v -> a.copy(segmentActions = a.segmentActions + (type to v)) }
                    }
                }
            }

            item {
                SettingRow("Subtitle size", SettingsOptions.label(SettingsOptions.subtitleSizes, s.subtitleScale) { "${(it * 100).toInt()} %" }) {
                    pick("Subtitle size", SettingsOptions.subtitleSizes, s.subtitleScale) { a, v -> a.copy(subtitleScale = v) }
                }
            }
            item {
                SettingRow("Dark background behind subtitles", onOff(s.subtitleBackground)) {
                    vm.update { it.copy(subtitleBackground = !it.subtitleBackground) }
                }
            }
            item {
                SettingRow(
                    "Burn in styled (ASS) subtitles", onOff(s.burnInStyledSubtitles),
                    hint = "The server must convert the video: HDR can be lost and 4K can stutter",
                ) {
                    vm.update { it.copy(burnInStyledSubtitles = !it.burnInStyledSubtitles) }
                }
            }

            item {
                SettingRow("Play trailers on the billboard", onOff(s.billboardTrailers), hint = "Muted, after a few seconds on a title") {
                    vm.update { it.copy(billboardTrailers = !it.billboardTrailers) }
                }
            }
            item {
                SettingRow("Theme music on title pages", onOff(s.themeMusic), hint = "The show's or film's theme song, quietly, when the server has one") {
                    vm.update { it.copy(themeMusic = !it.themeMusic) }
                }
            }
            item {
                ScreenRow(
                    "Home rows", openedRow, nav::homeRows,
                    value = if (s.homeRows.isDefault) "Default" else "Customized", hint = "Which rows Home shows, and in what order",
                )
            }
            item {
                SettingRow("Spoiler-free mode", onOff(s.spoilerFree), hint = "Hides the picture and synopsis of episodes you haven't started") {
                    vm.update { it.copy(spoilerFree = !it.spoilerFree) }
                }
            }
            item {
                SettingRow(
                    "Allow deleting", onOff(lock.allowDelete),
                    hint = "Adds Delete to title pages and the hold-OK menu. Files are removed from the server for good.",
                ) { vm.toggleAllowDelete() }
            }
            if (lock.allowDelete) {
                item {
                    SettingRow("Ask for a PIN before deleting", onOff(lock.hasDeletePin), hint = "Its own PIN, not the one that opens the profile") {
                        deletePin = if (lock.hasDeletePin) DeletePinPrompt.Unlock else DeletePinPrompt.New()
                    }
                }
            }

            section("About")
            aboutSection(vm, server, nav, openedRow) { title, labels, selected, onPick ->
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

private fun onOff(v: Boolean) = if (v) "On" else "Off"

private fun LazyListScope.section(title: String) {
    item(contentType = "section") {
        Text(
            title.uppercase(), style = EmberfinType.label, color = Emberfin.colors.accent,
            modifier = Modifier.padding(start = 14.dp, top = 22.dp, bottom = 6.dp),
        )
    }
}

/**
 * A row that opens another screen. It takes the focus when the user comes back: the list is still
 * scrolled to it then, so the top row isn't there to focus. [opened] holds the label of the row
 * that was opened, and is saved with the screen.
 */
@Composable
internal fun ScreenRow(
    label: String,
    opened: MutableState<String?>,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    value: String? = null,
    hint: String? = null,
) {
    val requester = remember { FocusRequester() }
    SettingRow(label, value, modifier.focusRequester(requester), hint) {
        opened.value = label
        onOpen()
    }
    LaunchedEffect(Unit) {
        if (opened.value == label) {
            runCatching { requester.requestFocus() }
            opened.value = null
        }
    }
}

/** A settings row: label (+ hint) on the left, current value on the right; white when focused. */
@Composable
fun SettingRow(
    label: String,
    value: String?,
    modifier: Modifier = Modifier,
    hint: String? = null,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().padding(vertical = 2.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(6.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = Emberfin.colors.onBackground,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = EmberfinType.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (hint != null) Text(hint, style = EmberfinType.label, modifier = Modifier.padding(top = 2.dp), maxLines = 1)
            }
            if (value != null) {
                Spacer(Modifier.width(16.dp))
                Box(Modifier.widthIn(max = 380.dp)) {
                    Text(value, style = EmberfinType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
