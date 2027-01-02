package com.johnw.emberfin

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.johnw.emberfin.browse.DeleteActions
import com.johnw.emberfin.browse.DeleteDialogs
import com.johnw.emberfin.browse.DeleteFlow
import com.johnw.emberfin.data.PinGuard
import com.johnw.emberfin.data.ProfileLock
import com.johnw.emberfin.diagnostics.DiagnosticsContent
import com.johnw.emberfin.diagnostics.DiagnosticsState
import com.johnw.emberfin.diagnostics.QrCode
import com.johnw.emberfin.diagnostics.REPORT_TAG
import com.johnw.emberfin.home.HomeRowGroup
import com.johnw.emberfin.home.HomeRowPrefs
import com.johnw.emberfin.home.HomeRowsContent
import com.johnw.emberfin.library.GridContent
import com.johnw.emberfin.library.GridKind
import com.johnw.emberfin.library.SimpleGridState
import com.johnw.emberfin.playback.SegmentUi
import com.johnw.emberfin.playback.TimingRange
import com.johnw.emberfin.player.Chapter
import com.johnw.emberfin.player.ChaptersPanelView
import com.johnw.emberfin.player.NextUpChoice
import com.johnw.emberfin.player.PictureSize
import com.johnw.emberfin.player.PlayerSetting
import com.johnw.emberfin.player.PlayerSettingLines
import com.johnw.emberfin.player.PlayerUiState
import com.johnw.emberfin.player.SegmentPills
import com.johnw.emberfin.player.SettingsPanelView
import com.johnw.emberfin.player.TrackMenu
import com.johnw.emberfin.player.TrackMenuFocus
import com.johnw.emberfin.player.TrackOption
import com.johnw.emberfin.player.VersionOption
import com.johnw.emberfin.player.onChaptersKey
import com.johnw.emberfin.player.onNextUpKey
import com.johnw.emberfin.player.onSettingsKey
import com.johnw.emberfin.player.onTrackMenuKey
import com.johnw.emberfin.profiles.PinPad
import com.johnw.emberfin.profiles.TvTextField
import com.johnw.emberfin.settings.ScreenRow
import com.johnw.emberfin.settings.SettingRow
import com.johnw.emberfin.settings.SettingsCard
import com.johnw.emberfin.settings.SettingsCategory
import com.johnw.emberfin.settings.SettingsPanes
import com.johnw.emberfin.settings.SwitchRow
import com.johnw.emberfin.shell.Tab
import com.johnw.emberfin.shell.TopNav
import com.johnw.emberfin.ui.ActionButton
import com.johnw.emberfin.ui.ChoiceDialog
import kotlinx.coroutines.delay
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import com.johnw.emberfin.ui.EmberfinTheme
import com.johnw.emberfin.ui.PosterTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * D-pad behaviour of the shared controls, with no server: focus moves where the remote says and
 * OK does what it should. Run on the Google TV emulator: `gradlew connectedDebugAndroidTest`.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(AndroidJUnit4::class)
class DpadTest {
    @get:Rule val rule = createComposeRule()

    private fun show(content: @Composable () -> Unit) = rule.setContent { EmberfinTheme { content() } }

