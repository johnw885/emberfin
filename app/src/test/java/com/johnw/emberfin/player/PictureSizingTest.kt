package com.johnw.emberfin.player

import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Test

class PictureSizingTest {
    private fun check(size: PictureSize, aspect: Float, width: Float, height: Float) {
        val actual = PictureSizing.of(size, aspect, 1920f, 1080f)
        assertEquals("width", width, actual.width, 1f)
        assertEquals("height", height, actual.height, 1f)
    }

    @Test fun `Fit shows the whole picture`() {
        check(PictureSize.FIT, 16f / 9, 1920f, 1080f)
        check(PictureSize.FIT, 2.4f, 1920f, 800f)
        check(PictureSize.FIT, 4f / 3, 1440f, 1080f)
    }

    @Test fun `Fill stretches any picture to the screen`() {
        check(PictureSize.FILL, 2.4f, 1920f, 1080f)
        check(PictureSize.FILL, 4f / 3, 1920f, 1080f)
    }

    @Test fun `Zoom covers the screen without stretching`() {
        check(PictureSize.ZOOM, 2.4f, 2592f, 1080f)
        check(PictureSize.ZOOM, 4f / 3, 1920f, 1440f)
    }

    @Test fun `Zoom enlarges a picture that fills the screen already`() {
        check(PictureSize.ZOOM, 16f / 9, 1920f * 1.33f, 1080f * 1.33f)
        // 1920x1088 and the like count as filling it.
        check(PictureSize.ZOOM, 1920f / 1088, 1905.9f * 1.33f, 1080f * 1.33f)
        // A 2.35:1 film inside a 16:9 file: its bars are gone, near enough.
        assertEquals(1080f, 1920 / 2.35f * PictureSizing.ZOOM_IN, 10f)
    }

    @Test fun `odd shapes and an unmeasured screen are safe`() {
        check(PictureSize.FIT, 0f, 1920f, 1080f)
        check(PictureSize.FIT, 40f, 1920f, 480f)
        assertEquals(Size.Zero, PictureSizing.of(PictureSize.ZOOM, 1.78f, 0f, 1080f))
    }
}
