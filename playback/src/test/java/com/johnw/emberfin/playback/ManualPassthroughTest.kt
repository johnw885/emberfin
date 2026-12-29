package com.johnw.emberfin.playback

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException as Media3Error
import com.johnw.emberfin.playback.Fixtures.audio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualPassthroughTest {
    private val none = PassthroughCodecs(ac3 = false, eac3 = false, atmos = false, dts = false, dtsHd = false, trueHd = false)
    private val caps = DeviceCapabilities(
        videoDecoders = emptyList(),
        hdr = emptySet(),
        audioCodecs = setOf("aac"),
        maxAudioChannels = 2,
        atmosPassthrough = false,
        passthroughCodecs = emptySet(),
    )

    private fun manual(codecs: PassthroughCodecs = PassthroughCodecs(), failed: Set<String> = emptySet()) =
        PlaybackSettings(audioOutputMode = AudioOutputMode.MANUAL, passthroughCodecs = codecs, failedPassthrough = failed)

    private fun encodings(codecs: PassthroughCodecs) = ManualPassthrough.encodings(codecs) - C.ENCODING_PCM_16BIT

    @Test fun `each codec choice maps to its encodings`() {
        assertEquals(setOf(C.ENCODING_PCM_16BIT), ManualPassthrough.encodings(none))
        assertEquals(setOf(C.ENCODING_AC3), encodings(none.copy(ac3 = true)))
        assertEquals(setOf(C.ENCODING_E_AC3), encodings(none.copy(eac3 = true)))
        assertEquals(setOf(C.ENCODING_E_AC3, C.ENCODING_E_AC3_JOC), encodings(none.copy(atmos = true)))
        assertEquals(setOf(C.ENCODING_DTS), encodings(none.copy(dts = true)))
        assertEquals(setOf(C.ENCODING_DTS, C.ENCODING_DTS_HD), encodings(none.copy(dtsHd = true)))
        assertEquals(setOf(C.ENCODING_DOLBY_TRUEHD), encodings(none.copy(trueHd = true)))
    }

    @Test fun `atmos goes out as plain E-AC-3 where the device has no Atmos encoding`() {
        val e = ManualPassthrough.encodings(none.copy(atmos = true), atmosEncoding = false)
        assertEquals(setOf(C.ENCODING_PCM_16BIT, C.ENCODING_E_AC3), e)
    }

    @Test fun `every codec the policy calls Direct has an encoding`() {
        val mimes = mapOf(
            MimeTypes.AUDIO_AC3 to C.ENCODING_AC3, MimeTypes.AUDIO_E_AC3 to C.ENCODING_E_AC3,
            MimeTypes.AUDIO_DTS to C.ENCODING_DTS, MimeTypes.AUDIO_TRUEHD to C.ENCODING_DOLBY_TRUEHD,
        )
        listOf(none, PassthroughCodecs(), none.copy(atmos = true), none.copy(dtsHd = true), none.copy(trueHd = true)).forEach { choice ->
            mimes.forEach { (mime, encoding) ->
                val direct = ManualPassthrough.codecsFor(mime).any { it in choice.toCodecSet() }
                assertEquals("$mime $choice", direct, encoding in ManualPassthrough.encodings(choice))
            }
        }
    }

    @Test fun `an audio output failure names the forced codec, once`() {
        val init = Media3Error.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
        assertEquals(setOf("eac3"), FallbackPolicy.failedPassthrough(init, MimeTypes.AUDIO_E_AC3_JOC, manual()))
        assertEquals(setOf("eac3"), FallbackPolicy.failedPassthrough(Media3Error.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED, MimeTypes.AUDIO_E_AC3, manual()))
        // Already decoded, not forced, not manual, not an audio-output error: the normal chain.
        val none = emptySet<String>()
        assertEquals(none, FallbackPolicy.failedPassthrough(init, MimeTypes.AUDIO_E_AC3, manual(failed = setOf("eac3"))))
        assertEquals(none, FallbackPolicy.failedPassthrough(init, MimeTypes.AUDIO_DTS, manual()))
        assertEquals(none, FallbackPolicy.failedPassthrough(init, MimeTypes.AUDIO_AAC, manual()))
        assertEquals(none, FallbackPolicy.failedPassthrough(init, null, manual()))
        assertEquals(none, FallbackPolicy.failedPassthrough(init, MimeTypes.AUDIO_E_AC3, PlaybackSettings()))
        assertEquals(none, FallbackPolicy.failedPassthrough(Media3Error.ERROR_CODE_DECODING_FAILED, MimeTypes.AUDIO_E_AC3, manual()))
    }

    @Test fun `a failed codec is decoded on the TV and keeps direct play`() {
        val settings = manual(failed = setOf("eac3"))
        val before = AudioTrackPolicy.from(manual(), caps, ffmpegAvailable = true)
        val after = AudioTrackPolicy.from(settings, caps, ffmpegAvailable = true)
        assertEquals(AudioPlaybackMode.DIRECT, before.playbackMode(audio(1, "eac3")))
        assertEquals(AudioPlaybackMode.DECODE_ON_TV, after.playbackMode(audio(1, "eac3")))
        assertEquals(AudioPlaybackMode.DIRECT, after.playbackMode(audio(2, "ac3")))

        val profile = DeviceProfileBuilder.from(caps, settings, ffmpegAvailable = true).build(120_000_000)
        assertTrue("eac3" in profile.directPlayProfiles.single().audioCodec!!.split(","))
        assertEquals("ac3,aac", profile.transcodingProfiles.single().audioCodec)
    }

    @Test fun `without FFmpeg the server transcodes a failed codec`() {
        val settings = manual(failed = setOf("eac3"))
        val policy = AudioTrackPolicy.from(settings, caps, ffmpegAvailable = false)
        assertEquals(AudioPlaybackMode.SERVER_TRANSCODE, policy.playbackMode(audio(1, "eac3")))
        val profile = DeviceProfileBuilder.from(caps, settings, ffmpegAvailable = false).build(120_000_000)
        assertFalse("eac3" in profile.directPlayProfiles.single().audioCodec!!.split(","))
    }
}