    /** Presses [key] on whatever has focus (key events go to the focused node); [inDialog]: the focus inside an open dialog. */
    private fun press(key: Key, inDialog: Boolean = false) {
        val focused = if (inDialog) isFocused() and hasAnyAncestor(isDialog()) else isFocused()
        rule.onNode(focused).performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    private fun node(text: String): SemanticsNodeInteraction = rule.onNode(hasText(text), useUnmergedTree = false)

    @Test fun topNavMovesBetweenTabsAndOpensOne() {
        val opened = mutableListOf<Tab>()
        show {
            val home = remember { FocusRequester() }
            TopNav(
                current = Tab.Home, tabs = listOf(Tab.Home, Tab.Shows, Tab.Movies), profileName = "Test", profileArt = null,
                onTab = { opened += it }, onSearch = {}, onProfile = {}, onSettings = {}, currentTabRequester = home,
            )
            LaunchedEffect(Unit) { home.requestFocus() }
        }
        node("Home").assertIsFocused()
        press(Key.DirectionRight)
        node("Shows").assertIsFocused()
        press(Key.DirectionRight)
        node("Movies").assertIsFocused()
        press(Key.DirectionLeft)
        node("Shows").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(listOf(Tab.Shows), opened)
    }

    /** The Folders tab at the end of a full nav bar (wider than the screen), and its grid of folders. */
    @Test fun enteringTheTopNavLandsOnTheOpenTab() {
        show {
            val content = remember { FocusRequester() }
            Column {
                TopNav(
                    current = Tab.Movies, tabs = listOf(Tab.Home, Tab.Shows, Tab.Movies), profileName = "Test", profileArt = null,
                    onTab = {}, onSearch = {}, onProfile = {}, onSettings = {}, currentTabRequester = remember { FocusRequester() },
                )
                Box(Modifier.size(80.dp).testTag("content").focusRequester(content).focusable())
            }
            LaunchedEffect(Unit) { content.requestFocus() }
        }
        rule.onNodeWithTag("content").assertIsFocused()
        press(Key.DirectionUp)
        node("Movies").assertIsFocused()
        // From then on, back to where it was.
        press(Key.DirectionLeft)
        press(Key.DirectionDown)
        press(Key.DirectionUp)
        node("Shows").assertIsFocused()
    }

    @Test fun foldersTabIsReachableAndOpensAFolder() {
        val opened = mutableListOf<String>()
        fun item(n: Long, name: String, kind: BaseItemKind) = BaseItemDto(id = UUID(0, n), type = kind, name = name)
        val items = listOf(item(1, "Films", BaseItemKind.FOLDER), item(2, "Trips", BaseItemKind.FOLDER), item(3, "Clip", BaseItemKind.VIDEO))
        val nav = FocusRequester()
        show {
            var tab by remember { mutableStateOf(Tab.MusicVideos) }
            Box {
                if (tab == Tab.Folders) {
                    var last by remember { mutableStateOf(0) }
                    GridContent(
                        kind = GridKind.Folders, title = "Folders", state = SimpleGridState(items, loading = false),
                        lastFocused = last, onFocused = { last = it }, art = { _, _ -> null }, inMyList = { false },
                        onOpen = { opened += it.name.orEmpty() }, onPlay = { opened += "played ${it.name}" },
                    )
                }
                TopNav(
                    current = tab, tabs = Tab.entries, profileName = "Test", profileArt = null,
                    onTab = { tab = it }, onSearch = {}, onProfile = {}, onSettings = {}, currentTabRequester = nav,
                )
            }
        }
        rule.runOnIdle { nav.requestFocus() }
        node("Music Videos").assertIsFocused()
        press(Key.DirectionRight)
        val clickable = hasClickAction()
        rule.onNode(hasText("Folders") and clickable).assertIsFocused().assertIsDisplayed()
        press(Key.DirectionCenter)
        // The grid takes focus on its first folder.
        rule.onNode(isFocused() and hasText("Films")).assertExists()
        press(Key.DirectionRight)
        rule.onNode(isFocused() and hasText("Trips")).assertExists()
        press(Key.DirectionCenter)
        assertEquals(listOf("Trips"), opened)
        press(Key.DirectionUp)
        rule.onNode(isFocused() and hasText("Folders")).assertExists()
    }

    @Test fun tileRowMovesRightAndLeft() {
        val clicked = mutableListOf<String>()
        val first = FocusRequester()
        show {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(List(8) { "Title $it" }) { i, title ->
                    PosterTile(
                        art = null, title = title, onClick = { clicked += title },
                        modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                    )
                }
            }
        }
        // Lazy items exist only after the first layout: focus the first tile then (Home's rows do the same).
        rule.runOnIdle { first.requestFocus() }
        node("Title 0").assertIsFocused()
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        node("Title 2").assertIsFocused()
        press(Key.DirectionLeft)
        node("Title 1").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(listOf("Title 1"), clicked)
    }

