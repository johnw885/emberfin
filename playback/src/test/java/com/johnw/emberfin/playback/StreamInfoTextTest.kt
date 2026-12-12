package com.johnw.emberfin.playback

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import org.jellyfin.sdk.model.api.HardwareAccelerationType
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.TranscodeReason
import org.jellyfin.sdk.model.api.TranscodingInfo
import org.jellyfin.sdk.model.api.VideoRangeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamInfoTextTest {
    private val hevc = Fixtures.stream(0, MediaStreamType.VIDEO, "hevc", profile = "Main 10", rangeType = VideoRangeType.HDR10)
    private val eac3 = Fixtures.stream(1, MediaStreamType.AUDIO, "eac3", channels = 6)
    private val direct = StreamFacts(
        playMethod = PlayMethod.DIRECT_PLAY, tier = PlaybackTier.DIRECT_PLAY, sourceContainer = "mkv,webm", sourceBitrate = 24_100_000,
        sourceVideo = hevc, sourceAudio = eac3, videoMime = MimeTypes.VIDEO_H265, width = 3840, height = 2160, frameRate = 23.976f,
        colorTransfer = C.COLOR_TRANSFER_ST2084, videoDecoder = "c2.vendor.hevc.decoder", audioMime = MimeTypes.AUDIO_E_AC3,
        audioChannels = 6, audioOutputEncoding = C.ENCODING_E_AC3, droppedFrames = 3,
    )
    private fun transcode(server: TranscodingInfo? = null) = direct.copy(
        playMethod = PlayMethod.TRANSCODE, tier = PlaybackTier.DIRECT_STREAM, serverTranscode = server,
        transcodeUrl = "/videos/x/master.m3u8?VideoCodec=hevc&SegmentContainer=mp4&VideoBitrate=20000000&AudioBitrate=640000&TranscodeReasons=ContainerNotSupported,AudioCodecNotSupported",
    )
    private fun server(video: Boolean, audio: Boolean) = TranscodingInfo(
        isVideoDirect = video, isAudioDirect = audio, bitrate = 21_000_000, hardwareAccelerationType = HardwareAccelerationType.VAAPI,
        transcodeReasons = listOf(TranscodeReason.VIDEO_RANGE_TYPE_NOT_SUPPORTED),
    )

    @Test fun directPlay() {
        val rows = StreamInfoText.rows(direct).toMap()
        assertEquals("Direct play", rows["Play method"])
        assertEquals("MKV", rows["Container"])
        assertEquals("HEVC Main 10 · 3840×2160 · 23.976 fps", rows["Video"])
        assertEquals("HDR10", rows["Range"])
        assertEquals("E-AC-3 5.1 · passthrough", rows["Audio"])
        assertEquals("24.1 Mbps", rows["Bitrate"])
        assertEquals("3", rows["Dropped frames"])
        assertTrue("Why" !in rows)
    }

    @Test fun transcodeFromUrlBeforeTheServerAnswers() {
        val f = transcode()
        assertEquals("Direct stream", StreamInfoText.method(f))
        assertEquals(listOf("Container not supported", "Audio codec not supported"), StreamInfoText.reasons(f))
        assertEquals("MKV → HLS (fMP4)", StreamInfoText.container(f))
        assertEquals("20.6 Mbps", StreamInfoText.bitrate(f))
    }

    @Test fun transcodeWithTheServersSession() {
        assertEquals("Remux (video and audio copied)", StreamInfoText.method(transcode(server(video = true, audio = true))))
        assertEquals("Direct stream (audio transcoded)", StreamInfoText.method(transcode(server(video = true, audio = false))))
        assertEquals("Transcode (video and audio) (vaapi)", StreamInfoText.method(transcode(server(video = false, audio = false))))
        val f = transcode(server(video = false, audio = false))
        assertEquals(listOf("Video range type not supported"), StreamInfoText.reasons(f))
        assertEquals("21.0 Mbps", StreamInfoText.bitrate(f))
    }

    @Test fun dolbyVision() {
        val dv = hevc.copy(videoRangeType = VideoRangeType.DOVI_WITH_HDR10, dvProfile = 8, dvBlSignalCompatibilityId = 1)
        assertEquals("Dolby Vision P8.1", StreamInfoText.range(direct.copy(sourceVideo = dv, videoMime = MimeTypes.VIDEO_DOLBY_VISION)))
        assertEquals("HDR10 (Dolby Vision P8.1 base layer)", StreamInfoText.range(direct.copy(sourceVideo = dv)))
        assertEquals("Dolby Vision P8.1", StreamInfoText.range(direct.copy(sourceVideo = dv, colorTransfer = null)))
    }

    @Test fun decodedAudio() {
        val f = direct.copy(audioMime = MimeTypes.AUDIO_AAC, audioChannels = 2, audioOutputEncoding = C.ENCODING_PCM_16BIT,
            audioOutputChannels = 2, audioDecoder = "c2.android.aac.decoder")
        val rows = StreamInfoText.rows(f).toMap()
        assertEquals("AAC 2.0 · decoded to PCM 2.0", rows["Audio"])
        assertEquals("c2.android.aac.decoder", rows["Audio decoder"])
    }

    @Test fun reasonText() {
        assertEquals("Container bitrate exceeds limit", StreamInfoText.reasonText("CONTAINER_BITRATE_EXCEEDS_LIMIT"))
        assertEquals("Video level not supported", StreamInfoText.reasonText("VideoLevelNotSupported"))
    }

    @Test fun queryParam() {
        assertEquals("a,b", StreamInfoText.queryParam("/x?y=1&transcodereasons=a%2Cb", "TranscodeReasons"))
        assertEquals(null, StreamInfoText.queryParam("/x", "y"))
    }
}
