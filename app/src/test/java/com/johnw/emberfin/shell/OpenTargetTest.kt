package com.johnw.emberfin.shell

import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenTargetTest {
    private fun item(kind: BaseItemKind, folder: Boolean? = null) = BaseItemDto(id = UUID(0, 1), type = kind, isFolder = folder)

    @Test fun `folders and libraries open as folders and never reach the player`() {
        listOf(BaseItemKind.FOLDER, BaseItemKind.COLLECTION_FOLDER, BaseItemKind.USER_VIEW, BaseItemKind.PHOTO_ALBUM).forEach {
            assertEquals(OpenTarget.Folder, openTarget(item(it)))
            assertEquals(OpenTarget.Folder, playTarget(item(it)))
            assertTrue(isContainerKind(it))
            assertFalse(opensDetails(it))
        }
        // A kind the app doesn't list, but the server says it's a folder.
        assertEquals(OpenTarget.Folder, openTarget(item(BaseItemKind.STUDIO, folder = true)))
        assertEquals(OpenTarget.Folder, playTarget(item(BaseItemKind.STUDIO, folder = true)))
    }

    @Test fun `series, seasons and collections open details even though they are folders on the server`() {
        listOf(BaseItemKind.SERIES, BaseItemKind.SEASON, BaseItemKind.BOX_SET, BaseItemKind.PLAYLIST).forEach {
            assertEquals(OpenTarget.Details, openTarget(item(it, folder = true)))
            assertEquals(OpenTarget.Details, playTarget(item(it, folder = true)))
        }
    }

    @Test fun `videos play, movies open details but can be played`() {
        listOf(BaseItemKind.VIDEO, BaseItemKind.MUSIC_VIDEO).forEach { assertEquals(OpenTarget.Player, openTarget(item(it, folder = false))) }
        assertEquals(OpenTarget.Details, openTarget(item(BaseItemKind.MOVIE)))
        assertEquals(OpenTarget.Player, playTarget(item(BaseItemKind.MOVIE)))
        assertEquals(OpenTarget.Player, playTarget(item(BaseItemKind.EPISODE)))
    }

    @Test fun `More info never plays anything`() {
        listOf(BaseItemKind.VIDEO, BaseItemKind.MUSIC_VIDEO, BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.BOX_SET).forEach {
            assertEquals(OpenTarget.Details, infoTarget(item(it)))
        }
        assertEquals(OpenTarget.Folder, infoTarget(item(BaseItemKind.FOLDER)))
    }
}
