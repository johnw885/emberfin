package com.johnw.emberfin.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/** Behind the title and the controls; the middle of the picture stays untouched. */
private val overlayScrim by lazy { verticalScrim(0f to 0.75f, 0.12f to 0.45f, 0.24f to 0f, 0.66f to 0f, 0.84f to 0.55f, 1f to 0.88f) }

/** Behind a panel of cards along the bottom. */
private val panelScrim by lazy { verticalScrim(0f to 0f, 0.35f to 0.8f, 1f to 0.95f) }

/** The overlay's top and bottom scrims. Goes under the subtitles, which it would otherwise dim. */
@Composable
fun BoxScope.PlayerScrims() {
    Box(Modifier.matchParentSize().scrim { overlayScrim })
}

/** Darkens a panel that rises from the bottom edge (Episodes). */
internal fun Modifier.panelScrim(): Modifier = scrim { panelScrim }

private fun Modifier.scrim(bitmap: () -> ImageBitmap): Modifier = drawBehind {
    drawImage(bitmap(), dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
}

/**
 * A black top-to-bottom gradient of (position, alpha) [stops] as one small bitmap, made once and
 * stretched: like `HeroScrims`, because large gradient layers are slow on the Google TV Streamer.
 */
private fun verticalScrim(vararg stops: Pair<Float, Float>): ImageBitmap {
    val w = 96
    val h = 270
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val paint = Paint().apply {
        isDither = true
        shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            IntArray(stops.size) { Color.Black.copy(alpha = stops[it].second).toArgb() },
            FloatArray(stops.size) { stops[it].first },
            Shader.TileMode.CLAMP,
        )
    }
    Canvas(bitmap).drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
    return bitmap.asImageBitmap()
}
