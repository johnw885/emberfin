package com.johnw.emberfin.playback

import com.johnw.emberfin.playback.Fixtures.audio
import com.johnw.emberfin.playback.Fixtures.sub
import com.johnw.emberfin.playback.Fixtures.video
import org.jellyfin.sdk.model.api.MediaStream
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackMemoryTest {
    private val policy = AudioTrackPolicy()

    /** Episode A: English AC-3 + Japanese AAC (default), English and Spanish subtitles. */
    private val episodeA = listOf(
        video(0),
        audio(1, "aac", "jpn", channels = 2, isDefault = true),
        audio(2, "ac3", "eng", channels = 6),
        sub(3, "subrip", "eng"),
        sub(4, "subrip", "spa"),
    )

    /** Episode B: same tracks in another order, plus a TrueHD English track. */
    private val episodeB = listOf(
        video(0),
        audio(1, "truehd", "eng", channels = 8),
        audio(2, "ac3", "eng", channels = 6),
        audio(3, "aac", "jpn", channels = 2, isDefault = true),
        sub(4, "subrip", "spa"),
        sub(5, "subrip", "eng"),
    )

    @Test fun `remembered language finds the same track in another episode`() {
        val pref = TrackPreference(TrackMemory.audioFrom(episodeA, 2), TrackMemory.subtitleFrom(episodeA, 4))
        assertEquals(ResolvedTracks(audioIndex = 2, subtitleIndex = 4), TrackMemory.resolve(pref, episodeB, policy))
    }

    @Test fun `remembered TrueHD track resolves in AUTO mode when FFmpeg is enabled`() {
        val pref = TrackPreference(audio = TrackMemory.audioFrom(episodeB, 1))
        assertEquals(1, TrackMemory.resolve(pref, episodeB, policy).audioIndex)
    }

    @Test fun `remembered TrueHD falls back to AC-3 in OPTICAL_AC3 or when FFmpeg is disabled`() {
        val pref = TrackPreference(audio = AudioPreference("eng", title = "eng truehd"))
        val optical = AudioTrackPolicy(outputMode = AudioOutputMode.OPTICAL_AC3)
        assertEquals(2, TrackMemory.resolve(pref, episodeB, optical).audioIndex)
        val noFfmpeg = AudioTrackPolicy(ffmpegAvailable = false)
        assertEquals(2, TrackMemory.resolve(pref, episodeB, noFfmpeg).audioIndex)
    }

    @Test fun `subtitles off is remembered as off`() {
        val pref = TrackPreference(subtitle = TrackMemory.subtitleFrom(episodeA, null))
        assertEquals(SubtitlePreference.Off, pref.subtitle)
        assertEquals(-1, TrackMemory.resolve(pref, episodeB, policy).subtitleIndex)
    }

    @Test fun `a missing language falls back to the usual choice`() {
        val pref = TrackPreference(
            audio = AudioPreference("fra", null),
            subtitle = SubtitlePreference.On("fra", forced = false, title = null, codec = "subrip"),
        )
        assertEquals(ResolvedTracks(null, null), TrackMemory.resolve(pref, episodeB, policy))
    }

    @Test fun `forced subtitles stay forced`() {
        val streams: List<MediaStream> = listOf(
            video(0),
            audio(1, "eac3", "eng"),
            sub(2, "subrip", "eng"),
            sub(3, "subrip", "eng").copy(isForced = true),
        )
        val pref = TrackPreference(subtitle = SubtitlePreference.On("eng", forced = true, title = null, codec = "subrip"))
        assertEquals(3, TrackMemory.resolve(pref, streams, policy).subtitleIndex)
    }

    @Test fun `no preference changes nothing`() {
        assertEquals(ResolvedTracks(null, null), TrackMemory.resolve(null, episodeA, policy))
    }

    /** On an optical output the server converts the AAC 5.1; the stereo commentary plays directly. */
    @Test fun `the main track isn't swapped for a commentary that plays directly`() {
        val optical = AudioTrackPolicy(outputMode = AudioOutputMode.OPTICAL_AC3)
        val streams = listOf(video(0), audio(1, "aac", "eng", channels = 6), audio(2, "aac", "eng", channels = 2, title = "Commentary"))
        assertEquals(1, TrackMemory.resolve(TrackPreference(TrackMemory.audioFrom(streams, 1)), streams, optical).audioIndex)
        assertEquals(2, TrackMemory.resolve(TrackPreference(TrackMemory.audioFrom(streams, 2)), streams, optical).audioIndex)
        // An episode without a commentary: its normal sound.
        assertEquals(1, TrackMemory.resolve(TrackPreference(TrackMemory.audioFrom(streams, 2)), streams.take(2), optical).audioIndex)
    }

    @Test fun `a remembered language the server must convert is still that language`() {
        val optical = AudioTrackPolicy(outputMode = AudioOutputMode.OPTICAL_AC3)
        val streams = listOf(video(0), audio(1, "ac3", "eng", channels = 6), audio(2, "dts", "jpn", channels = 6))
        assertEquals(2, TrackMemory.resolve(TrackPreference(TrackMemory.audioFrom(streams, 2)), streams, optical).audioIndex)
    }
}
