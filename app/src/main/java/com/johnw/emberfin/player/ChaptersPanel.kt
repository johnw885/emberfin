package com.johnw.emberfin.player

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.johnw.emberfin.playback.Trickplay
import com.johnw.emberfin.ui.EmberfinColors
import com.johnw.emberfin.ui.EmberfinIcons
import com.johnw.emberfin.ui.RemoteImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient

/**
 * Thumbnails for chapters the server has no still of. They come out of the trickplay sheets, which
 * are far too big to keep one per card: a sheet is loaded once, one at a time, its chapters' pictures
 * are copied out off the main thread, and the sheet is dropped.
 */
class ChapterFrames(
    private val context: Context,
    private val trickplay: Trickplay,
    private val chapters: List<Chapter>,
    private val api: ApiClient,
    private val authorizationHeader: String,
    private val sheets: TrickplaySheets,
) {
    private val frames = LruCache<Long, ImageBitmap>(MAX_FRAMES)
    private val loading = Mutex()

    /** The first picture after the start: the one before still shows the previous chapter. */
    private fun frameOf(startMs: Long) = trickplay.frameAt(startMs + trickplay.info.interval)

    fun cached(startMs: Long): ImageBitmap? = frames.get(startMs)

    suspend fun load(startMs: Long): ImageBitmap? = cached(startMs) ?: loading.withLock {
        cached(startMs) ?: loadSheetOf(startMs)
    }

    private suspend fun loadSheetOf(startMs: Long): ImageBitmap? {
        val index = frameOf(startMs).sheetIndex
        val sheet = sheets.cache.get(trickplay.sheetKey(index))
            ?: loadTrickplaySheet(context, trickplay, index, api, authorizationHeader)
            ?: return null
        return withContext(Dispatchers.Default) {
            chapters.forEach { c -> if (c.startMs != startMs && frameOf(c.startMs).sheetIndex == index) crop(sheet, c.startMs)?.let { frames.put(c.startMs, it) } }
            crop(sheet, startMs)?.also { frames.put(startMs, it) }
        }
    }

    private fun crop(sheet: Bitmap, startMs: Long): ImageBitmap? {
        val (offset, size) = computeTrickplayCrop(sheet.width, sheet.height, frameOf(startMs)) ?: return null
        return Bitmap.createBitmap(sheet, offset.x, offset.y, size.width, size.height).asImageBitmap()
    }

    private companion object {
        /** About 115 KB each. */
        const val MAX_FRAMES = 60
    }
}

/**
 * The Chapters drawer, over the bottom of the playing video like the Episodes panel. [focus] is the
 * card the D-pad is on, [current] the chapter that's playing. In spoiler-free mode the chapters after
 * that one show neither picture nor name.
 */
@Composable
fun BoxScope.ChaptersPanelView(chapters: List<Chapter>, focus: Int, current: Int, spoilerFree: Boolean, frames: ChapterFrames?) {
    Column(
        Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            .panelScrim()
            .padding(top = PlayerDimens.PanelFade, bottom = PlayerDimens.MarginVertical),
    ) {
        Text("Chapters", color = Color.White, style = PlayerType.panelTitle, modifier = Modifier.padding(start = PlayerDimens.MarginHorizontal))
        Spacer(Modifier.height(14.dp))
        val listState = rememberLazyListState(initialFirstVisibleItemIndex = (focus - 1).coerceAtLeast(0))
        LaunchedEffect(focus) { listState.animateScrollToItem((focus - 1).coerceAtLeast(0)) }
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = PlayerDimens.MarginHorizontal),
            horizontalArrangement = Arrangement.spacedBy(PlayerDimens.CardGap),
        ) {
            itemsIndexed(chapters) { i, chapter ->
                ChapterCard(
                    chapter,
                    name = ChapterNav.name(chapters, i, current, spoilerFree).orEmpty(),
                    hidden = ChapterNav.hides(i, current, spoilerFree),
                    focused = i == focus,
                    playing = i == current,
                    frames = frames,
                )
            }
        }
    }
}

@Composable
private fun ChapterCard(chapter: Chapter, name: String, hidden: Boolean, focused: Boolean, playing: Boolean, frames: ChapterFrames?) {
    Column(Modifier.width(PlayerDimens.CardWidth).semantics(mergeDescendants = true) { selected = focused }) {
        ThumbFrame(focused, PlayerDimens.CardWidth) {
            when {
                hidden -> ChapterBlank()
                chapter.art != null -> RemoteImage(chapter.art, contentDescription = null, modifier = Modifier.fillMaxSize())
                frames != null -> ChapterFrame(frames, chapter.startMs)
                else -> ChapterBlank()
            }
            if (playing) PanelBadge("Now playing", Modifier.align(Alignment.TopStart))
        }
        Spacer(Modifier.height(8.dp))
        Text(name, color = Color.White, style = PlayerType.cardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(formatTime(chapter.startMs), color = EmberfinColors.Muted, style = PlayerType.small)
    }
}

@Composable
private fun ChapterFrame(frames: ChapterFrames, startMs: Long) {
    val image by produceState(frames.cached(startMs), frames, startMs) { value = frames.load(startMs) }
    image?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
}

/** The card of a chapter without a picture to show. */
@Composable
private fun ChapterBlank() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Icon(EmberfinIcons.Chapters, contentDescription = null, tint = PlayerColors.Track, modifier = Modifier.size(PlayerDimens.BlankCardIcon))
    }
}
