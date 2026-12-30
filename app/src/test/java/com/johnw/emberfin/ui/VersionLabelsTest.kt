package com.johnw.emberfin.ui

import com.johnw.emberfin.details.DetailsState
import com.johnw.emberfin.details.VersionPick
import com.johnw.emberfin.details.withKnownVersions
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.VideoRangeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VersionLabelsTest {
    private val gb = 1_073_741_824L

    private fun source(id: String, width: Int? = null, height: Int? = null, range: VideoRangeType = VideoRangeType.SDR, size: Long? = null, name: String? = null, ticks: Long? = null) =
        MediaSourceInfo(
            id = id, name = name, size = size, runTimeTicks = ticks, protocol = MediaProtocol.FILE, type = MediaSourceType.DEFAULT,
            isRemote = false, readAtNativeFramerate = false, ignoreDts = false, ignoreIndex = false, genPtsInput = false,
            supportsTranscoding = true, supportsDirectStream = true, supportsDirectPlay = true, isInfiniteStream = false,
            requiresOpening = false, requiresClosing = false, requiresLooping = false, supportsProbing = true,
            transcodingSubProtocol = MediaStreamProtocol.HTTP, hasSegments = false, useMostCompatibleTranscodingProfile = false,
            mediaStreams = listOfNotNull(
                width?.let {
                    MediaStream(
                        type = MediaStreamType.VIDEO, index = 0, width = it, height = height, videoRangeType = range, isOriginal = false,
                        isInterlaced = false, isDefault = false, isForced = false, isHearingImpaired = false, isExternal = false,
                        isTextSubtitleStream = false, supportsExternalStream = false,
                    )
                },
            ),
        )

    @Test fun `a label says picture and size`() {
        val labels = VersionLabels.of(
            listOf(source("a", 3840, 1600, VideoRangeType.DOVI_WITH_HDR10, 58 * gb, "Long file name"), source("b", 1920, 800, size = 12 * gb)),
        )
        assertEquals(listOf("4K · Dolby Vision · 58 GB", "1080p · 12 GB"), labels)
    }

    @Test fun `versions that read the same get their name`() {
        fun same(id: String, name: String?) = source(id, 3840, 2160, size = 50 * gb, name = name)
        assertEquals(listOf("4K · 50 GB · Theatrical", "4K · 50 GB · Extended"), VersionLabels.of(listOf(same("a", "Theatrical"), same("b", "Extended"))))
        assertEquals(listOf("4K · 50 GB · 1", "4K · 50 GB · 2"), VersionLabels.of(listOf(same("a", null), same("b", " "))))
        assertEquals(listOf("Theatrical", "Version"), VersionLabels.of(listOf(source("a", name = "Theatrical"), source("b"))))
    }

    @Test fun `a cut with only another size gets its name too`() {
        val labels = VersionLabels.of(
            listOf(source("a", 1920, 1080, size = 20 * gb, name = "Theatrical"), source("b", 1920, 1080, size = 22 * gb, name = "Director's Cut"), source("c", 3840, 2160, size = 60 * gb, name = "UHD")),
        )
        assertEquals(listOf("1080p · 20 GB · Theatrical", "1080p · 22 GB · Director's Cut", "4K · 60 GB"), labels)
    }

    @Test fun `resolutions go by width or height`() {
        assertEquals("4K", VersionLabels.resolution(2880, 2160))
        assertEquals("1080p", VersionLabels.resolution(1440, 1080))
        assertEquals("1440p", VersionLabels.resolution(2560, 1440))
        assertEquals("720p", VersionLabels.resolution(1280, 536))
        assertEquals("SD", VersionLabels.resolution(720, 576))
        assertNull(VersionLabels.resolution(0, 0))
    }

    @Test fun `sizes are rounded`() {
        assertEquals("10 GB", VersionLabels.size(gb * 996 / 100))
        assertEquals("700 MB", VersionLabels.size(gb * 700 / 1024))
        assertNull(VersionLabels.size(0))
    }

    // --- The details page ---

    private val film = BaseItemDto(
        id = UUID(0, 1), type = BaseItemKind.MOVIE, runTimeTicks = 100,
        mediaSources = listOf(source("a", 3840, 2160, VideoRangeType.HDR10, ticks = 100), source("b", 1920, 1080, ticks = 90)),
    )

    @Test fun `the page follows the picked version`() {
        val page = DetailsState(playTarget = film)
        assertNull(page.pickedVersion)
        assertEquals(listOf("4K", "HDR10"), ItemFormat.badges(page.playable!!))
        val picked = page.copy(versionPick = VersionPick(film.id, "b"))
        assertEquals("b", picked.pickedVersion)
        assertEquals(listOf("HD"), ItemFormat.badges(picked.playable!!))
        assertEquals(90L, picked.playable?.runTimeTicks)
        assertEquals("the list keeps its order", listOf("a", "b"), picked.versions.map { it.id })
    }

    @Test fun `a pick is for its own title only`() {
        val page = DetailsState(playTarget = film, versionPick = VersionPick(UUID(0, 2), "b"))
        assertNull(page.pickedVersion)
        assertNull(DetailsState(playTarget = film, versionPick = VersionPick(film.id, "gone")).pickedVersion)
    }

    @Test fun `a reload from a list keeps the versions of the same title`() {
        val listed = film.copy(mediaSources = null)
        assertEquals(film.mediaSources, withKnownVersions(listed, film).mediaSources)
        assertNull(withKnownVersions(listed.copy(id = UUID(0, 2)), film).mediaSources)
        assertNull(withKnownVersions(listed, null).mediaSources)
    }
}