    @Test fun pinPadTakesFourDigitsWithTheDpad() {
        val entered = mutableListOf<String>()
        show { PinPad(title = "Enter PIN", onComplete = { entered += it; null }, onDismiss = {}) }
        // Focus starts on 1. The pad: 1 2 3 / 4 5 6 / 7 8 9 / _ 0 <.
        rule.onNodeWithText("1").assertIsFocused()
        press(Key.DirectionCenter) // 1
        press(Key.DirectionRight)
        press(Key.DirectionCenter) // 2
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        press(Key.DirectionCenter) // 8
        press(Key.DirectionDown)
        press(Key.DirectionCenter) // 0
        assertEquals(listOf("1280"), entered)
    }

    @Test fun codePadTakesSixShownDigitsAndKeepsOpenOnAnError() {
        val entered = mutableListOf<String>()
        var closed = false
        show {
            PinPad(
                title = "Sign in another device", length = 6, masked = false, success = "Approved",
                onComplete = { code -> entered += code; if (entered.size == 1) "That code isn't valid" else null },
                onDismiss = { closed = true },
            )
        }
        rule.onNodeWithText("1").assertIsFocused()
        // 1 2 3 4 5 6 along the top two rows; the digits show as they're typed.
        press(Key.DirectionCenter) // 1
        press(Key.DirectionRight)
        press(Key.DirectionCenter) // 2
        press(Key.DirectionRight)
        press(Key.DirectionCenter) // 3
        press(Key.DirectionDown)
        press(Key.DirectionCenter) // 6
        rule.onAllNodesWithText("6").assertCountEquals(2) // The key and the shown digit.
        press(Key.DirectionLeft)
        press(Key.DirectionCenter) // 5
        press(Key.DirectionLeft)
        press(Key.DirectionCenter) // 4
        assertEquals(listOf("123654"), entered)
        // The error keeps the pad open, cleared for another try.
        rule.onNodeWithText("That code isn't valid").assertExists()
        rule.onNodeWithText("4").assertIsFocused()
        repeat(6) { press(Key.DirectionCenter) }
        assertEquals(listOf("123654", "444444"), entered)
        rule.onNodeWithText("Approved").assertExists()
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        assertEquals(true, closed)
    }

    @Test fun choiceDialogStartsOnTheChoiceAndPicksAnother() {
        var picked = -1
        // Opened from a button, as on the library tabs.
        show {
            var open by remember { mutableStateOf(false) }
            val button = remember { FocusRequester() }
            ActionButton("Sort", onClick = { open = true }, modifier = Modifier.focusRequester(button))
            LaunchedEffect(Unit) { button.requestFocus() }
            if (open) ChoiceDialog("Sort", listOf("A–Z", "Recently added", "Rating"), selected = 1, onPick = { picked = it; open = false }, onDismiss = { open = false })
        }
        press(Key.DirectionCenter)
        rule.onNodeWithText("Recently added").assertIsFocused()
        press(Key.DirectionDown, inDialog = true)
        rule.onNodeWithText("Rating").assertIsFocused()
        press(Key.DirectionUp, inDialog = true)
        press(Key.DirectionUp, inDialog = true)
        rule.onNodeWithText("A–Z").assertIsFocused()
        press(Key.DirectionCenter, inDialog = true)
        assertEquals(0, picked)
    }

