package com.johnw.emberfin.player

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.johnw.emberfin.playback.AudioPlaybackMode
import com.johnw.emberfin.playback.TrickplayFrame
import com.johnw.emberfin.ui.Art
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ChapterInfo
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.MediaStreamType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class PlayerIntegrationTest {
    private val itemId1 = UUID(0L, 1L)
    private val itemId2 = UUID(0L, 2L)

    private fun audioStream(index: Int, codec: String) = MediaStream(
        type = MediaStreamType.AUDIO,
        index = index,
        codec = codec,
        isOriginal = false,
        isInterlaced = false,
        isDefault = false,
        isForced = false,
        isHearingImpaired = false,
        isExternal = false,
        isTextSubtitleStream = false,
        supportsExternalStream = false,
    )

    private fun source(id: String, vararg streams: MediaStream) = MediaSourceInfo(
        id = id,
        protocol = MediaProtocol.FILE,
        type = MediaSourceType.DEFAULT,
        isRemote = false,
        readAtNativeFramerate = false,
        ignoreDts = false,
        ignoreIndex = false,
        genPtsInput = false,
        supportsTranscoding = true,
        supportsDirectStream = true,
        supportsDirectPlay = true,
        isInfiniteStream = false,
        requiresOpening = false,
        requiresClosing = false,
        requiresLooping = false,
        supportsProbing = true,
        mediaStreams = streams.toList(),
        transcodingSubProtocol = MediaStreamProtocol.HTTP,
        hasSegments = false,
        useMostCompatibleTranscodingProfile = false,
    )

    @Test fun `nextUpProgress clamps out-of-range and zero-total values`() {
        assertEquals(0f, nextUpProgress(15_000L, 10_000L), 0.0001f)
        assertEquals(1f, nextUpProgress(-1_000L, 10_000L), 0.0001f)
        assertEquals(1f, nextUpProgress(5_000L, 0L), 0.0001f)
        assertEquals(0.4f, nextUpProgress(6_000L, 10_000L), 0.0001f)
    }

    @Test fun `computeTrickplayCrop handles valid, edge-clamped, and out-of-bounds frames`() {
        assertEquals(
            IntOffset(320, 180) to IntSize(320, 180),
            computeTrickplayCrop(1280, 720, TrickplayFrame(0, 320, 180, 320, 180)),
        )
        // Clamped at bottom-right edge when bitmap is slightly smaller than nominal tile size
        assertEquals(
            IntOffset(300, 170) to IntSize(20, 10),
            computeTrickplayCrop(320, 180, TrickplayFrame(0, 300, 170, 320, 180)),
        )
        // Out-of-bounds origin or zero dimensions return null instead of crashing drawImage
        assertNull(computeTrickplayCrop(320, 180, TrickplayFrame(0, 320, 0, 320, 180)))
        assertNull(computeTrickplayCrop(320, 180, TrickplayFrame(0, 0, 180, 320, 180)))
        assertNull(computeTrickplayCrop(320, 180, TrickplayFrame(0, -1, 0, 320, 180)))
        assertNull(computeTrickplayCrop(0, 180, TrickplayFrame(0, 0, 0, 320, 180)))
    }

    @Test fun `TrickplaySheetKey separates items and media sources`() {
        val k1 = TrickplaySheetKey(itemId1, "src-a", 0)
        val k2 = TrickplaySheetKey(itemId2, "src-a", 0)
        val k3 = TrickplaySheetKey(itemId1, "src-b", 0)
        assertNotEquals(k1, k2)
        assertNotEquals(k1, k3)
        assertEquals(k1, TrickplaySheetKey(itemId1, "src-a", 0))
    }

    @Test fun `audioPlaybackTag maps every AudioPlaybackMode`() {
        assertEquals("Direct", PlayerViewModel.audioPlaybackTag(AudioPlaybackMode.DIRECT))
        assertEquals("Decode on TV", PlayerViewModel.audioPlaybackTag(AudioPlaybackMode.DECODE_ON_TV))
        assertEquals("Server transcode", PlayerViewModel.audioPlaybackTag(AudioPlaybackMode.SERVER_TRANSCODE))
    }

    @Test fun `hasAudioStream allows DTS and TrueHD and respects mediaSourceId`() {
        val item = BaseItemDto(
            id = itemId1,
            type = BaseItemKind.MOVIE,
            mediaSources = listOf(
                source("src-1", audioStream(1, "dts"), audioStream(2, "ac3")),
                source("src-2", audioStream(3, "truehd")),
            ),
        )
        assertTrue(PlayerViewModel.hasAudioStream(item, 1, "src-1"))
        assertTrue(PlayerViewModel.hasAudioStream(item, 3, "src-2"))
        assertFalse(PlayerViewModel.hasAudioStream(item, 3, "src-1"))
        assertTrue(PlayerViewModel.hasAudioStream(item, 3, null))
        assertFalse(PlayerViewModel.hasAudioStream(item, 99, "src-1"))
    }

    @Test fun `chapters need a name, their order and company`() {
        fun chapter(startMs: Long, name: String?, tag: String? = null) = ChapterInfo(startPositionTicks = startMs * 10_000, name = name, imageDateModified = LocalDateTime.MIN, imageTag = tag)
        val item = BaseItemDto(id = itemId1, type = BaseItemKind.MOVIE, chapters = listOf(chapter(0, "Opening", "t0"), chapter(90_000, " ")))
        val still = { index: Int, tag: String -> Art("$index/$tag") }
        assertEquals(
            listOf(Chapter("Opening", 0, Art("0/t0")), Chapter("Chapter 2", 90_000, null)),
            PlayerViewModel.chapters(item, still),
        )
        assertTrue(PlayerViewModel.chapters(item.copy(chapters = item.chapters?.take(1)), still).isEmpty())
        assertTrue(PlayerViewModel.chapters(item.copy(chapters = null), still).isEmpty())
    }

    @Test fun `a version is named by its file, else by its picture`() {
        val video = audioStream(0, "hevc").copy(type = MediaStreamType.VIDEO, displayTitle = "4K HEVC HDR10")
        assertEquals(VersionOption("a", "Director's cut", "4K HEVC HDR10"), PlayerViewModel.versionOption(source("a", video).copy(name = "Director's cut")))
        assertEquals(VersionOption("a", "4K HEVC HDR10", null), PlayerViewModel.versionOption(source("a", video)))
        assertEquals(VersionOption("a", "Version", null), PlayerViewModel.versionOption(source("a")))
    }
}
