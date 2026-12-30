package com.johnw.emberfin.player

import android.graphics.Typeface
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.view.accessibility.CaptioningManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.media3.common.text.Cue
import androidx.tv.material3.Text

internal data class SystemCaptionDefaults(
    val enabled: Boolean,
    val fontScale: Float,
    val hasForegroundColor: Boolean,
    val foregroundColor: Int,
    val hasBackgroundColor: Boolean,
    val backgroundColor: Int,
    val hasEdgeType: Boolean,
    val edgeType: Int,
    val hasEdgeColor: Boolean,
    val edgeColor: Int,
)

internal data class ResolvedCaptionStyle(
    val scale: Float,
    val foregroundColor: Color,
    val backgroundColor: Color?,
    val shadowColor: Color?,
)

internal fun resolveCaptionStyle(
    appScale: Float,
    appBackground: Boolean,
    hasCustomSubtitles: Boolean,
    system: SystemCaptionDefaults?,
): ResolvedCaptionStyle {
    if (hasCustomSubtitles || system == null || !system.enabled) {
        return ResolvedCaptionStyle(
            scale = appScale,
            foregroundColor = Color.White,
            backgroundColor = if (appBackground) DEFAULT_SUBTITLE_BG else null,
            shadowColor = if (appBackground) null else Color.Black,
        )
    }
    val scale = system.fontScale.takeIf { it > 0f } ?: appScale
    val fg = if (system.hasForegroundColor) Color(system.foregroundColor) else Color.White
    val bg = when {
        system.hasBackgroundColor -> Color(system.backgroundColor).takeIf { it.alpha > 0f }
        appBackground -> DEFAULT_SUBTITLE_BG
        else -> null
    }
    val shadow = when {
        system.hasEdgeType && system.edgeType != CaptioningManager.CaptionStyle.EDGE_TYPE_NONE ->
            if (system.hasEdgeColor) Color(system.edgeColor) else Color.Black
        bg == null -> Color.Black
        else -> null
    }
    return ResolvedCaptionStyle(scale, fg, bg, shadow)
}

internal fun isTopCue(cue: Cue): Boolean =
    (cue.lineType == Cue.LINE_TYPE_FRACTION && cue.line != Cue.DIMEN_UNSET && cue.line < 0.4f) ||
        (cue.lineType == Cue.LINE_TYPE_NUMBER && cue.line != Cue.DIMEN_UNSET && cue.line >= 0f && cue.line < 4f)

internal fun partitionTextCues(cues: List<Cue>): Pair<List<Cue>, List<Cue>> =
    cues.filter { it.bitmap == null && !it.text.isNullOrBlank() }.partition(::isTopCue)

internal fun cueToAnnotatedString(text: CharSequence): AnnotatedString {
    if (text !is Spanned) return AnnotatedString(text.toString())
    return buildAnnotatedString {
        append(text.toString())
        for (span in text.getSpans(0, text.length, Any::class.java)) {
            val start = text.getSpanStart(span).coerceIn(0, text.length)
            val end = text.getSpanEnd(span).coerceIn(start, text.length)
            if (start >= end) continue
            val style = when (span) {
                is StyleSpan -> when (span.style) {
                    Typeface.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
                    Typeface.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
                    Typeface.BOLD_ITALIC -> SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)
                    else -> null
                }
                is UnderlineSpan -> SpanStyle(textDecoration = TextDecoration.Underline)
                is StrikethroughSpan -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                is ForegroundColorSpan -> SpanStyle(color = Color(span.foregroundColor))
                is BackgroundColorSpan -> SpanStyle(background = Color(span.backgroundColor))
                is RelativeSizeSpan -> span.sizeChange.takeIf { it > 0f }?.let { SpanStyle(fontSize = it.em) }
                is TypefaceSpan -> when (span.family?.lowercase()) {
                    "monospace" -> SpanStyle(fontFamily = FontFamily.Monospace)
                    "serif" -> SpanStyle(fontFamily = FontFamily.Serif)
                    "sans-serif" -> SpanStyle(fontFamily = FontFamily.SansSerif)
                    else -> null
                }
                is SuperscriptSpan -> SpanStyle(baselineShift = BaselineShift.Superscript)
                is SubscriptSpan -> SpanStyle(baselineShift = BaselineShift.Subscript)
                else -> null
            }
            if (style != null) addStyle(style, start, end)
        }
    }
}

private val DEFAULT_SUBTITLE_BG = Color(0xB0000000)

private fun CaptioningManager.snapshot(): SystemCaptionDefaults {
    val s = userStyle
    return SystemCaptionDefaults(
        enabled = isEnabled,
        fontScale = fontScale,
        hasForegroundColor = s.hasForegroundColor(),
        foregroundColor = s.foregroundColor,
        hasBackgroundColor = s.hasBackgroundColor(),
        backgroundColor = s.backgroundColor,
        hasEdgeType = s.hasEdgeType(),
        edgeType = s.edgeType,
        hasEdgeColor = s.hasEdgeColor(),
        edgeColor = s.edgeColor,
    )
}

/**
 * Draws ExoPlayer's subtitle cues over the video: text cues (SRT, ASS, VTT) with preserved
 * inline styling and separate top/bottom regions, plus bitmap cues (PGS, VobSub) where the
 * subtitle stream places them. Respects Android's [CaptioningManager] defaults when the user has
 * not customized Emberfin's subtitle settings.
 *
 * @param videoAspect width/height of the picture, so cues land inside the letterboxed frame.
 * @param pictureSize how the picture fills the screen. Bitmap cues are placed and sized with it; text
 *   keeps to the part of the picture that's on screen.
 */