    @Test fun diagnosticsCopiesAndScrollsTheReport() {
        val copied = mutableListOf<String>()
        val report = (1..60).joinToString("\n") { "Line $it" }
        show { DiagnosticsContent(DiagnosticsState(report, QrCode.encode("https://example.com")), onCopy = { copied += it }) }
        rule.onNodeWithText("Copy").assertIsFocused()
        rule.onNodeWithContentDescription("QR code for a bug report").assertIsDisplayed()
        press(Key.DirectionCenter)
        assertEquals(listOf(report), copied)
        rule.onNodeWithText("Copied").assertIsFocused()
        press(Key.DirectionDown)
        rule.onNodeWithTag(REPORT_TAG).assertIsFocused()
        // Down scrolls the report; Up scrolls it back, then returns to the button.
        press(Key.DirectionDown)
        rule.onNodeWithTag(REPORT_TAG).assertIsFocused()
        press(Key.DirectionUp)
        rule.onNodeWithTag(REPORT_TAG).assertIsFocused()
        press(Key.DirectionUp)
        rule.onNodeWithText("Copied").assertIsFocused()
    }

    @Test fun textFieldsLetTheDpadLeaveAndDoneSubmits() {
        var submitted: String? = null
        val user = TextFieldState("me")
        val pass = TextFieldState()
        show {
            val first = remember { FocusRequester() }
            Column {
                TvTextField(user, placeholder = "Username", modifier = Modifier.focusRequester(first).testTag("user"), imeAction = ImeAction.Next)
                TvTextField(pass, placeholder = "Password", modifier = Modifier.testTag("pass"), secret = true, onDone = { submitted = "${user.text}/${pass.text}" })
                ActionButton("Sign in", onClick = { submitted = "button" })
            }
            LaunchedEffect(Unit) { first.requestFocus() }
        }
        rule.onNodeWithTag("user").assertIsFocused()
        press(Key.DirectionDown)
        rule.onNodeWithTag("pass").assertIsFocused()
        press(Key.DirectionDown)
        rule.onNodeWithText("Sign in").assertIsFocused()
        press(Key.DirectionUp)
        pass.edit { append("pw") }
        rule.waitForIdle()
        rule.onNodeWithTag("pass").assertIsFocused().performImeAction()
        assertEquals("me/pw", submitted)
    }

    /** The player's next-up buttons, on one focus target like in the player: "Next Episode" first, Left for the credits. */
    @Test fun nextUpButtonsMoveWithLeftAndRight() {
        val done = mutableListOf<String>()
        val player = FocusRequester()
        show {
            var choice by remember { mutableStateOf(NextUpChoice.PLAY_NEXT) }
            Box(
                Modifier.fillMaxSize().focusRequester(player).focusable().onKeyEvent {
                    it.type == KeyEventType.KeyDown && onNextUpKey(
                        it.nativeKeyEvent.keyCode, choice,
                        onMove = { to -> choice = to }, onWatchCredits = { done += "credits" }, onPlayNext = { done += "next" },
                    )
                },
            ) {
                SegmentPills(PlayerUiState(segment = SegmentUi.NextUp(6_000, 10_000)), focused = true, nextUp = choice, overlayVisible = false)
            }
        }
        rule.runOnIdle { player.requestFocus() }
        node("Next Episode").assertIsDisplayed().assertIsSelected()
        node("Watch Credits").assertIsDisplayed().assertIsNotSelected()
        press(Key.DirectionCenter)
        press(Key.DirectionLeft)
        node("Watch Credits").assertIsSelected()
        node("Next Episode").assertIsNotSelected()
        press(Key.DirectionCenter)
        press(Key.DirectionRight)
        node("Next Episode").assertIsSelected()
        assertEquals(listOf("next", "credits"), done)
    }

    /** A film with autoplay off: its own label, no countdown, and nothing selected while the D-pad is elsewhere. */
    @Test fun nextUpButtonsForAFilmWithoutFocus() {
        show {
            Box(Modifier.fillMaxSize()) {
                SegmentPills(
                    PlayerUiState(segment = SegmentUi.NextUp(null, 10_000), nextIsEpisode = false),
                    focused = false, nextUp = NextUpChoice.PLAY_NEXT, overlayVisible = true,
                )
            }
        }
        node("Next Film").assertIsDisplayed().assertIsNotSelected()
        node("Watch Credits").assertIsNotSelected()
    }

