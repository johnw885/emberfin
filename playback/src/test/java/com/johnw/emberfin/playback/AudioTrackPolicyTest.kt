package com.johnw.emberfin.playback

import com.johnw.emberfin.playback.Fixtures.audio
import com.johnw.emberfin.playback.Fixtures.dvMovieStreams
import org.jellyfin.sdk.model.api.AudioSpatialFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTrackPolicyTest {
    private val policy = AudioTrackPolicy()

    @Test fun `AUTO with FFmpeg chooses lossless TrueHD over AC-3 compatibility track`() {
        assertEquals(AudioChoice.Track(1), policy.choose(dvMovieStreams, "eng"))
    }

    @Test fun `OPTICAL_AC3 chooses AC-3 over TrueHD and DTS`() {
        val optical = AudioTrackPolicy(outputMode = AudioOutputMode.OPTICAL_AC3)
        assertEquals(AudioChoice.Track(2), optical.choose(dvMovieStreams, "eng"))
    }

    @Test fun `FFmpeg disabled chooses AC-3 over TrueHD and DTS`() {
        val noFfmpeg = AudioTrackPolicy(ffmpegAvailable = false)
        assertEquals(AudioChoice.Track(2), noFfmpeg.choose(dvMovieStreams, "eng"))
    }

    @Test fun `menu exposes all audio tracks including TrueHD and DTS`() {
        val menu = policy.menuTracks(dvMovieStreams).map { it.index }
        assertEquals(listOf(1, 2, 3), menu)
    }

    @Test fun `menuTrackEntries reports playback mode per track and audio output mode`() {
        val autoEntries = AudioTrackPolicy(
            outputMode = AudioOutputMode.AUTO,
            passthroughCodecs = setOf("ac3", "eac3"),
            ffmpegAvailable = true,
        ).menuTrackEntries(dvMovieStreams)
        assertEquals(
            listOf(
                1 to AudioPlaybackMode.DECODE_ON_TV,
                2 to AudioPlaybackMode.DIRECT,
                3 to AudioPlaybackMode.DECODE_ON_TV,
            ),
            autoEntries.map { it.stream.index to it.mode },
        )

        val opticalEntries = AudioTrackPolicy(outputMode = AudioOutputMode.OPTICAL_AC3).menuTrackEntries(dvMovieStreams)
        assertEquals(
            listOf(
                1 to AudioPlaybackMode.SERVER_TRANSCODE,
                2 to AudioPlaybackMode.DIRECT,
                3 to AudioPlaybackMode.SERVER_TRANSCODE,
            ),
            opticalEntries.map { it.stream.index to it.mode },
        )

        val decodePcmEntries = AudioTrackPolicy(outputMode = AudioOutputMode.DECODE_PCM).menuTrackEntries(dvMovieStreams)
        assertTrue(decodePcmEntries.all { it.mode == AudioPlaybackMode.DECODE_ON_TV })
    }

    @Test fun `B1 - English DTS main track beats foreign AC-3 and English commentary`() {
        val streams = listOf(
            audio(1, "ac3", language = "fra", channels = 6),
            audio(2, "ac3", language = "eng", channels = 2, title = "Director's Commentary"),
            audio(3, "dts", language = "eng", channels = 6),
        )
        assertEquals(AudioChoice.Track(3), policy.choose(streams, "eng"))
        // Even with FFmpeg disabled, prefer transcoding the English main track over foreign or commentary!
        val noFfmpeg = AudioTrackPolicy(ffmpegAvailable = false)
        assertEquals(AudioChoice.TranscodeFrom(3), noFfmpeg.choose(streams, "eng"))
    }

    @Test fun `B1 - ISO-639-1 and ISO-639-2 language codes match`() {
        val streams = listOf(
            audio(1, "eac3", language = "fr", channels = 6),
            audio(2, "dts", language = "en", channels = 6),
        )
        assertEquals(AudioChoice.Track(2), policy.choose(streams, "eng"))
        assertEquals(AudioChoice.Track(1), policy.choose(streams, "fra"))
    }

    @Test fun `DD+ Atmos beats DD+ beats AC-3 beats AAC`() {
        val streams = listOf(
            audio(1, "aac", channels = 2),
            audio(2, "ac3"),
            audio(3, "eac3"),
            audio(4, "eac3", spatial = AudioSpatialFormat.DOLBY_ATMOS, channels = 8),
        )
        assertEquals(AudioChoice.Track(4), policy.choose(streams, "eng"))
        assertEquals(AudioChoice.Track(3), policy.choose(streams.filter { it.index != 4 }, "eng"))
        assertEquals(AudioChoice.Track(2), policy.choose(streams.filter { it.index <= 2 }, "eng"))
    }

    @Test fun `Atmos preference off treats DD+ tracks alike`() {
        val streams = listOf(
            audio(1, "eac3", channels = 6),
            audio(2, "eac3", profile = "Dolby Digital Plus + Dolby Atmos", channels = 6),
        )
        assertEquals(AudioChoice.Track(2), policy.choose(streams, "eng"))
        assertEquals(AudioChoice.Track(1), AudioTrackPolicy(preferAtmos = false).choose(streams, "eng"))
    }

    @Test fun `preferred language wins over codec`() {
        val streams = listOf(audio(1, "eac3", language = "fra"), audio(2, "ac3", language = "eng"))
        assertEquals(AudioChoice.Track(2), policy.choose(streams, "eng"))
        assertEquals(AudioChoice.Track(1), policy.choose(streams, "fra"))
    }

    @Test fun `unknown language falls back to all tracks`() {
        val streams = listOf(audio(1, "aac", language = "fra"), audio(2, "ac3", language = "deu"))
        assertEquals(AudioChoice.Track(2), policy.choose(streams, "jpn"))
    }

    @Test fun `commentary loses to the main track`() {
        val streams = listOf(audio(1, "eac3", channels = 2, title = "Director's Commentary"), audio(2, "ac3"))
        assertEquals(AudioChoice.Track(2), policy.choose(streams, "eng"))
    }

    @Test fun `TrueHD or DTS only plays directly with FFmpeg and transcodes when FFmpeg disabled`() {
        val streams = listOf(audio(1, "dts", channels = 6), audio(2, "truehd", channels = 8, isDefault = true))
        assertEquals(AudioChoice.Track(2), policy.choose(streams, "eng"))
        assertEquals(AudioChoice.TranscodeFrom(2), AudioTrackPolicy(ffmpegAvailable = false).choose(streams, "eng"))
        assertEquals(2, policy.menuTracks(streams).size)
    }

    @Test fun `no audio`() {
        assertEquals(AudioChoice.None, policy.choose(listOf(Fixtures.video()), "eng"))
    }

    @Test fun `direct play codecs respect FFmpeg flag and optical mode`() {
        val withFfmpeg = policy.directPlayCodecs(setOf("flac", "aac", "ac3", "eac3"))
        assertTrue("truehd" in withFfmpeg)
        assertTrue("dts" in withFfmpeg)
        assertTrue("dca" in withFfmpeg)
        assertTrue("pcm_s16le" in withFfmpeg)

        val withoutFfmpeg = AudioTrackPolicy(ffmpegAvailable = false)
            .directPlayCodecs(setOf("flac", "truehd", "aac", "dts", "ac3", "eac3", "mlp", "dca"))
        assertEquals(listOf("eac3", "ac3", "aac", "flac"), withoutFfmpeg)

        val optical = AudioTrackPolicy(outputMode = AudioOutputMode.OPTICAL_AC3)
            .directPlayCodecs(setOf("eac3", "ac3", "aac", "truehd", "dts"))
        assertEquals(listOf("ac3", "aac", "mp3"), optical)

        val opticalWithEac3 = AudioTrackPolicy(
            outputMode = AudioOutputMode.OPTICAL_AC3,
            passthroughCodecs = setOf("ac3", "eac3"),
        ).directPlayCodecs(setOf("eac3", "ac3", "aac", "truehd", "dts"))
        assertEquals(listOf("eac3", "ac3", "aac", "mp3"), opticalWithEac3)
        assertEquals(
            AudioPlaybackMode.DIRECT,
            AudioTrackPolicy(outputMode = AudioOutputMode.OPTICAL_AC3, passthroughCodecs = setOf("ac3", "eac3"))
                .playbackMode(audio(1, "eac3", channels = 6)),
        )

        val manualNoFfmpeg = AudioTrackPolicy(
            outputMode = AudioOutputMode.MANUAL,
            passthroughCodecs = setOf("ac3", "dts"),
            ffmpegAvailable = false,
        ).directPlayCodecs(setOf("ac3", "aac", "alac"))
        assertFalse("alac" in manualNoFfmpeg)
        assertTrue("ac3" in manualNoFfmpeg)
        assertTrue("dts" in manualNoFfmpeg)
    }
}
