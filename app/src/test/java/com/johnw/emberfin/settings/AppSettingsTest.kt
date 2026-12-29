package com.johnw.emberfin.settings

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.johnw.emberfin.home.HomeRowGroup
import com.johnw.emberfin.home.HomeRowPrefs
import com.johnw.emberfin.playback.AudioOutputMode
import com.johnw.emberfin.playback.FrameRateMode
import com.johnw.emberfin.playback.PassthroughCodecs
import com.johnw.emberfin.playback.PlaybackSettings
import com.johnw.emberfin.playback.SegmentAction
import org.jellyfin.sdk.model.api.MediaSegmentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsTest {
    @Test fun `empty store gives the defaults`() {
        val s = AppSettings.read(mutablePreferencesOf())
        assertEquals(AppSettings(), s)
        assertEquals(PlaybackSettings.DEFAULT_SEGMENT_ACTIONS, s.segmentActions)
    }

    @Test fun `round trip keeps every value`() {
        val s = AppSettings(
            maxBitrate = 20_000_000,
            preferAtmos = false,
            audioOutputMode = AudioOutputMode.MANUAL,
            passthroughCodecs = PassthroughCodecs(ac3 = true, eac3 = true, atmos = false, dts = true, dtsHd = false, trueHd = true),
            ffmpegAudioEnabled = false,
            frameRateMode = FrameRateMode.ALWAYS,
            segmentActions = PlaybackSettings.DEFAULT_SEGMENT_ACTIONS + (MediaSegmentType.INTRO to SegmentAction.AUTO_SKIP),
            autoplayNext = false,
            stillWatching = false,
            subtitleScale = 1.25f,
            subtitleBackground = false,
            billboardTrailers = false,
            seasonalRows = false,
            audioDelayMs = -120,
            burnInStyledSubtitles = true,
        )
        val p = mutablePreferencesOf()
        AppSettings.write(p, s)
        assertEquals(s, AppSettings.read(p))
    }

    @Test fun `legacy preferAtmos false propagates to passthrough atmos when unset`() {
        val p = mutablePreferencesOf(AppSettings.Keys.PREFER_ATMOS to false)
        val s = AppSettings.read(p)
        assertFalse(s.preferAtmos)
        assertFalse(s.passthroughCodecs.atmos)
    }

    @Test fun `Watch Next is off by default and shared by every profile`() {
        assertEquals(false, AppSettings.read(mutablePreferencesOf()).watchNext)
        val p = mutablePreferencesOf()
        AppSettings.write(p, AppSettings.read(p, "srv/alice").copy(watchNext = true), "srv/alice")
        assertEquals(true, AppSettings.read(p, "srv/bob").watchNext)
        assertEquals(true, p[AppSettings.Keys.WATCH_NEXT])
    }

    @Test fun `the old SharedPreferences cap carries over by key name`() {
        val p = mutablePreferencesOf(AppSettings.Keys.MAX_BITRATE to 4_000_000)
        assertEquals(4_000_000, AppSettings.read(p).maxBitrate)
    }

    @Test fun `unknown stored values fall back to defaults`() {
        val p = mutablePreferencesOf(
            AppSettings.Keys.FRAME_RATE to "SOMETIMES",
            AppSettings.Keys.AUDIO_OUTPUT_MODE to "MAGIC",
            AppSettings.Keys.MAX_BITRATE to 0,
        )
        val s = AppSettings.read(p)
        assertEquals(FrameRateMode.SEAMLESS, s.frameRateMode)
        assertEquals(AudioOutputMode.AUTO, s.audioOutputMode)
        assertEquals(PlaybackSettings.DEFAULT_MAX_BITRATE, s.maxBitrate)
    }

    @Test fun `playback settings follow the app settings`() {
        val codecs = PassthroughCodecs(ac3 = true, eac3 = false, atmos = false, dts = true, dtsHd = true, trueHd = false)
        val pb = AppSettings(
            maxBitrate = 10_000_000,
            frameRateMode = FrameRateMode.OFF,
            subtitleScale = 0.8f,
            audioOutputMode = AudioOutputMode.MANUAL,
            passthroughCodecs = codecs,
            ffmpegAudioEnabled = false,
        ).playback()
        assertEquals(10_000_000, pb.maxStreamingBitrate)
        assertEquals(FrameRateMode.OFF, pb.frameRateMode)
        assertEquals(0.8f, pb.subtitleScale)
        assertEquals(AudioOutputMode.MANUAL, pb.audioOutputMode)
        assertEquals(codecs, pb.passthroughCodecs)
        assertEquals(false, pb.ffmpegAudioEnabled)
    }

    @Test fun `audio output options and passthrough summary cover all modes`() {
        assertEquals(AudioOutputMode.entries.size, SettingsOptions.audioOutputModes.size)
        AudioOutputMode.entries.forEach { mode ->
            assertTrue(SettingsOptions.audioOutputHint(mode).isNotBlank())
        }
        assertEquals("AC-3, E-AC-3, Atmos", SettingsOptions.passthroughSummary(PassthroughCodecs()))
        assertEquals(
            "PCM only",
            SettingsOptions.passthroughSummary(PassthroughCodecs(ac3 = false, eac3 = false, atmos = false, dts = false, dtsHd = false, trueHd = false)),
        )
    }

    @Test fun `hasCustomSubtitles tracks explicit subtitle customization per profile`() {
        val p = mutablePreferencesOf()
        assertFalse(AppSettings.hasCustomSubtitles(p, "srv/alice"))

        // Updating a non-subtitle TV setting at null scope must not mark subtitles as customized.
        AppSettings.write(p, AppSettings.read(p).copy(maxBitrate = 20_000_000), null)
        assertFalse(AppSettings.hasCustomSubtitles(p, "srv/alice"))

        // Customizing subtitle scale for alice only marks alice.
        AppSettings.write(p, AppSettings.read(p, "srv/alice").copy(subtitleScale = 1.25f), "srv/alice")
        assertTrue(AppSettings.hasCustomSubtitles(p, "srv/alice"))
        assertFalse(AppSettings.hasCustomSubtitles(p, "srv/bob"))

        // Clearing alice restores uncustomized state.
        AppSettings.clearProfile(p, "srv/alice")
        assertFalse(AppSettings.hasCustomSubtitles(p, "srv/alice"))
    }

    @Test fun `every offered segment type has choices and a label`() {
        AppSettings.SEGMENT_TYPES.forEach { type ->
            val options = SettingsOptions.segmentOptions(type)
            assertTrue(options.any { it.value == PlaybackSettings.DEFAULT_SEGMENT_ACTIONS[type] })
            assertTrue(SettingsOptions.segmentTitle(type).isNotBlank())
        }
    }

    @Test fun `bitrate labels`() {
        assertEquals("Maximum (120 Mbps)", SettingsOptions.bitrateLabel(120_000_000))
        assertEquals("4 Mbps", SettingsOptions.bitrateLabel(4_000_000))
        assertEquals("2.5 Mbps", SettingsOptions.bitrateLabel(2_500_000))
    }

    @Test fun `a profile starts from the shared values`() {
        val p = mutablePreferencesOf()
        AppSettings.write(p, AppSettings(subtitleScale = 1.25f, autoplayNext = false))
        val a = AppSettings.read(p, "srv/alice")
        assertEquals(1.25f, a.subtitleScale)
        assertEquals(false, a.autoplayNext)
    }

    @Test fun `profile fields are kept apart, TV fields are shared`() {
        val p = mutablePreferencesOf()
        AppSettings.write(p, AppSettings(subtitleScale = 1f))
        AppSettings.write(p, AppSettings.read(p, "srv/alice").copy(subtitleScale = 1.5f, maxBitrate = 8_000_000), "srv/alice")
        AppSettings.write(p, AppSettings.read(p, "srv/bob").copy(subtitleBackground = false, frameRateMode = FrameRateMode.ALWAYS), "srv/bob")

        val alice = AppSettings.read(p, "srv/alice")
        val bob = AppSettings.read(p, "srv/bob")
        assertEquals(1.5f, alice.subtitleScale)
        assertEquals(1f, bob.subtitleScale)
        assertEquals(true, alice.subtitleBackground)
        assertEquals(false, bob.subtitleBackground)
        // TV-wide: what either profile set, both see.
        listOf(alice, bob, AppSettings.read(p)).forEach {
            assertEquals(8_000_000, it.maxBitrate)
            assertEquals(FrameRateMode.ALWAYS, it.frameRateMode)
        }
        // The shared (pre-split) values are untouched by profile changes.
        assertEquals(1f, AppSettings.read(p).subtitleScale)
        assertEquals(true, AppSettings.read(p).subtitleBackground)
    }

    @Test fun `untouched profile fields follow the shared value`() {
        val p = mutablePreferencesOf()
        AppSettings.write(p, AppSettings.read(p, "srv/alice").copy(autoplayNext = false), "srv/alice")
        AppSettings.write(p, AppSettings(billboardTrailers = false))
        val alice = AppSettings.read(p, "srv/alice")
        assertEquals(false, alice.autoplayNext)
        assertEquals(false, alice.billboardTrailers)
        assertTrue(p.asMap().keys.none { it.name == "p/srv/alice/billboard_trailers" })
    }

    @Test fun `seasonal rows are on by default and turned off per profile`() {
        val p = mutablePreferencesOf()
        assertTrue(AppSettings.read(p, "srv/alice").seasonalRows)
        AppSettings.write(p, AppSettings.read(p, "srv/alice").copy(seasonalRows = false), "srv/alice")
        assertFalse(AppSettings.read(p, "srv/alice").seasonalRows)
        assertTrue(AppSettings.read(p, "srv/bob").seasonalRows)
        assertTrue(AppSettings.Keys.SEASONAL_ROWS in AppSettings.Keys.PROFILE)
        AppSettings.clearProfile(p, "srv/alice")
        assertTrue(AppSettings.read(p, "srv/alice").seasonalRows)
    }

    @Test fun `audio delay belongs to the TV and is kept within its limits`() {
        val p = mutablePreferencesOf()
        AppSettings.write(p, AppSettings.read(p, "srv/alice").copy(audioDelayMs = 150), "srv/alice")
        assertEquals(150, AppSettings.read(p, "srv/bob").audioDelayMs)
        assertEquals(150, AppSettings.read(p, "srv/bob").playback().audioDelayMs)
        assertEquals(500, AppSettings.read(mutablePreferencesOf(AppSettings.Keys.AUDIO_DELAY to 9_999)).audioDelayMs)
    }

    @Test fun `burning in styled subtitles is off by default and per profile`() {
        val p = mutablePreferencesOf()
        assertFalse(AppSettings.read(p, "srv/alice").burnInStyledSubtitles)
        AppSettings.write(p, AppSettings.read(p, "srv/alice").copy(burnInStyledSubtitles = true), "srv/alice")
        assertTrue(AppSettings.read(p, "srv/alice").playback().burnInStyledSubtitles)
        assertFalse(AppSettings.read(p, "srv/bob").burnInStyledSubtitles)
        assertTrue(AppSettings.Keys.BURN_IN_STYLED_SUBTITLES in AppSettings.Keys.PROFILE)
    }

    @Test fun `segment actions are per profile`() {
        val p = mutablePreferencesOf()
        val a = AppSettings.read(p, "srv/alice")
        AppSettings.write(p, a.copy(segmentActions = a.segmentActions + (MediaSegmentType.INTRO to SegmentAction.AUTO_SKIP)), "srv/alice")
        assertEquals(SegmentAction.AUTO_SKIP, AppSettings.read(p, "srv/alice").segmentActions[MediaSegmentType.INTRO])
        assertEquals(PlaybackSettings.DEFAULT_SEGMENT_ACTIONS[MediaSegmentType.INTRO], AppSettings.read(p, "srv/bob").segmentActions[MediaSegmentType.INTRO])
    }

    @Test fun `every profile key is scoped under p slash with typed key builders`() {
        assertEquals("p/k/autoplay_next", AppSettings.Keys.scopedBoolean(AppSettings.Keys.AUTOPLAY_NEXT, "k").name)
        assertEquals("p/k/still_watching", AppSettings.Keys.scopedBoolean(AppSettings.Keys.STILL_WATCHING, "k").name)
        assertEquals("p/k/subtitle_scale", AppSettings.Keys.scopedFloat(AppSettings.Keys.SUBTITLE_SCALE, "k").name)
        assertEquals("p/k/subtitle_background", AppSettings.Keys.scopedBoolean(AppSettings.Keys.SUBTITLE_BACKGROUND, "k").name)
        assertEquals("p/k/billboard_trailers", AppSettings.Keys.scopedBoolean(AppSettings.Keys.BILLBOARD_TRAILERS, "k").name)
        assertEquals("p/k/theme_music", AppSettings.Keys.scopedBoolean(AppSettings.Keys.THEME_MUSIC, "k").name)
        assertEquals("p/k/seasonal_rows", AppSettings.Keys.scopedBoolean(AppSettings.Keys.SEASONAL_ROWS, "k").name)
        AppSettings.SEGMENT_TYPES.forEach { type ->
            val key = AppSettings.Keys.segment(type)
            assertEquals("p/k/${key.name}", AppSettings.Keys.scopedString(key, "k").name)
        }
        assertEquals("p/k/max_bitrate", AppSettings.Keys.scopedInt(AppSettings.Keys.MAX_BITRATE, "k").name)
        assertTrue(AppSettings.Keys.MAX_BITRATE !in AppSettings.Keys.PROFILE)
    }

    @Test fun `clearProfile deletes only that profile's scoped keys`() {
        val p = mutablePreferencesOf()
        AppSettings.write(p, AppSettings(maxBitrate = 20_000_000, autoplayNext = true))
        AppSettings.write(p, AppSettings.read(p, "srv/1").copy(autoplayNext = false, subtitleScale = 1.5f), "srv/1")
        AppSettings.write(p, AppSettings.read(p, "srv/10").copy(autoplayNext = false, subtitleScale = 0.8f), "srv/10")

        AppSettings.clearProfile(p, "srv/1")

        // srv/1 falls back to shared defaults; srv/10 and TV-wide keys are untouched.
        assertEquals(true, AppSettings.read(p, "srv/1").autoplayNext)
        assertEquals(1f, AppSettings.read(p, "srv/1").subtitleScale)
        assertEquals(false, AppSettings.read(p, "srv/10").autoplayNext)
        assertEquals(0.8f, AppSettings.read(p, "srv/10").subtitleScale)
        assertEquals(20_000_000, AppSettings.read(p).maxBitrate)
    }

    @Test fun `home rows round trip per profile, with seasonal rows under their old key`() {
        val p = mutablePreferencesOf()
        assertTrue(AppSettings.read(p, "srv/alice").homeRows.isDefault)
        val rows = HomeRowPrefs().moveToTop(HomeRowGroup.Genres).toggle(HomeRowGroup.MyList).toggle(HomeRowGroup.Seasonal)
        AppSettings.write(p, AppSettings.read(p, "srv/alice").withHomeRows(rows), "srv/alice")
        assertEquals(rows, AppSettings.read(p, "srv/alice").homeRows)
        assertFalse(AppSettings.read(p, "srv/alice").seasonalRows)
        assertEquals("mylist", p[AppSettings.Keys.scopedString(AppSettings.Keys.HOME_ROWS_HIDDEN, "srv/alice")])
        assertTrue(AppSettings.read(p, "srv/bob").homeRows.isDefault)
        // Reset to default brings everything back.
        AppSettings.write(p, AppSettings.read(p, "srv/alice").withHomeRows(HomeRowPrefs()), "srv/alice")
        assertTrue(AppSettings.read(p, "srv/alice").homeRows.isDefault)
    }

    @Test fun `seasonal rows turned off before Home rows existed stay hidden`() {
        val p = mutablePreferencesOf(AppSettings.Keys.scopedBoolean(AppSettings.Keys.SEASONAL_ROWS, "srv/alice") to false)
        assertEquals(setOf(HomeRowGroup.Seasonal), AppSettings.read(p, "srv/alice").homeRows.hidden)
    }

    @Test fun `unknown stored home rows are skipped`() {
        val p = mutablePreferencesOf(AppSettings.Keys.HOME_ROW_ORDER to "genres,live,resume,genres", AppSettings.Keys.HOME_ROWS_HIDDEN to "live")
        assertEquals(listOf(HomeRowGroup.Genres, HomeRowGroup.ContinueWatching), AppSettings.read(p).homeRowOrder)
        assertEquals(emptySet<HomeRowGroup>(), AppSettings.read(p).homeRowsHidden)
    }

    @Test fun `spoiler-free mode is off by default and per profile`() {
        val p = mutablePreferencesOf()
        assertFalse(AppSettings.read(p, "srv/alice").spoilerFree)
        AppSettings.write(p, AppSettings.read(p, "srv/alice").copy(spoilerFree = true), "srv/alice")
        assertTrue(AppSettings.read(p, "srv/alice").spoilerFree)
        assertFalse(AppSettings.read(p, "srv/bob").spoilerFree)
        listOf(AppSettings.Keys.SPOILER_FREE, AppSettings.Keys.HOME_ROW_ORDER, AppSettings.Keys.HOME_ROWS_HIDDEN).forEach {
            assertTrue(it in AppSettings.Keys.PROFILE)
        }
    }
}
