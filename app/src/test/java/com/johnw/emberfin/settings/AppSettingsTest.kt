package com.johnw.emberfin.settings

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.johnw.emberfin.playback.FrameRateMode
import com.johnw.emberfin.playback.PlaybackSettings
import com.johnw.emberfin.playback.SegmentAction
import org.jellyfin.sdk.model.api.MediaSegmentType
import org.junit.Assert.assertEquals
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
            maxBitrate = 20_000_000, preferAtmos = false, frameRateMode = FrameRateMode.ALWAYS,
            segmentActions = PlaybackSettings.DEFAULT_SEGMENT_ACTIONS + (MediaSegmentType.INTRO to SegmentAction.AUTO_SKIP),
            autoplayNext = false, stillWatching = false, subtitleScale = 1.25f, subtitleBackground = false, billboardTrailers = false,
        )
        val p = mutablePreferencesOf()
        AppSettings.write(p, s)
        assertEquals(s, AppSettings.read(p))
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
        val p = mutablePreferencesOf(AppSettings.Keys.FRAME_RATE to "SOMETIMES", AppSettings.Keys.MAX_BITRATE to 0)
        val s = AppSettings.read(p)
        assertEquals(FrameRateMode.SEAMLESS, s.frameRateMode)
        assertEquals(PlaybackSettings.DEFAULT_MAX_BITRATE, s.maxBitrate)
    }

    @Test fun `playback settings follow the app settings`() {
        val pb = AppSettings(maxBitrate = 10_000_000, frameRateMode = FrameRateMode.OFF, subtitleScale = 0.8f).playback()
        assertEquals(10_000_000, pb.maxStreamingBitrate)
        assertEquals(FrameRateMode.OFF, pb.frameRateMode)
        assertEquals(0.8f, pb.subtitleScale)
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

    @Test fun `segment actions are per profile`() {
        val p = mutablePreferencesOf()
        val a = AppSettings.read(p, "srv/alice")
        AppSettings.write(p, a.copy(segmentActions = a.segmentActions + (MediaSegmentType.INTRO to SegmentAction.AUTO_SKIP)), "srv/alice")
        assertEquals(SegmentAction.AUTO_SKIP, AppSettings.read(p, "srv/alice").segmentActions[MediaSegmentType.INTRO])
        assertEquals(PlaybackSettings.DEFAULT_SEGMENT_ACTIONS[MediaSegmentType.INTRO], AppSettings.read(p, "srv/bob").segmentActions[MediaSegmentType.INTRO])
    }

    @Test fun `every profile key is scoped under p slash`() {
        AppSettings.Keys.PROFILE.forEach {
            assertEquals("p/k/${it.name}", AppSettings.Keys.scoped(it, "k").name)
        }
        assertTrue(AppSettings.Keys.MAX_BITRATE !in AppSettings.Keys.PROFILE)
    }
}
