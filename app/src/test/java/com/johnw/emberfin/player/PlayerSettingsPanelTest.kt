package com.johnw.emberfin.player

import android.view.KeyEvent
import com.johnw.emberfin.playback.PlaybackSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSettingsPanelTest {
    private val versions = listOf(VersionOption("a", "4K"), VersionOption("b", "1080p"))
    private fun lines(state: PlayerUiState, picture: PictureSize = PictureSize.FIT) = PlayerSettingLines.of(state, picture, 20_000_000)

    @Test fun `Version shows only when there's a choice`() {
        assertEquals(listOf("Picture size", "Quality"), lines(PlayerUiState()).filter { it.heading }.map { it.label })
        assertEquals(listOf("Version", "Picture size", "Quality"), lines(PlayerUiState(versions = versions)).filter { it.heading }.map { it.label })
    }

    @Test fun `each section ticks its current choice`() {
        val picked = lines(PlayerUiState(versions = versions, selectedVersion = "b", quality = 10_000_000), PictureSize.ZOOM).filter { it.selected }
        assertEquals(listOf("1080p", "Zoom", "10 Mbps"), picked.map { it.label })
        val usual = lines(PlayerUiState()).last { it.selected }
        assertEquals("TV setting" to "20 Mbps", usual.label to usual.detail)
        assertEquals(PlaybackSettings.BITRATE_OPTIONS, lines(PlayerUiState()).mapNotNull { (it.setting as? PlayerSetting.Quality)?.bitrate })
    }

    @Test fun `it opens on the first section's choice`() {
        val all = lines(PlayerUiState(versions = versions, selectedVersion = "b"))
        assertEquals("1080p", all[PlayerSettingLines.start(all)].label)
        val unknown = lines(PlayerUiState(versions = versions))
        assertEquals("4K", unknown[PlayerSettingLines.start(unknown)].label)
    }

    @Test fun `the D-pad walks over headings and stops at the ends`() {
        val all = lines(PlayerUiState(versions = versions, selectedVersion = "a"))
        var focus = PlayerSettingLines.start(all)
        val seen = mutableListOf(all[focus].label)
        val done = mutableListOf<PlayerSetting>()
        fun press(code: Int) = onSettingsKey(code, all, focus, onMove = { focus = it }, onPick = { done += it })
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("4K", all[focus].label)
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_DOWN); seen += all[focus].label }
        assertEquals(listOf("4K", "1080p", "Fit", "Fill"), seen)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(listOf<PlayerSetting>(PlayerSetting.Picture(PictureSize.FILL)), done)
        repeat(30) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertEquals(all.lastIndex, focus)
    }

    @Test fun `the bottom row has a button for what the title offers`() {
        assertEquals(listOf(PlayerFocus.AUDIO_SUBS, PlayerFocus.SETTINGS), overlayButtons(PlayerUiState()))
        val all = overlayButtons(PlayerUiState(isEpisode = true, nextTitle = "x", chapters = listOf(Chapter("a", 0, null), Chapter("b", 9, null))))
        assertEquals(5, all.size)
        assertTrue(all.indexOf(PlayerFocus.CHAPTERS) == 1)
    }
}
