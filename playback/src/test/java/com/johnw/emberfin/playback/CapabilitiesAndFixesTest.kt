package com.johnw.emberfin.playback

import android.view.Display
import androidx.media3.common.MimeTypes
import com.johnw.emberfin.playback.Fixtures.audio
import com.johnw.emberfin.playback.Fixtures.source
import com.johnw.emberfin.playback.Fixtures.video
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.jellyfin.sdk.model.api.TrickplayInfoDto
import org.jellyfin.sdk.model.api.VideoRangeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilitiesAndFixesTest {

    @Test fun `B11 - parseAudioCapabilities detects DTS, DTS-HD, DTS-UHD P2, TrueHD, E-AC-3 JOC, E-AC-3, AC-3 and channels`() {
        val parsed = AndroidDeviceCapabilities.parseAudioCapabilities(
            supportsAc3 = true,
            supportsEac3 = true,
            supportsEac3Joc = true,
            supportsDts = true,
            supportsDtsHd = true,
            supportsDtsUhdP2 = true,
            supportsTrueHd = true,
            rawMaxChannels = 8,
            platformAudioCodecs = setOf("aac", "opus"),
        )
        assertTrue(parsed.atmosPassthrough)
        assertEquals(8, parsed.maxAudioChannels)
        listOf("ac3", "eac3", "dts", "dca", "dts-hd", "truehd", "mlp")
            .forEach { assertTrue(it, it in parsed.passthroughCodecs) }
        assertTrue("aac" in parsed.audioCodecs)
        assertTrue("opus" in parsed.audioCodecs)

        val clamped = AndroidDeviceCapabilities.parseAudioCapabilities(
            supportsAc3 = false,
            supportsEac3 = false,
            supportsEac3Joc = false,
            supportsDts = false,
            supportsDtsHd = false,
            supportsDtsUhdP2 = false,
            supportsTrueHd = false,
            rawMaxChannels = 12,
        )
        assertEquals(8, clamped.maxAudioChannels)
        assertFalse(clamped.atmosPassthrough)
        assertTrue(clamped.passthroughCodecs.isEmpty())
    }

    @Test fun `B11 - readHdrFormats checks display HDR types and DV decoder availability`() {
        val types = setOf(
            Display.HdrCapabilities.HDR_TYPE_HDR10,
            Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS,
            Display.HdrCapabilities.HDR_TYPE_HLG,
            Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION,
        )
        val withoutDvDecoder = AndroidDeviceCapabilities.readHdrFormats(types, hasDolbyVisionDecoder = false)
        assertEquals(setOf(HdrFormat.HDR10, HdrFormat.HDR10_PLUS, HdrFormat.HLG), withoutDvDecoder)

        val withDvDecoder = AndroidDeviceCapabilities.readHdrFormats(types, hasDolbyVisionDecoder = true)
        assertEquals(setOf(HdrFormat.HDR10, HdrFormat.HDR10_PLUS, HdrFormat.HLG, HdrFormat.DOLBY_VISION), withDvDecoder)
    }

    @Test fun `B2 - DV Profile 7 decodes base layer on direct play and direct-stream video copies, not video re-encodes`() {
        val p7Streams = listOf(video(0, range = VideoRangeType.DOVI_WITH_EL), audio(1, "dts", channels = 8))

        val directPlay = PlaybackNegotiator.decide(
            PlaybackInfoResponse(listOf(source(streams = p7Streams, directPlay = true)), "ps", null),
            PlaybackRequest(UUID(0, 1), UUID(0, 2), 120_000_000, audioStreamIndex = 1),
            "http://s.test",
        ) { _, _ -> "http://s.test/static" }
        assertTrue(DolbyVisionPolicy.decodeBaseLayerOnly(directPlay))

        val remuxAudioOnly = PlaybackNegotiator.decide(
            PlaybackInfoResponse(
                listOf(
                    source(
                        streams = p7Streams,
                        directPlay = false,
                        transcodingUrl = "/videos/1/master.m3u8?SegmentContainer=mp4&TranscodeReasons=AudioCodecNotSupported,ContainerNotSupported",
                    ),
                ),
                "ps",
                null,
            ),
            PlaybackRequest(UUID(0, 1), UUID(0, 2), 120_000_000, tier = PlaybackTier.DIRECT_STREAM, audioStreamIndex = 1),
            "http://s.test",
        ) { _, _ -> "http://s.test/static" }
        assertTrue(DolbyVisionPolicy.decodeBaseLayerOnly(remuxAudioOnly))

        val videoTranscodeReason = PlaybackNegotiator.decide(
            PlaybackInfoResponse(
                listOf(
                    source(
                        streams = p7Streams,
                        directPlay = false,
                        transcodingUrl = "/videos/1/master.m3u8?SegmentContainer=mp4&TranscodeReasons=VideoCodecNotSupported",
                    ),
                ),
                "ps",
                null,
            ),
            PlaybackRequest(UUID(0, 1), UUID(0, 2), 120_000_000, tier = PlaybackTier.DIRECT_STREAM, audioStreamIndex = 1),
            "http://s.test",
        ) { _, _ -> "http://s.test/static" }
        assertFalse(DolbyVisionPolicy.decodeBaseLayerOnly(videoTranscodeReason))

        val fullTranscodeTier = remuxAudioOnly.copy(tier = PlaybackTier.TRANSCODE)
        assertFalse(DolbyVisionPolicy.decodeBaseLayerOnly(fullTranscodeTier))
    }

    @Test fun `B7 - Trickplay from rejects zero or negative frame width and height`() {
        val baseItem = org.jellyfin.sdk.model.api.BaseItemDto(
            id = UUID(0, 1),
            type = org.jellyfin.sdk.model.api.BaseItemKind.MOVIE,
            trickplay = mapOf(
                "src1" to mapOf(
                    "0" to TrickplayInfoDto(width = 0, height = 180, tileWidth = 5, tileHeight = 5, thumbnailCount = 10, interval = 10_000, bandwidth = 1),
                ),
            ),
        )
        assertNull(Trickplay.from(baseItem, "src1"))

        val zeroHeight = baseItem.copy(
            trickplay = mapOf(
                "src1" to mapOf(
                    "320" to TrickplayInfoDto(width = 320, height = 0, tileWidth = 5, tileHeight = 5, thumbnailCount = 10, interval = 10_000, bandwidth = 1),
                ),
            ),
        )
        assertNull(Trickplay.from(zeroHeight, "src1"))
    }

    @Test fun `B19f - StreamStats reset clears cached decoder, track, and bandwidth`() {
        val stats = StreamStats()
        val time = androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime(0L, androidx.media3.common.Timeline.EMPTY, 0, null, 0L, androidx.media3.common.Timeline.EMPTY, 0, null, 0L, 0L)
        stats.onVideoDecoderInitialized(time, "c2.hevc", 0L, 0L)
        stats.onAudioDecoderInitialized(time, "ffmpeg", 0L, 0L)
        stats.onBandwidthEstimate(time, 100, 1000L, 25_000_000L)
        assertEquals("c2.hevc", stats.videoDecoder)
        assertEquals("ffmpeg", stats.audioDecoder)
        assertEquals(25_000_000L, stats.bandwidthBps)

        stats.reset()
        assertNull(stats.videoDecoder)
        assertNull(stats.audioDecoder)
        assertNull(stats.audioTrack)
        assertNull(stats.bandwidthBps)
    }

    @Test fun `StreamInfoText formats DTS, TrueHD and ALAC MIME types cleanly`() {
        assertEquals("DTS", StreamInfoText.audioCodec(MimeTypes.AUDIO_DTS))
        assertEquals("DTS-HD", StreamInfoText.audioCodec(MimeTypes.AUDIO_DTS_HD))
        assertEquals("TrueHD", StreamInfoText.audioCodec(MimeTypes.AUDIO_TRUEHD))
        assertEquals("ALAC", StreamInfoText.audioCodec(MimeTypes.AUDIO_ALAC))
    }
}