    /** A panel on one focus target like in the player: [onKey] gets each key code. */
    private fun showPanel(onKey: (Int) -> Unit, content: @Composable BoxScope.() -> Unit) {
        val player = FocusRequester()
        show {
            Box(
                Modifier.fillMaxSize().focusRequester(player).focusable().onKeyEvent {
                    (it.type == KeyEventType.KeyDown).also { down -> if (down) onKey(it.nativeKeyEvent.keyCode) }
                },
                content = content,
            )
        }
        rule.runOnIdle { player.requestFocus() }
        rule.waitForIdle()
    }

    /** Opens on the playing chapter, scrolled into view; spoiler-free mode hides the names after it. */
    @Test fun chaptersDrawerOpensOnTheCurrentOneAndPicksAnother() {
        val chapters = List(12) { Chapter("Part $it", it * 60_000L, art = null) }
        var focus by mutableStateOf(6)
        val picked = mutableListOf<Int>()
        showPanel(onKey = { onChaptersKey(it, focus, chapters.size, onMove = { to -> focus = to }, onPick = { i -> picked += i }) }) {
            ChaptersPanelView(chapters, focus, current = 6, spoilerFree = true, frames = null)
        }
        node("Part 6").assertIsDisplayed().assertIsSelected()
        node("Now playing").assertIsSelected()
        node("Part 7").assertDoesNotExist()
        press(Key.DirectionRight)
        node("Chapter 8").assertIsDisplayed().assertIsSelected()
        node("Part 6").assertIsNotSelected()
        repeat(8) { press(Key.DirectionRight) }
        node("Chapter 12").assertIsDisplayed().assertIsSelected()
        press(Key.DirectionCenter)
        repeat(20) { press(Key.DirectionLeft) }
        node("Part 0").assertIsDisplayed().assertIsSelected()
        press(Key.DirectionCenter)
        assertEquals(listOf(11, 0), picked)
    }

    /** Version, picture size and quality in one list: the D-pad skips the headings, and the last row scrolls into view. */
    @Test fun playerSettingsWalkThroughEverySection() {
        val state = PlayerUiState(versions = listOf(VersionOption("a", "4K"), VersionOption("b", "1080p")), selectedVersion = "b")
        var size by mutableStateOf(PictureSize.FIT)
        fun lines() = PlayerSettingLines.of(state, size, tvBitrate = 20_000_000)
        var focus by mutableStateOf(PlayerSettingLines.start(lines()))
        val picked = mutableListOf<PlayerSetting>()
        showPanel(
            onKey = {
                onSettingsKey(it, lines(), focus, onMove = { to -> focus = to }, onPick = { setting ->
                    picked += setting
                    if (setting is PlayerSetting.Picture) size = setting.size
                })
            },
        ) { SettingsPanelView(lines(), focus) }
        node("1080p").assertIsDisplayed().assertIsSelected()
        press(Key.DirectionDown)
        node("Fit").assertIsSelected()
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        node("Zoom").assertIsDisplayed().assertIsSelected()
        press(Key.DirectionCenter)
        assertEquals(PictureSize.ZOOM, size)
        press(Key.DirectionDown)
        node("TV setting").assertIsDisplayed().assertIsSelected()
        repeat(10) { press(Key.DirectionDown) }
        node("4 Mbps").assertIsDisplayed().assertIsSelected()
        press(Key.DirectionCenter)
        assertEquals(listOf(PlayerSetting.Picture(PictureSize.ZOOM), PlayerSetting.Quality(4_000_000)), picked)
    }

