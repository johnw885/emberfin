package com.johnw.emberfin.player

import androidx.compose.ui.geometry.Size
import kotlin.math.abs

/** How the picture fills the screen. Picked in the player and kept until it closes. */
enum class PictureSize(val label: String, val detail: String) {
    FIT("Fit", "The whole picture"),
    FILL("Fill", "Stretched to the screen"),
    ZOOM("Zoom", "Cropped to fill the screen"),
}

/** Where the picture goes. Pure, so it's unit-tested. */
object PictureSizing {
    /** Turns a 2.35:1 film with black bars inside a 16:9 file into a full screen. */
    const val ZOOM_IN = 1.33f

    /** A picture within this share of the screen's shape fills it already. */
    private const val SAME_SHAPE = 0.02f

    /**
     * The size of a picture of [aspect] (width / height), centred on a [width] × [height] screen.
     * [PictureSize.ZOOM] is larger than the screen: what sticks out is cropped.
     */
    fun of(size: PictureSize, aspect: Float, width: Float, height: Float): Size {
        if (width <= 0f || height <= 0f) return Size.Zero
        val screen = width / height
        val shape = if (aspect > 0f) aspect.coerceIn(MIN_ASPECT, MAX_ASPECT) else screen
        val byHeight = Size(height * shape, height)
        val byWidth = Size(width, width / shape)
        val fit = if (screen > shape) byHeight else byWidth
        return when (size) {
            PictureSize.FIT -> fit
            PictureSize.FILL -> Size(width, height)
            PictureSize.ZOOM -> when {
                abs(shape / screen - 1f) <= SAME_SHAPE -> fit * ZOOM_IN
                screen > shape -> byWidth
                else -> byHeight
            }
        }
    }

    private const val MIN_ASPECT = 0.5f
    private const val MAX_ASPECT = 4f
}
