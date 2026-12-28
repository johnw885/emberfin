package com.johnw.emberfin.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsMasterPlaylistFilterTest {

    @Test fun `strips AllowVideoStreamCopy=false variant when stream-copy variant is present`() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=35885095,VIDEO-RANGE=PQ,CODECS="hvc1.2.4.L153.B0,ac-3",SUPPLEMENTAL-CODECS="dvh1.08.10/db1p",RESOLUTION=3840x1608,FRAME-RATE=23.976
            main.m3u8?VideoCodec=hevc,h264&AudioCodec=ac3&AudioStreamIndex=1&SegmentContainer=mp4
            #EXT-X-STREAM-INF:BANDWIDTH=35885095,VIDEO-RANGE=SDR,CODECS="avc1.424029,ac-3",RESOLUTION=3840x1608,FRAME-RATE=23.976
            main.m3u8?VideoCodec=h264&AudioCodec=ac3&AudioStreamIndex=1&SegmentContainer=mp4&AllowVideoStreamCopy=false
            #EXT-X-IMAGE-STREAM-INF:BANDWIDTH=7973,RESOLUTION=320x134,CODECS="jpeg",URI="Trickplay/320/tiles.m3u8"
        """.trimIndent()

        val filtered = HlsMasterPlaylistFilter.stripVideoTranscodeFallback(master)
        assertTrue(filtered.contains("hvc1.2.4.L153.B0"))
        assertTrue(filtered.contains("Trickplay/320/tiles.m3u8"))
        assertFalse(filtered.contains("AllowVideoStreamCopy=false"))
        assertFalse(filtered.contains("avc1.424029"))
    }

    @Test fun `keeps playlist unchanged when all variants force re-encode`() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=10000000,CODECS="avc1.424029,ac-3"
            main.m3u8?VideoCodec=h264&AllowVideoStreamCopy=false
        """.trimIndent()

        assertEquals(master, HlsMasterPlaylistFilter.stripVideoTranscodeFallback(master))
    }

    @Test fun `keeps single stream-copy variant unchanged`() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=10000000,CODECS="hvc1.2.4.L153.B0,ac-3"
            main.m3u8?VideoCodec=hevc&AudioCodec=ac3
        """.trimIndent()

        assertEquals(master, HlsMasterPlaylistFilter.stripVideoTranscodeFallback(master))
    }

    @Test fun `master playlist URL matching skips explicit TRANSCODE tier URLs`() {
        assertTrue(HlsMasterPlaylistFilter.isMasterPlaylistUrl("http://jf.example:8096/videos/abc/master.m3u8?SegmentContainer=mp4"))
        assertFalse(HlsMasterPlaylistFilter.isMasterPlaylistUrl("http://jf.example:8096/videos/abc/master.m3u8?AllowVideoStreamCopy=false"))
        assertFalse(HlsMasterPlaylistFilter.isMasterPlaylistUrl("http://jf.example:8096/videos/abc/hls1/main/0.mp4"))
        assertFalse(HlsMasterPlaylistFilter.isMasterPlaylistUrl("http://jf.example:8096/videos/abc/main.m3u8?SegmentContainer=mp4"))
    }
}
