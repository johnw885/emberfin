package com.johnw.emberfin.playback

import androidx.media3.common.PlaybackException as Media3Error
import com.johnw.emberfin.playback.Fixtures.dvMovieStreams
import com.johnw.emberfin.playback.Fixtures.source
import com.johnw.emberfin.playback.Fixtures.sub
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FallbackAndTracksTest {
    @Test fun `decoder errors walk the chain`() {
        assertEquals(PlaybackTier.DIRECT_STREAM, FallbackPolicy.onError(Media3Error.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, PlaybackTier.DIRECT_PLAY))
        assertEquals(PlaybackTier.TRANSCODE, FallbackPolicy.onError(Media3Error.ERROR_CODE_DECODER_INIT_FAILED, PlaybackTier.DIRECT_STREAM))
        assertNull(FallbackPolicy.onError(Media3Error.ERROR_CODE_DECODING_FAILED, PlaybackTier.TRANSCODE))
        assertEquals(PlaybackTier.DIRECT_STREAM, FallbackPolicy.onError(Media3Error.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, PlaybackTier.DIRECT_PLAY))
    }

    @Test fun `network errors don't fall back`() {
        assertNull(FallbackPolicy.onError(Media3Error.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackTier.DIRECT_PLAY))
        assertNull(FallbackPolicy.onError(Media3Error.ERROR_CODE_IO_BAD_HTTP_STATUS, PlaybackTier.DIRECT_PLAY))
    }

    @Test fun `copied error codes match Media3`() {
        assertEquals(Media3Error.ERROR_CODE_PARSING_CONTAINER_MALFORMED, FallbackPolicy.ERROR_PARSING_CONTAINER_MALFORMED)
        assertEquals(Media3Error.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, FallbackPolicy.ERROR_PARSING_CONTAINER_UNSUPPORTED)
        assertEquals(Media3Error.ERROR_CODE_DECODER_QUERY_FAILED, FallbackPolicy.ERROR_DECODER_QUERY_FAILED)
        assertEquals(Media3Error.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES, FallbackPolicy.ERROR_DECODING_FORMAT_EXCEEDS_CAPABILITIES)
        assertEquals(Media3Error.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED, FallbackPolicy.ERROR_AUDIO_TRACK_WRITE_FAILED)
    }

    private fun plan(transcoding: Boolean, streams: List<org.jellyfin.sdk.model.api.MediaStream> = dvMovieStreams): StreamPlan {
        val src = source(streams = streams, directPlay = !transcoding, transcodingUrl = if (transcoding) "/master.m3u8" else null)
        return PlaybackNegotiator.decide(
            PlaybackInfoResponse(listOf(src), "ps", null),
            PlaybackRequest(UUID(0, 1), UUID(0, 2), 1, audioStreamIndex = 2),
            "http://s.test",
        ) { _, _ -> "http://s.test/static" }
    }

    @Test fun `direct play audio maps to the n-th embedded audio track`() {
        val p = plan(transcoding = false)
        assertEquals(TrackTarget.Embedded(1), TrackMapper.audio(p, 2))
        assertEquals(TrackTarget.Embedded(0), TrackMapper.audio(p, 1))
        assertEquals(TrackTarget.Renegotiate, TrackMapper.audio(p, 99))
    }

    @Test fun `switching to a SERVER_TRANSCODE audio track in direct-play MKV triggers Renegotiate`() {
        val p = plan(transcoding = false)
        assertEquals(TrackTarget.Renegotiate, TrackMapper.audio(p, 3, requiresServerTranscode = true))
        assertEquals(TrackTarget.Embedded(2), TrackMapper.audio(p, 3, requiresServerTranscode = false))
    }

    @Test fun `transcoded audio change needs a new stream`() {
        val p = plan(transcoding = true)
        assertEquals(TrackTarget.Embedded(0), TrackMapper.audio(p, 2))
        assertEquals(TrackTarget.Renegotiate, TrackMapper.audio(p, 1))
    }

    @Test fun `embedded subtitles map by order, off is off`() {
        val p = plan(transcoding = false)
        assertEquals(TrackTarget.Embedded(0), TrackMapper.subtitle(p, 4))
        assertEquals(TrackTarget.Embedded(1), TrackMapper.subtitle(p, 5))
        assertEquals(TrackTarget.Off, TrackMapper.subtitle(p, -1))
        assertEquals(TrackTarget.Off, TrackMapper.subtitle(p, null))
    }

    @Test fun `external subtitles are side-loaded, unknown formats renegotiate`() {
        val streams = listOf(
            Fixtures.video(),
            Fixtures.audio(1, "ac3"),
            sub(2, "subrip", isExternal = true, deliveryMethod = SubtitleDeliveryMethod.EXTERNAL, deliveryUrl = "/s/2.srt"),
            sub(3, "subrip"),
            sub(4, "dvb_teletext"),
        )
        val p = plan(transcoding = false, streams = streams)
        assertEquals(TrackTarget.SideLoaded("jf-sub-2"), TrackMapper.subtitle(p, 2))
        // The external stream doesn't count when numbering embedded ones.
        assertEquals(TrackTarget.Embedded(0), TrackMapper.subtitle(p, 3))
        assertEquals(TrackTarget.Renegotiate, TrackMapper.subtitle(p, 4))
    }

    @Test fun `embedded subtitle in an HLS stream needs a new stream`() {
        assertEquals(TrackTarget.Renegotiate, TrackMapper.subtitle(plan(transcoding = true), 5))
    }

    @Test fun `leaving a burned-in subtitle needs a new stream, Off included`() {
        val streams = listOf(
            Fixtures.video(),
            Fixtures.audio(1, "ac3"),
            sub(2, "PGSSUB", deliveryMethod = SubtitleDeliveryMethod.ENCODE),
            sub(3, "subrip", isExternal = true, deliveryMethod = SubtitleDeliveryMethod.EXTERNAL, deliveryUrl = "/s/3.srt"),
        )
        val src = source(streams = streams, directPlay = false, transcodingUrl = "/master.m3u8")
        val p = PlaybackNegotiator.decide(
            PlaybackInfoResponse(listOf(src), "ps", null),
            PlaybackRequest(UUID(0, 1), UUID(0, 2), 1, audioStreamIndex = 1, subtitleStreamIndex = 2),
            "http://s.test",
        ) { _, _ -> "http://s.test/static" }
        assertEquals(2, p.burnedSubtitleIndex)
        assertEquals(TrackTarget.BurnedIn, TrackMapper.subtitle(p, 2))
        assertEquals(TrackTarget.Renegotiate, TrackMapper.subtitle(p, null))
        assertEquals(TrackTarget.Renegotiate, TrackMapper.subtitle(p, -1))
        // Side-loaded would show on top of the burned one.
        assertEquals(TrackTarget.Renegotiate, TrackMapper.subtitle(p, 3))
    }

    @Test fun `without a burn-in, off in a transcode stays local`() {
        assertEquals(TrackTarget.Off, TrackMapper.subtitle(plan(transcoding = true), null))
    }

    @Test fun `ordinal ignores other track types`() {
        assertEquals(2, TrackMapper.embeddedOrdinal(dvMovieStreams, MediaStreamType.AUDIO, 3))
        assertNull(TrackMapper.embeddedOrdinal(dvMovieStreams, MediaStreamType.AUDIO, 4))
    }

    @Test fun `fMP4 HLS parsing or IO_UNSPECIFIED falls back to MPEG-TS before TRANSCODE`() {
        assertEquals(
            FallbackPolicy.FallbackStep(PlaybackTier.DIRECT_STREAM, "mp4"),
            FallbackPolicy.onError(Media3Error.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, PlaybackTier.DIRECT_PLAY, "mp4"),
        )
        assertEquals(
            FallbackPolicy.FallbackStep(PlaybackTier.DIRECT_STREAM, "ts"),
            FallbackPolicy.onError(Media3Error.ERROR_CODE_PARSING_CONTAINER_MALFORMED, PlaybackTier.DIRECT_STREAM, "mp4"),
        )
        assertEquals(
            FallbackPolicy.FallbackStep(PlaybackTier.DIRECT_STREAM, "ts"),
            FallbackPolicy.onError(Media3Error.ERROR_CODE_IO_UNSPECIFIED, PlaybackTier.DIRECT_STREAM, "mp4"),
        )
        assertEquals(
            FallbackPolicy.FallbackStep(PlaybackTier.TRANSCODE, "ts"),
            FallbackPolicy.onError(Media3Error.ERROR_CODE_DECODER_INIT_FAILED, PlaybackTier.DIRECT_STREAM, "ts"),
        )
        assertEquals(
            FallbackPolicy.FallbackStep(PlaybackTier.TRANSCODE, "ts"),
            FallbackPolicy.onError(Media3Error.ERROR_CODE_PARSING_CONTAINER_MALFORMED, PlaybackTier.TRANSCODE, "mp4"),
        )
        assertNull(FallbackPolicy.onError(Media3Error.ERROR_CODE_DECODING_FAILED, PlaybackTier.TRANSCODE, "ts"))
        assertNull(FallbackPolicy.onError(Media3Error.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackTier.DIRECT_STREAM, "mp4"))
    }

    @Test fun `B12 - matchEmbeddedGroup matches by language, codec, channels and label before ordinal`() {
        val streams = listOf(
            Fixtures.video(),
            Fixtures.audio(1, "truehd", language = "eng", channels = 8, title = "Main TrueHD"),
            Fixtures.audio(2, "ac3", language = "eng", channels = 6, title = "Compatibility AC3"),
            Fixtures.audio(3, "aac", language = "fra", channels = 2, title = "French"),
        )
        val p = plan(transcoding = false, streams = streams)
        val targetAc3 = TrackMapper.audio(p, 2) as TrackTarget.Embedded
        val ac3Stream = streams.first { it.index == 2 }
        // Simulate ExoPlayer skipping TrueHD so AC-3 moved to index 0 and French moved to index 1.
        val exoGroups = listOf(
            ExoTrackInfo(id = "3", language = "en", mimeType = "audio/ac3", channelCount = 6, label = "Compatibility AC3"),
            ExoTrackInfo(id = "4", language = "fr", mimeType = "audio/mp4a-latm", channelCount = 2, label = "French"),
        )
        assertEquals(0, TrackMapper.matchEmbeddedGroup(ac3Stream, targetAc3.ordinal, exoGroups))
    }

    @Test fun `B12 - matchEmbeddedGroup distinguishes identical codec tracks by label and ordinal`() {
        val main = Fixtures.audio(1, "ac3", language = "eng", channels = 6, title = "Surround 5.1")
        val commentary = Fixtures.audio(2, "ac3", language = "eng", channels = 2, title = "Director Commentary")
        val groups = listOf(
            ExoTrackInfo(id = "2", language = "en", mimeType = "audio/ac3", channelCount = 6, label = "Surround 5.1"),
            ExoTrackInfo(id = "3", language = "en", mimeType = "audio/ac3", channelCount = 2, label = "Director Commentary"),
        )
        assertEquals(0, TrackMapper.matchEmbeddedGroup(main, 0, groups))
        assertEquals(1, TrackMapper.matchEmbeddedGroup(commentary, 1, groups))
    }

    /** Seen in the wild: two English mov_text tracks, both titled "0"; Media3 numbers the file's tracks from 1. */
    @Test fun `tracks that look the same are told apart by their position`() {
        val first = Fixtures.sub(2, "mov_text")
        val second = Fixtures.sub(3, "mov_text")
        for (prefix in listOf("", "0:")) {
            val groups = listOf(3, 4).map { ExoTrackInfo(id = "$prefix$it", language = "en", mimeType = "application/x-quicktime-tx3g", label = "0") }
            assertEquals(0, TrackMapper.matchEmbeddedGroup(first, 0, groups, embeddedCount = 2))
            assertEquals(1, TrackMapper.matchEmbeddedGroup(second, 1, groups, embeddedCount = 2))
        }
        // No usable ids: the position alone decides.
        val noIds = List(2) { ExoTrackInfo(id = null, language = "en", mimeType = "application/x-quicktime-tx3g") }
        assertEquals(1, TrackMapper.matchEmbeddedGroup(second, 1, noIds, embeddedCount = 2))
    }

    @Test fun `with a track missing in ExoPlayer the track number tells the same-looking ones apart`() {
        // Streams 1 (unreadable, left out), 2 and 3 on the server; ExoPlayer has only the last two.
        val groups = listOf("3", "4").map { ExoTrackInfo(id = it, language = "en", mimeType = "audio/eac3", channelCount = 6) }
        val second = Fixtures.audio(2, "eac3", language = "eng", channels = 6)
        val third = Fixtures.audio(3, "eac3", language = "eng", channels = 6)
        assertEquals(0, TrackMapper.matchEmbeddedGroup(second, 1, groups, embeddedCount = 3))
        assertEquals(1, TrackMapper.matchEmbeddedGroup(third, 2, groups, embeddedCount = 3))
    }

    @Test fun `equal counts still lose to a language and codec that both disagree`() {
        val target = Fixtures.audio(2, "ac3", language = "fra", channels = 6)
        val groups = listOf(
            ExoTrackInfo(id = "9", language = "fr", mimeType = "audio/ac3", channelCount = 6),
            ExoTrackInfo(id = "8", language = "en", mimeType = "audio/mp4a-latm", channelCount = 2),
        )
        assertEquals(0, TrackMapper.matchEmbeddedGroup(target, 1, groups, embeddedCount = 2))
    }

    @Test fun `track numbers come from plain and merged ids`() {
        assertEquals(3, TrackMapper.trackNumber("3"))
        assertEquals(4, TrackMapper.trackNumber("0:4"))
        assertNull(TrackMapper.trackNumber("1:jf-sub-7"))
        assertNull(TrackMapper.trackNumber(null))
    }

    @Test fun `an extractor that chokes on the original file falls back to the server's stream`() {
        assertEquals(
            FallbackPolicy.FallbackStep(PlaybackTier.DIRECT_STREAM, "mp4"),
            FallbackPolicy.onError(Media3Error.ERROR_CODE_IO_UNSPECIFIED, PlaybackTier.DIRECT_PLAY, "mp4"),
        )
        assertNull(FallbackPolicy.onError(Media3Error.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackTier.DIRECT_PLAY, "mp4"))
    }

    @Test fun `only container errors rule out direct play for the file's other tracks`() {
        assertEquals(true, FallbackPolicy.isContainerError(Media3Error.ERROR_CODE_PARSING_CONTAINER_MALFORMED))
        assertEquals(true, FallbackPolicy.isContainerError(Media3Error.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertEquals(false, FallbackPolicy.isContainerError(Media3Error.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
        assertEquals(false, FallbackPolicy.isContainerError(Media3Error.ERROR_CODE_DECODER_INIT_FAILED))
    }

    @Test fun `zlib is accepted only for subtitles whose parser inflates`() {
        val algo = MatroskaCompression.ID_CONTENT_COMP_ALGO
        assertEquals(true, MatroskaCompression.isReadable(algo, 0, "S_HDMV/PGS"))
        assertEquals(true, MatroskaCompression.isReadable(algo, 0, "S_VOBSUB"))
        assertEquals(false, MatroskaCompression.isReadable(algo, 0, "S_TEXT/UTF8"))
        assertEquals(false, MatroskaCompression.isReadable(algo, 0, "V_MPEG4/ISO/AVC"))
        assertEquals(false, MatroskaCompression.isReadable(algo, 0, null))
        assertEquals(false, MatroskaCompression.isReadable(algo, 1, "S_HDMV/PGS")) // bzlib
    }
}