@Composable
fun SubtitleLayer(
    cues: List<Cue>,
    videoAspect: Float,
    scale: Float,
    background: Boolean,
    liftForOverlay: Boolean,
    hasCustomSubtitles: Boolean = true,
    pictureSize: PictureSize = PictureSize.FIT,
) {
    if (cues.isEmpty()) return
    val context = LocalContext.current
    val cm = remember(context) { context.getSystemService(CaptioningManager::class.java) }
    var systemDefaults by remember(cm) { mutableStateOf(cm?.snapshot()) }
    DisposableEffect(cm) {
        if (cm == null) return@DisposableEffect onDispose {}
        val listener = object : CaptioningManager.CaptioningChangeListener() {
            override fun onEnabledChanged(enabled: Boolean) { systemDefaults = cm.snapshot() }
            override fun onFontScaleChanged(fontScale: Float) { systemDefaults = cm.snapshot() }
            override fun onUserStyleChanged(userStyle: CaptioningManager.CaptionStyle) { systemDefaults = cm.snapshot() }
        }
        cm.addCaptioningChangeListener(listener)
        onDispose { cm.removeCaptioningChangeListener(listener) }
    }
    val style = resolveCaptionStyle(scale, background, hasCustomSubtitles, systemDefaults)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val screenW = constraints.maxWidth.toFloat()
        val screenH = constraints.maxHeight.toFloat()
        val (frameW, frameH) = PictureSizing.of(pictureSize, videoAspect, screenW, screenH)
        val frameX = (screenW - frameW) / 2
        val frameY = (screenH - frameH) / 2
        // A zoomed picture is taller than the screen; text goes by what's visible of it.
        val visibleY = frameY.coerceAtLeast(0f)
        val visibleH = screenH - 2 * visibleY

        val bitmapRects = cues.filter { it.bitmap != null }.map { cue ->
            val bmp = cue.bitmap!!
            val w = if (cue.size != Cue.DIMEN_UNSET) cue.size * frameW else bmp.width.toFloat()
            val h = if (cue.bitmapHeight != Cue.DIMEN_UNSET) cue.bitmapHeight * frameH else w * bmp.height / bmp.width
            val x = frameX + anchored(cue.position.takeIf { it != Cue.DIMEN_UNSET } ?: 0.5f, cue.positionAnchor, w / frameW) * frameW
            val y = frameY + anchored(cue.line.takeIf { it != Cue.DIMEN_UNSET && cue.lineType == Cue.LINE_TYPE_FRACTION } ?: 0.9f, cue.lineAnchor, h / frameH) * frameH
            bmp.asImageBitmap() to Rect(Offset(x, y), Size(w, h))
        }
        // Lifted together, so lines that come as separate pictures keep their distance.
        val lift = if (liftForOverlay) bitmapLift(bitmapRects.map { it.second }, screenH) else 0f
        bitmapRects.forEach { (image, rect) ->
            val y = if (rect.center.y > screenH / 2) rect.top - lift else rect.top
            with(density) {
                Canvas(Modifier.offset { IntOffset(rect.left.toInt(), y.toInt()) }.size(rect.width.toDp(), rect.height.toDp())) {
                    drawImage(image, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
                }
            }
        }

        val (topCues, bottomCues) = partitionTextCues(cues)
        val fontPx = screenH * 0.045f * style.scale
        val textStyle = TextStyle(
            color = style.foregroundColor,
            fontSize = with(density) { fontPx.toSp() },
            textAlign = TextAlign.Center,
            shadow = style.shadowColor?.let { Shadow(it, Offset(2f, 2f), 6f) },
        )

        if (topCues.isNotEmpty()) {
            val topInset = visibleY + visibleH * PlayerDimens.SUBTITLE_INSET
            Column(
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = with(density) { topInset.toDp() }, start = PlayerDimens.SubtitleSide, end = PlayerDimens.SubtitleSide),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CueColumnItems(topCues, style.backgroundColor, textStyle)
            }
        }
        if (bottomCues.isNotEmpty()) {
            val bottomInset = visibleY + visibleH * PlayerDimens.SUBTITLE_INSET + if (liftForOverlay) screenH * PlayerDimens.SUBTITLE_LIFT else 0f
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = with(density) { bottomInset.toDp() }, start = PlayerDimens.SubtitleSide, end = PlayerDimens.SubtitleSide),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CueColumnItems(bottomCues, style.backgroundColor, textStyle)
            }
        }
    }
}

@Composable
private fun CueColumnItems(cues: List<Cue>, backgroundColor: Color?, textStyle: TextStyle) {
    cues.forEach { cue ->
        val text = cue.text ?: return@forEach
        val annotated = remember(text) { cueToAnnotatedString(text) }
        Box(
            if (backgroundColor != null) Modifier.background(backgroundColor, RoundedCornerShape(4.dp)).padding(horizontal = 10.dp, vertical = 2.dp)
            else Modifier,
        ) {
            Text(annotated, style = textStyle)
        }
    }
}

/** Converts a cue coordinate plus its anchor into the top/left edge (all as fractions). */
private fun anchored(value: Float, anchor: Int, extent: Float): Float = when (anchor) {
    Cue.ANCHOR_TYPE_MIDDLE -> value - extent / 2
    Cue.ANCHOR_TYPE_END -> value - extent
    else -> value
}

/** How far picture subtitles in the lower half move up to clear the seek bar, in pixels; 0 when they already do. */
internal fun bitmapLift(rects: List<Rect>, screenH: Float): Float {
    val lowest = rects.filter { it.center.y > screenH / 2 }.maxOfOrNull { it.bottom } ?: return 0f
    return (lowest - screenH * (1 - PlayerDimens.SUBTITLE_INSET - PlayerDimens.SUBTITLE_LIFT)).coerceAtLeast(0f)
}
