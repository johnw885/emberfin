package com.johnw.emberfin.playback

import org.jellyfin.sdk.model.api.CodecType
import org.jellyfin.sdk.model.api.DeviceProfile
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.ProfileConditionValue
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import org.jellyfin.sdk.model.api.VideoRangeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceProfileBuilderTest {
    private val streamer = DeviceCapabilities(
        videoDecoders = listOf(
            VideoDecoder("hevc", 153, true, 3840, 2160),
            VideoDecoder("h264", 52, false, 3840, 2160),
            VideoDecoder("av1", null, true, 3840, 2160),
            VideoDecoder("vp9", null, true, 3840, 2160),
        ),
        hdr = setOf(HdrFormat.HDR10, HdrFormat.HDR10_PLUS, HdrFormat.HLG, HdrFormat.DOLBY_VISION),
        audioCodecs = setOf("eac3", "ac3", "aac", "opus"),
        maxAudioChannels = 8,
        atmosPassthrough = true,
        passthroughCodecs = setOf("eac3", "ac3"),
    )

    private fun DeviceProfile.rangeTypesFor(codec: String): List<String> =
        codecProfiles!!.first { it.codec == codec && it.type == CodecType.VIDEO }
            .conditions!!.first { it.property == ProfileConditionValue.VIDEO_RANGE_TYPE }.value!!.split("|")

    @Test fun `AUTO with FFmpeg allows TrueHD, MLP, DTS and LPCM direct play`() {
        val audio = DeviceProfileBuilder(streamer, ffmpegEnabled = true)
            .build(120_000_000).directPlayProfiles!!.single().audioCodec!!.split(",")
        listOf("eac3", "truehd", "mlp", "dts", "dca", "ac3", "aac", "opus", "pcm_s16le", "pcm_s24le", "pcm_s32le")
            .forEach { assertTrue(it, it in audio) }
    }

    @Test fun `AUTO with FFmpeg disabled drops TrueHD, MLP and DTS`() {
        val policy = AudioTrackPolicy(ffmpegAvailable = false)
        val audio = DeviceProfileBuilder(streamer, audioPolicy = policy, ffmpegEnabled = false)
            .build(120_000_000).directPlayProfiles!!.single().audioCodec!!.split(",")
        assertFalse("truehd" in audio)
        assertFalse("dts" in audio)
        assertFalse("mlp" in audio)
        assertTrue("eac3" in audio)
        assertTrue("pcm_s16le" in audio)
    }

    @Test fun `OPTICAL_AC3 allows E-AC-3 direct play when Atmos supported and restricts transcode audio to AC-3 and AAC at 6 channels`() {
        val withAtmos = PlaybackSettings(audioOutputMode = AudioOutputMode.OPTICAL_AC3, preferAtmos = true)
        val profileAtmos = DeviceProfileBuilder.from(streamer, withAtmos).build(120_000_000)
        assertEquals(listOf("eac3", "ac3", "aac", "mp3"), profileAtmos.directPlayProfiles!!.single().audioCodec!!.split(","))
        val t = profileAtmos.transcodingProfiles!!.single()
        assertEquals("ac3,aac", t.audioCodec)
        assertEquals("6", t.maxAudioChannels)
        val videoAudioCond = profileAtmos.codecProfiles!!.first { it.type == CodecType.VIDEO_AUDIO }
            .conditions!!.first { it.property == ProfileConditionValue.AUDIO_CHANNELS }
        assertEquals("6", videoAudioCond.value)

        val strictAc3 = PlaybackSettings(audioOutputMode = AudioOutputMode.OPTICAL_AC3, preferAtmos = false)
        val profileStrict = DeviceProfileBuilder.from(streamer, strictAc3).build(120_000_000)
        assertEquals(listOf("ac3", "aac", "mp3"), profileStrict.directPlayProfiles!!.single().audioCodec!!.split(","))
        assertEquals("ac3,aac", profileStrict.transcodingProfiles!!.single().audioCodec)
    }

    @Test fun `DECODE_PCM allows FFmpeg codecs and LPCM`() {
        val settings = PlaybackSettings(audioOutputMode = AudioOutputMode.DECODE_PCM)
        val profile = DeviceProfileBuilder.from(streamer, settings).build(120_000_000)
        val directAudio = profile.directPlayProfiles!!.single().audioCodec!!.split(",")
        listOf("truehd", "dts", "dca", "eac3", "ac3", "flac", "alac", "pcm_s16le", "pcm_s24le", "pcm_s32le")
            .forEach { assertTrue(it, it in directAudio) }
    }

    @Test fun `MANUAL mode respects user PassthroughCodecs`() {
        val settings = PlaybackSettings(
            audioOutputMode = AudioOutputMode.MANUAL,
            passthroughCodecs = PassthroughCodecs(ac3 = true, eac3 = false, atmos = false, dts = true, dtsHd = false, trueHd = false),
        )
        val profile = DeviceProfileBuilder.from(streamer, settings).build(120_000_000)
        val directAudio = profile.directPlayProfiles!!.single().audioCodec!!.split(",")
        assertTrue("ac3" in directAudio)
        assertTrue("dts" in directAudio)
        assertFalse("eac3" in directAudio)
        assertFalse("truehd" in directAudio)
        assertEquals("ac3,aac", profile.transcodingProfiles!!.single().audioCodec)
    }

    @Test fun `VIDEO_AUDIO CodecProfile enforces maxAudioChannels`() {
        val profile = DeviceProfileBuilder(streamer.copy(maxAudioChannels = 6)).build(120_000_000)
        val videoAudio = profile.codecProfiles!!.single { it.type == CodecType.VIDEO_AUDIO }
        val maxCh = videoAudio.conditions!!.single { it.property == ProfileConditionValue.AUDIO_CHANNELS }
        assertEquals("6", maxCh.value)
    }

    @Test fun `OPTICAL_AC3 forces 6 audio channels even when HDMI EDID reports 2ch`() {
        val caps2ch = streamer.copy(maxAudioChannels = 2)
        val settings = PlaybackSettings(audioOutputMode = AudioOutputMode.OPTICAL_AC3)
        val profile = DeviceProfileBuilder.from(caps2ch, settings).build(120_000_000)
        assertEquals("6", profile.transcodingProfiles!!.single().maxAudioChannels)
        val videoAudioMax = profile.codecProfiles!!.single { it.type == CodecType.VIDEO_AUDIO && it.codec == null }
            .conditions!!.single { it.property == ProfileConditionValue.AUDIO_CHANNELS }.value
        assertEquals("6", videoAudioMax)
    }

    /** An AAC 5.1 track direct-played on the optical output, as stereo PCM. */
    @Test fun `OPTICAL_AC3 direct-plays AAC and MP3 only up to stereo, other modes don't limit them`() {
        fun aacLimit(mode: AudioOutputMode) =
            DeviceProfileBuilder.from(streamer, PlaybackSettings(audioOutputMode = mode)).build(120_000_000)
                .codecProfiles!!.singleOrNull { it.type == CodecType.VIDEO_AUDIO && it.codec == "aac,mp3" }
                ?.conditions?.singleOrNull { it.property == ProfileConditionValue.AUDIO_CHANNELS }?.value
        assertEquals("2", aacLimit(AudioOutputMode.OPTICAL_AC3))
        listOf(AudioOutputMode.AUTO, AudioOutputMode.DECODE_PCM, AudioOutputMode.MANUAL).forEach { assertEquals(it.name, null, aacLimit(it)) }
    }

    @Test fun `MANUAL preserves surround channel count above 2ch HDMI EDID when passthrough codecs enabled`() {
        val caps2ch = streamer.copy(maxAudioChannels = 2)

        val ac3Dts = PlaybackSettings(
            audioOutputMode = AudioOutputMode.MANUAL,
            passthroughCodecs = PassthroughCodecs(ac3 = true, eac3 = false, atmos = false, dts = true, dtsHd = false, trueHd = false),
        )
        val profile6 = DeviceProfileBuilder.from(caps2ch, ac3Dts).build(120_000_000)
        assertEquals("6", profile6.transcodingProfiles!!.single().maxAudioChannels)
        assertEquals(
            "6",
            profile6.codecProfiles!!.single { it.type == CodecType.VIDEO_AUDIO }
                .conditions!!.single { it.property == ProfileConditionValue.AUDIO_CHANNELS }.value,
        )

        val trueHdProfile = PlaybackSettings(
            audioOutputMode = AudioOutputMode.MANUAL,
            passthroughCodecs = PassthroughCodecs(ac3 = true, eac3 = true, atmos = true, dts = true, dtsHd = true, trueHd = true),
        )
        val profile8 = DeviceProfileBuilder.from(caps2ch, trueHdProfile).build(120_000_000)
        assertEquals("8", profile8.transcodingProfiles!!.single().maxAudioChannels)
        assertEquals(
            "8",
            profile8.codecProfiles!!.single { it.type == CodecType.VIDEO_AUDIO }
                .conditions!!.single { it.property == ProfileConditionValue.AUDIO_CHANNELS }.value,
        )
    }

    @Test fun `MANUAL mode with FFmpeg disabled omits alac from direct play profile`() {
        val settings = PlaybackSettings(
            audioOutputMode = AudioOutputMode.MANUAL,
            passthroughCodecs = PassthroughCodecs(ac3 = true, eac3 = false, atmos = false, dts = true, dtsHd = false, trueHd = false),
            ffmpegAudioEnabled = false,
        )
        val profile = DeviceProfileBuilder.from(streamer, settings, ffmpegAvailable = false).build(120_000_000)
        val directAudio = profile.directPlayProfiles!!.single().audioCodec!!.split(",")
        assertFalse("alac" in directAudio)
        assertTrue("ac3" in directAudio)
        assertTrue("dts" in directAudio)
    }

    @Test fun `video codecs and containers`() {
        val dp = DeviceProfileBuilder(streamer).build(120_000_000).directPlayProfiles!!.single()
        assertEquals("hevc,h264,av1,vp9", dp.videoCodec)
        assertTrue("mkv" in dp.container.split(","))
    }

    @Test fun `DV P5, P7 and P8 declared, invalid DV left out`() {
        val ranges = DeviceProfileBuilder(streamer).build(120_000_000).rangeTypesFor("hevc")
        listOf(
            VideoRangeType.SDR, VideoRangeType.HDR10, VideoRangeType.HDR10_PLUS, VideoRangeType.HLG, VideoRangeType.DOVI,
            VideoRangeType.DOVI_WITH_HDR10, VideoRangeType.DOVI_WITH_HDR10_PLUS, VideoRangeType.DOVI_WITH_HLG, VideoRangeType.DOVI_WITH_SDR,
            VideoRangeType.DOVI_WITH_EL, VideoRangeType.DOVI_WITH_ELHDR10_PLUS,
        ).forEach { assertTrue(it.serialName, it.serialName in ranges) }
        assertFalse(VideoRangeType.DOVI_INVALID.serialName in ranges)
    }

    @Test fun `range type names match the server's spelling`() {
        val ranges = DeviceProfileBuilder(streamer).build(120_000_000).rangeTypesFor("hevc")
        assertTrue("DOVIWithHDR10" in ranges)
        assertTrue("HDR10Plus" in ranges)
    }

    @Test fun `HDR10-only display keeps DV profile 8 via its base layer but drops profile 5`() {
        val caps = streamer.copy(hdr = setOf(HdrFormat.HDR10))
        val ranges = DeviceProfileBuilder(caps).build(120_000_000).rangeTypesFor("hevc")
        assertTrue("DOVIWithHDR10" in ranges)
        assertFalse("DOVI" in ranges)
        assertFalse("HLG" in ranges)
    }

    @Test fun `SDR display declares no HDR so the server tone-maps`() {
        val ranges = DeviceProfileBuilder(streamer.copy(hdr = emptySet())).build(120_000_000).rangeTypesFor("hevc")
        assertEquals(listOf("SDR", "DOVIWithSDR"), ranges)
    }

    @Test fun `h264 is SDR 8-bit only`() {
        val profile = DeviceProfileBuilder(streamer).build(120_000_000)
        assertEquals(listOf("SDR"), profile.rangeTypesFor("h264"))
        val depth = profile.codecProfiles!!.first { it.codec == "h264" }.conditions!!.first { it.property == ProfileConditionValue.VIDEO_BIT_DEPTH }
        assertEquals("8", depth.value)
    }

    @Test fun `hevc level comes from the decoder`() {
        val level = DeviceProfileBuilder(streamer).build(120_000_000).codecProfiles!!.first { it.codec == "hevc" }
            .conditions!!.first { it.property == ProfileConditionValue.VIDEO_LEVEL }
        assertEquals("153", level.value)
    }

    @Test fun `transcodes default to HLS fMP4 and support MPEG-TS fallback`() {
        val primary = DeviceProfileBuilder(streamer).build(120_000_000).transcodingProfiles!!.single()
        assertEquals(MediaStreamProtocol.HLS, primary.protocol)
        assertEquals("mp4", primary.container)
        assertEquals("hevc,h264", primary.videoCodec)
        assertEquals("eac3,ac3,aac", primary.audioCodec)
        assertEquals("8", primary.maxAudioChannels)

        val fallback = DeviceProfileBuilder(streamer).build(120_000_000, hlsContainer = "ts").transcodingProfiles!!.single()
        assertEquals("ts", fallback.container)
    }

    @Test fun `quality cap sets both bitrate limits`() {
        val p = DeviceProfileBuilder(streamer).build(20_000_000)
        assertEquals(20_000_000, p.maxStreamingBitrate)
        assertEquals(20_000_000, p.maxStaticBitrate)
    }

    @Test fun `subtitles - bitmap formats embedded, text formats external`() {
        val subs = DeviceProfileBuilder(streamer).build(120_000_000).subtitleProfiles!!
        assertTrue(subs.any { it.format == "pgssub" && it.method == SubtitleDeliveryMethod.EMBED })
        assertTrue(subs.any { it.format == "ass" && it.method == SubtitleDeliveryMethod.EXTERNAL })
        assertFalse(subs.any { it.format == "pgssub" && it.method == SubtitleDeliveryMethod.EXTERNAL })
    }

    @Test fun `device without HEVC transcodes to h264`() {
        val caps = streamer.copy(videoDecoders = listOf(VideoDecoder("h264", 42, false, 1920, 1080)), audioCodecs = setOf("aac"), passthroughCodecs = emptySet())
        val t = DeviceProfileBuilder(caps).build(10_000_000).transcodingProfiles!!.single()
        assertEquals("h264", t.videoCodec)
        assertEquals("aac", t.audioCodec)
    }
}