    /** Below the track columns: Left and Right change a delay, OK resets it, Up goes back to the tracks. */
    @Test fun delayAndTimingRowsChangeWithLeftAndRight() {
        var state by mutableStateOf(
            PlayerUiState(
                audioTracks = listOf(TrackOption(1, "Main")), selectedAudio = 1,
                subtitleTracks = listOf(TrackOption(2, "Captions")), selectedSubtitle = 2,
            ),
        )
        var focus by mutableStateOf(TrackMenuFocus.on(0, state))
        showPanel(
            onKey = {
                onTrackMenuKey(
                    it, 0, state, focus, onMove = { to -> focus = to }, onPick = {},
                    onTiming = { range, ms ->
                        state = if (range == TimingRange.AUDIO_DELAY) state.copy(audioDelayMs = ms) else state.copy(subtitleOffsetMs = ms)
                    },
                )
            },
        ) { TrackMenu(state, focus) }
        node("Main").assertIsSelected()
        press(Key.DirectionDown)
        node("Audio delay").assertIsDisplayed().assertIsSelected()
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        node("20 ms later").assertIsSelected()
        press(Key.DirectionCenter)
        assertEquals(0, state.audioDelayMs)
        press(Key.DirectionDown)
        node("Subtitle timing").assertIsDisplayed().assertIsSelected()
        press(Key.DirectionLeft)
        node("0.1 s earlier").assertIsSelected()
        // Drawn into the picture by the server: the row says so and stays as it is.
        rule.runOnIdle { state = state.copy(subtitleBurnedIn = true) }
        press(Key.DirectionLeft)
        node("Can't be changed").assertIsSelected()
        assertEquals(-100, state.subtitleOffsetMs)
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        node("Main").assertIsSelected()
    }

    /** Settings → Home & browsing → Home rows: OK opens a row's menu, and a moved row keeps the focus wherever it lands. */
    @Test fun backFromAScreenTheFocusReturnsToItsSettingsRow() {
        var elsewhere by mutableStateOf(false)
        show {
            // Like the navigation: the screen leaves, and comes back with its saved state.
            val screens = rememberSaveableStateHolder()
            if (elsewhere) {
                Box(Modifier.testTag("other").focusable())
            } else {
                screens.SaveableStateProvider("settings") {
                    val opened = rememberSaveable { mutableStateOf<String?>(null) }
                    val returning = remember { opened.value != null }
                    val first = remember { FocusRequester() }
                    LazyColumn {
                        items(40) { i ->
                            if (i == 0) LaunchedEffect(Unit) { if (!returning) first.requestFocus() }
                            ScreenRow("Row $i", opened, { elsewhere = true }, if (i == 0) Modifier.focusRequester(first) else Modifier)
                        }
                    }
                }
            }
        }
        node("Row 0").assertIsFocused()
        repeat(30) { press(Key.DirectionDown) }
        node("Row 30").assertIsFocused()
        press(Key.DirectionCenter)
        rule.onNodeWithTag("other").assertExists()
        rule.runOnIdle { elsewhere = false }
        rule.waitForIdle()
        node("Row 30").assertIsFocused()
        press(Key.DirectionUp)
        node("Row 29").assertIsFocused()
    }

