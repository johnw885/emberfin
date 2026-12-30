package com.johnw.emberfin.player

import android.graphics.Color as AndroidColor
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em
import androidx.media3.common.text.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleLayerTest {

    private class FakeSpanned(
        private val raw: String,
        private val entries: List<Entry>,
    ) : Spanned, CharSequence by raw {
        data class Entry(val span: Any, val start: Int, val end: Int, val flags: Int = 0)

        override fun <T : Any?> getSpans(start: Int, end: Int, type: Class<T>?): Array<T> {
            @Suppress("UNCHECKED_CAST")
            return entries
                .filter { it.end > start && it.start < end && (type == null || type.isInstance(it.span)) }
                .map { it.span }
                .toTypedArray() as Array<T>
        }

        override fun getSpanStart(tag: Any?): Int = entries.firstOrNull { it.span === tag }?.start ?: -1
        override fun getSpanEnd(tag: Any?): Int = entries.firstOrNull { it.span === tag }?.end ?: -1
        override fun getSpanFlags(tag: Any?): Int = entries.firstOrNull { it.span === tag }?.flags ?: 0
        override fun nextSpanTransition(start: Int, limit: Int, type: Class<*>?): Int = limit
        override fun toString(): String = raw
    }

    @Test fun `partitionTextCues separates top and bottom cues simultaneously`() {
        val topSign = Cue.Builder().setText("SIGN").setLine(0.1f, Cue.LINE_TYPE_FRACTION).build()
        val topRow = Cue.Builder().setText("TOP").setLine(1f, Cue.LINE_TYPE_NUMBER).build()
        val bottomLine = Cue.Builder().setText("Dialogue").setLine(0.9f, Cue.LINE_TYPE_FRACTION).build()
        val unsetLine = Cue.Builder().setText("Default bottom").build()
        val blankCue = Cue.Builder().setText("   ").build()

        val (top, bottom) = partitionTextCues(listOf(topSign, bottomLine, topRow, unsetLine, blankCue))
        assertEquals(listOf("SIGN", "TOP"), top.map { it.text.toString() })
        assertEquals(listOf("Dialogue", "Default bottom"), bottom.map { it.text.toString() })
    }

    @Test fun `cueToAnnotatedString preserves Spanned formatting`() {
        val boldSpan = object : StyleSpan(Typeface.BOLD) { override fun getStyle(): Int = Typeface.BOLD }
        val italicSpan = object : StyleSpan(Typeface.ITALIC) { override fun getStyle(): Int = Typeface.ITALIC }
        val fgSpan = object : ForegroundColorSpan(AndroidColor.YELLOW) { override fun getForegroundColor(): Int = AndroidColor.YELLOW }
        val bgSpan = object : BackgroundColorSpan(AndroidColor.BLUE) { override fun getBackgroundColor(): Int = AndroidColor.BLUE }
        val monoSpan = object : TypefaceSpan("monospace") { override fun getFamily(): String = "monospace" }
        val sizeSpan = object : RelativeSizeSpan(1.5f) { override fun getSizeChange(): Float = 1.5f }

        val spanned = FakeSpanned(
            raw = "Bold Italic Under Strike Color Mono Sub Sup Big",
            entries = listOf(
                FakeSpanned.Entry(boldSpan, 0, 4),
                FakeSpanned.Entry(italicSpan, 5, 11),
                FakeSpanned.Entry(UnderlineSpan(), 12, 17),
                FakeSpanned.Entry(StrikethroughSpan(), 18, 24),
                FakeSpanned.Entry(fgSpan, 25, 30),
                FakeSpanned.Entry(bgSpan, 25, 30),
                FakeSpanned.Entry(monoSpan, 31, 35),
                FakeSpanned.Entry(SubscriptSpan(), 36, 39),
                FakeSpanned.Entry(SuperscriptSpan(), 40, 43),
                FakeSpanned.Entry(sizeSpan, 44, 47),
            ),
        )

        val out = cueToAnnotatedString(spanned)
        assertEquals("Bold Italic Under Strike Color Mono Sub Sup Big", out.text)
        assertTrue(out.spanStyles.any { it.start == 0 && it.end == 4 && it.item.fontWeight == FontWeight.Bold })
        assertTrue(out.spanStyles.any { it.start == 5 && it.end == 11 && it.item.fontStyle == FontStyle.Italic })
        assertTrue(out.spanStyles.any { it.start == 12 && it.end == 17 && it.item.textDecoration == TextDecoration.Underline })
        assertTrue(out.spanStyles.any { it.start == 18 && it.end == 24 && it.item.textDecoration == TextDecoration.LineThrough })
        assertTrue(out.spanStyles.any { it.start == 25 && it.end == 30 && it.item.color == Color(AndroidColor.YELLOW) })
        assertTrue(out.spanStyles.any { it.start == 25 && it.end == 30 && it.item.background == Color(AndroidColor.BLUE) })
        assertTrue(out.spanStyles.any { it.start == 31 && it.end == 35 && it.item.fontFamily == FontFamily.Monospace })
        assertTrue(out.spanStyles.any { it.start == 36 && it.end == 39 && it.item.baselineShift == BaselineShift.Subscript })
        assertTrue(out.spanStyles.any { it.start == 40 && it.end == 43 && it.item.baselineShift == BaselineShift.Superscript })
        assertTrue(out.spanStyles.any { it.start == 44 && it.end == 47 && it.item.fontSize == 1.5f.em })
    }

    @Test fun `resolveCaptionStyle uses CaptioningManager defaults only when uncustomized and enabled`() {
        val system = SystemCaptionDefaults(
            enabled = true,
            fontScale = 1.4f,
            hasForegroundColor = true,
            foregroundColor = AndroidColor.YELLOW,
            hasBackgroundColor = true,
            backgroundColor = AndroidColor.TRANSPARENT,
            hasEdgeType = true,
            edgeType = CaptioningManager.CaptionStyle.EDGE_TYPE_DROP_SHADOW,
            hasEdgeColor = true,
            edgeColor = AndroidColor.BLACK,
        )

        val uncustomized = resolveCaptionStyle(appScale = 1f, appBackground = true, hasCustomSubtitles = false, system = system)
        assertEquals(1.4f, uncustomized.scale, 0.001f)
        assertEquals(Color(AndroidColor.YELLOW), uncustomized.foregroundColor)
        assertNull(uncustomized.backgroundColor)
        assertEquals(Color(AndroidColor.BLACK), uncustomized.shadowColor)

        val customized = resolveCaptionStyle(appScale = 1.25f, appBackground = true, hasCustomSubtitles = true, system = system)
        assertEquals(1.25f, customized.scale, 0.001f)
        assertEquals(Color.White, customized.foregroundColor)
        assertEquals(Color(0xB0000000), customized.backgroundColor)
        assertNull(customized.shadowColor)

        val systemDisabled = resolveCaptionStyle(
            appScale = 1f,
            appBackground = false,
            hasCustomSubtitles = false,
            system = system.copy(enabled = false),
        )
        assertEquals(1f, systemDisabled.scale, 0.001f)
        assertEquals(Color.White, systemDisabled.foregroundColor)
        assertNull(systemDisabled.backgroundColor)
        assertEquals(Color.Black, systemDisabled.shadowColor)
    }

    @Test fun `picture subtitles clear the seek bar and nothing else moves`() {
        val low = Rect(600f, 800f, 1300f, 860f)
        val lowest = Rect(600f, 870f, 1300f, 930f)
        val top = Rect(600f, 60f, 1300f, 120f)
        assertEquals(930f - 1080f * 0.82f, bitmapLift(listOf(top, low, lowest), 1080f), 0.5f)
        assertEquals(0f, bitmapLift(listOf(Rect(600f, 700f, 1300f, 800f)), 1080f), 0f)
        assertEquals(0f, bitmapLift(listOf(top), 1080f), 0f)
        assertEquals(0f, bitmapLift(emptyList(), 1080f), 0f)
    }
}
