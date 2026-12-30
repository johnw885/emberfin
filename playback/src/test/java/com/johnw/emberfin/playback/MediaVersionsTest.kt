package com.johnw.emberfin.playback

import com.johnw.emberfin.playback.Fixtures.audio
import com.johnw.emberfin.playback.Fixtures.source
import com.johnw.emberfin.playback.Fixtures.sub
import com.johnw.emberfin.playback.Fixtures.video
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaSegmentType
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.jellyfin.sdk.model.api.TrickplayInfoDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaVersionsTest {
    private val a = "0".repeat(31) + "a"
    private val b = "0".repeat(31) + "b"
    private val dashedB = "00000000-0000-0000-0000-00000000000B"
    private val itemId = UUID(0L, 10L)
    private val item = BaseItemDto(id = itemId, type = BaseItemKind.MOVIE, mediaSources = listOf(source(id = a), source(id = b)))

    @Test fun `only a title with several real versions offers a choice`() {
        assertEquals(listOf(a, b), MediaVersions.choices(item).map { it.id })
        assertTrue(MediaVersions.choices(item.copy(mediaSources = listOf(source(id = a)))).isEmpty())
        val placeholder = source(id = b).copy(type = MediaSourceType.PLACEHOLDER)
        assertTrue(MediaVersions.choices(item.copy(mediaSources = listOf(source(id = a), placeholder))).isEmpty())
        assertTrue(MediaVersions.choices(item.copy(mediaSources = null)).isEmpty())
    }

    @Test fun `a version that's gone falls back to the usual one`() {
        assertEquals(b, MediaVersions.pick(item, b))
        assertEquals(b, MediaVersions.pick(item, dashedB))
        assertNull(MediaVersions.pick(item, "f".repeat(32)))
        assertNull(MediaVersions.pick(item, null))
    }

    @Test fun `chapters and markers come from the version's own item`() {
        assertEquals(itemId, MediaVersions.itemId(item, null))
        assertEquals(UUID(0L, 11L), MediaVersions.itemId(item, b))
        // An id that isn't an item's: no other version's chapters, but a single version is the item itself.
        assertNull(MediaVersions.itemId(item, "stream-1"))
        assertEquals(itemId, MediaVersions.itemId(item.copy(mediaSources = listOf(source(id = "stream-1"))), "stream-1"))
    }

    @Test fun `the position is kept, but not past a shorter version's end`() {
        val hour = 3_600_000L
        assertEquals(hour, MediaVersions.startIn(hour, 2 * hour * 10_000))
        assertEquals(hour - MediaVersions.END_MARGIN_MS, MediaVersions.startIn(2 * hour, hour * 10_000))
        assertEquals(0, MediaVersions.startIn(5_000, 4_000 * 10_000L))
        assertEquals("length unknown", 5_000, MediaVersions.startIn(5_000, null))
        assertEquals(0, MediaVersions.startIn(-40, 2 * hour * 10_000))
    }

    @Test fun `the same tracks are found again under other indexes`() {
        val from = listOf(video(0), audio(1, "eac3", "eng"), audio(2, "ac3", "fra"), sub(3, "subrip", "eng"), sub(4, "subrip", "fra"))
        val to = listOf(video(0), audio(1, "ac3", "fra"), audio(2, "eac3", "eng"), sub(3, "subrip", "fra"), sub(4, "subrip", "eng"))
        val picked = TrackPreference(TrackMemory.audioFrom(from, 2), TrackMemory.subtitleFrom(from, 4))
        assertEquals(ResolvedTracks(1, 3), TrackMemory.resolve(picked, to, AudioTrackPolicy()))
        val off = TrackPreference(TrackMemory.audioFrom(from, 1), TrackMemory.subtitleFrom(from, null))
        assertEquals(ResolvedTracks(2, -1), TrackMemory.resolve(off, to, AudioTrackPolicy()))
    }

    // --- Thumbnails ---

    private fun tiles(count: Int) =
        mapOf("320" to TrickplayInfoDto(width = 320, height = 180, tileWidth = 10, tileHeight = 10, thumbnailCount = count, interval = 10_000, bandwidth = 1))

    @Test fun `thumbnails are never another version's`() {
        val both = item.copy(trickplay = mapOf(a to tiles(100), b to tiles(200)))
        assertEquals(200, Trickplay.from(both, b)?.info?.thumbnailCount)
        assertEquals(200, Trickplay.from(both, dashedB)?.info?.thumbnailCount)
        assertNull(Trickplay.from(item.copy(trickplay = mapOf(a to tiles(100))), b))
        assertEquals("no version named: the first", 100, Trickplay.from(both, null)?.info?.thumbnailCount)
        assertNull(Trickplay.from(item, null))
    }

    // --- Quality ---

    private fun plan(bitrate: Int?, transcoding: Boolean = false) = PlaybackNegotiator.decide(
        PlaybackInfoResponse(
            listOf(source(directPlay = !transcoding, transcodingUrl = if (transcoding) "/master.m3u8" else null).copy(bitrate = bitrate)), "ps", null,
        ),
        PlaybackRequest(itemId, UUID(0, 2), 1),
        "http://s.test",
    ) { _, _ -> "http://s.test/static" }

    @Test fun `the picked quality replaces the TV's setting until it's cleared`() {
        val settings = PlaybackSettings(maxStreamingBitrate = 40_000_000)
        assertEquals(4_000_000, SessionQuality.maxBitrate(4_000_000, settings))
        assertEquals(120_000_000, SessionQuality.maxBitrate(120_000_000, settings))
        assertEquals(40_000_000, SessionQuality.maxBitrate(null, settings))
        assertEquals(10_000_000, SessionQuality.clean(10_000_000))
        assertNull(SessionQuality.clean(123))
        assertNull(SessionQuality.clean(null))
    }

    @Test fun `an original file under the new cap keeps playing`() {
        assertFalse(SessionQuality.needsNewStream(plan(bitrate = 18_000_000), 20_000_000))
        assertTrue(SessionQuality.needsNewStream(plan(bitrate = 18_000_000), 10_000_000))
        assertTrue(SessionQuality.needsNewStream(plan(bitrate = null), 120_000_000))
        assertTrue(SessionQuality.needsNewStream(plan(bitrate = 18_000_000, transcoding = true), 20_000_000))
    }

    // --- Seek bar shading ---

    @Test fun `the seek bar shades believable segments only`() {
        val hour = 3_600_000L
        val intro = Segment(MediaSegmentType.INTRO, 60_000, 120_000)
        val earlyOutro = Segment(MediaSegmentType.OUTRO, hour / 2, hour)
        val outro = Segment(MediaSegmentType.OUTRO, hour - 120_000, hour + 500)
        val noise = Segment(MediaSegmentType.RECAP, 10_000, 10_500)
        assertEquals(listOf(intro, outro.copy(endMs = hour)), Segment.forSeekBar(listOf(outro, earlyOutro, noise, intro), hour))
        assertTrue(Segment.forSeekBar(listOf(intro, outro), 0).isEmpty())
    }
}