    private fun back() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        rule.waitForIdle()
    }

    /** Categories on the left open as the focus passes; Right or OK goes in, Left or Back comes out. */
    @Test fun settingsPanesMoveBetweenCategoriesAndRows() {
        // The pane repeats its category's title, so look for what can be clicked.
        fun row(text: String) = rule.onNode(hasText(text) and hasClickAction())
        var left = false
        var elsewhere by mutableStateOf(false)
        var on by mutableStateOf(false)
        show {
            val screens = rememberSaveableStateHolder()
            if (elsewhere) {
                Box(Modifier.testTag("other").focusable())
            } else {
                screens.SaveableStateProvider("settings") {
                    var category by rememberSaveable { mutableStateOf(SettingsCategory.Profile) }
                    val opened = rememberSaveable { mutableStateOf<String?>(null) }
                    val returning = remember { opened.value != null }
                    SettingsPanes(category, { category = it }, onBack = { left = true }, scopeLine = { null }, returning = returning) { open ->
                        SettingsCard {
                            SwitchRow("${open.name} switch", on) { on = !on }
                            repeat(14) { SettingRow("${open.name} $it", value = null) {} }
                            ScreenRow("${open.name} screen", opened, { elsewhere = true })
                        }
                    }
                }
            }
        }
        row("Profile").assertIsFocused()
        press(Key.DirectionUp)
        row("Profile").assertIsFocused()
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        row("Playback").assertIsFocused()
        press(Key.DirectionRight)
        row("Playback switch").assertIsFocused().assertIsOff()
        press(Key.DirectionCenter)
        row("Playback switch").assertIsOn()
        press(Key.DirectionUp)
        row("Playback switch").assertIsFocused()
        repeat(3) { press(Key.DirectionDown) }
        row("Playback 2").assertIsFocused()
        press(Key.DirectionLeft)
        row("Playback").assertIsFocused()
        // Another category starts at its first row; this one remembers where it was.
        press(Key.DirectionDown)
        press(Key.DirectionCenter)
        row("Subtitles switch").assertIsFocused()
        back()
        row("Subtitles").assertIsFocused()
        press(Key.DirectionUp)
        press(Key.DirectionRight)
        row("Playback 2").assertIsFocused()
        // The last row, where Down stays put, opens a screen and gets the focus back.
        repeat(20) { press(Key.DirectionDown) }
        row("Playback screen").assertIsFocused().assertIsDisplayed()
        press(Key.DirectionCenter)
        rule.onNodeWithTag("other").assertExists()
        rule.runOnIdle { elsewhere = false }
        rule.waitForIdle()
        row("Playback screen").assertIsFocused()
        back()
        row("Playback").assertIsFocused()
        assertEquals(false, left)
        back()
        assertEquals(true, left)
    }

    /** My List: the second row's titles stay above the 5 % a TV may cut off. */
    @Test fun twoGridRowsFitTheTvSafeArea() {
        val items = List(14) { BaseItemDto(id = UUID(0, it + 1L), type = BaseItemKind.MOVIE, name = "Film $it") }
        show {
            GridContent(
                kind = GridKind.MyList, title = "My List", state = SimpleGridState(items, loading = false),
                lastFocused = 0, onFocused = {}, art = { _, _ -> null }, inMyList = { true }, onOpen = {}, onPlay = {},
            )
        }
        val caption = rule.onAllNodesWithText("Film 13", useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }
        assertTrue("$caption", caption / rule.density.density <= 513f)
    }

    @Test fun homeRowsMoveHideAndResetWithTheDpad() {
        var prefs by mutableStateOf(HomeRowPrefs())
        show { HomeRowsContent(prefs, onChange = { change -> prefs = change(prefs) }) }
        fun row(text: String) = rule.onNode(hasText(text) and hasClickAction() and !hasAnyAncestor(isDialog()))
        row("Continue Watching").assertIsFocused()
        // The first row can't go up: Hide, Move down.
        press(Key.DirectionCenter)
        rule.onNodeWithText("Move up").assertDoesNotExist()
        rule.onNodeWithText("Hide").assertIsFocused()
        press(Key.DirectionDown, inDialog = true)
        rule.onNodeWithText("Move down").assertIsFocused()
        press(Key.DirectionCenter, inDialog = true)
        assertEquals(listOf(HomeRowGroup.NextUp, HomeRowGroup.ContinueWatching), prefs.groups.take(2))
        row("Continue Watching").assertIsFocused().assertIsDisplayed()

        // The last row to the top: it scrolls back into view with the focus.
        repeat(7) { press(Key.DirectionDown) }
        row("Genres").assertIsFocused()
        press(Key.DirectionCenter)
        rule.onNodeWithText("Move down").assertDoesNotExist()
        press(Key.DirectionDown, inDialog = true)
        press(Key.DirectionDown, inDialog = true)
        rule.onNodeWithText("Move to top").assertIsFocused()
        press(Key.DirectionCenter, inDialog = true)
        assertEquals(HomeRowGroup.Genres, prefs.groups.first())
        row("Genres").assertIsFocused().assertIsDisplayed()

        // Hiding keeps the row in place, marked.
        press(Key.DirectionCenter)
        press(Key.DirectionCenter, inDialog = true)
        assertEquals(setOf(HomeRowGroup.Genres), prefs.hidden)
        row("Genres").assertIsFocused()
        rule.onNode(hasText("Hidden") and hasText("Genres")).assertExists()

        // Reset, at the end of the list, keeps the focus too.
        repeat(9) { press(Key.DirectionDown) }
        row("Reset to default").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(HomeRowPrefs(), prefs)
        row("Reset to default").assertIsFocused()
    }

    /** A tile's button that starts deleting, with a faked server and the PIN 1111 when [pin]. */
    private fun showDelete(pin: Boolean, fail: Boolean = false): List<UUID> {
        val deleted = mutableListOf<UUID>()
        val movie = BaseItemDto(id = UUID(0, 1), type = BaseItemKind.MOVIE, name = "Film", canDelete = true)
        var lock = ProfileLock().withPin("1111")
        val actions = object : DeleteActions {
            override suspend fun load(id: UUID) = movie
            override suspend fun pinLockedUntil() = if (pin) lock.lockedUntil else null
            override suspend fun tryPin(pin: String) = PinGuard.attempt(lock, pin, System.currentTimeMillis()).also { lock = it.lock }
            override suspend fun delete(item: BaseItemDto) {
                delay(50)
                if (fail) error("refused")
                deleted += item.id
            }
        }
        show {
            val scope = rememberCoroutineScope()
            val flow = remember { DeleteFlow(scope, actions, onDeleted = {}) }
            val button = remember { FocusRequester() }
            ActionButton("Delete…", onClick = { flow.start(movie) }, modifier = Modifier.focusRequester(button))
            LaunchedEffect(Unit) { button.requestFocus() }
            DeleteDialogs(flow)
        }
        press(Key.DirectionCenter)
        return deleted
    }

    /** The faked delete takes a moment, like the real one. */
    private fun awaitDialogClosed() = rule.waitUntil(5_000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }

    @Test fun deleteStartsOnCancelAndNeedsAMove() {
        val deleted = showDelete(pin = false)
        rule.onNodeWithText("Cancel").assertIsFocused()
        press(Key.DirectionCenter, inDialog = true)
        rule.onAllNodesWithText("Cancel").assertCountEquals(0)
        assertEquals(emptyList<UUID>(), deleted)
        press(Key.DirectionCenter)
        press(Key.DirectionDown, inDialog = true)
        rule.onNodeWithText("Delete").assertIsFocused()
        press(Key.DirectionCenter, inDialog = true)
        awaitDialogClosed()
        assertEquals(listOf(UUID(0, 1)), deleted)
    }

    @Test fun aFailedDeleteSaysSoWithOkFocused() {
        val deleted = showDelete(pin = false, fail = true)
        press(Key.DirectionDown, inDialog = true)
        press(Key.DirectionCenter, inDialog = true)
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Couldn't delete Film").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("OK").assertIsFocused()
        press(Key.DirectionCenter, inDialog = true)
        rule.onNode(isDialog()).assertDoesNotExist()
        assertEquals(emptyList<UUID>(), deleted)
    }

    @Test fun deletePinStopsAWrongPinAndBack() {
        val deleted = showDelete(pin = true)
        press(Key.DirectionDown, inDialog = true)
        press(Key.DirectionCenter, inDialog = true)
        rule.onNodeWithText("Enter the delete PIN").assertExists()
        press(Key.DirectionRight, inDialog = true)
        repeat(4) { press(Key.DirectionCenter, inDialog = true) } // 2222
        rule.onNodeWithText("Wrong PIN. Try again.").assertExists()
        assertEquals(emptyList<UUID>(), deleted)
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        rule.waitForIdle()
        rule.onNode(isDialog()).assertDoesNotExist()
        assertEquals(emptyList<UUID>(), deleted)
        press(Key.DirectionCenter)
        press(Key.DirectionDown, inDialog = true)
        press(Key.DirectionCenter, inDialog = true)
        repeat(4) { press(Key.DirectionCenter, inDialog = true) } // 1111
        awaitDialogClosed()
        assertEquals(listOf(UUID(0, 1)), deleted)
    }
}
