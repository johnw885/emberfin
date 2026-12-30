package com.johnw.emberfin.player

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import coil3.SingletonImageLoader
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.CachePolicy
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.toBitmap
import com.johnw.emberfin.playback.Trickplay
import com.johnw.emberfin.playback.TrickplayFrame
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.UUID

/** Cache key for one trickplay tile sheet of one item/media-source (B7). */
data class TrickplaySheetKey(
    val itemId: UUID,
    val mediaSourceId: String?,
    val sheetIndex: Int,
)

/**
 * Keeps the last few tile sheets in memory so scrubbing back and forth doesn't refetch. A
 * 10x10 sheet of 320 px thumbnails is about 11 MB in RGB_565, so only a few are kept.
 */
class TrickplaySheets {
    val cache = LruCache<TrickplaySheetKey, Bitmap>(3)
}

internal fun Trickplay.sheetKey(sheetIndex: Int) = TrickplaySheetKey(itemId, mediaSourceId, sheetIndex)

/** Loads one tile sheet (Coil, with the auth header the trickplay endpoint needs); null when that fails. */
internal suspend fun loadTrickplaySheet(context: Context, trickplay: Trickplay, sheetIndex: Int, api: ApiClient, authorizationHeader: String): Bitmap? {
    val request = ImageRequest.Builder(context)
        .data(trickplay.sheetUrl(api, sheetIndex))
        .httpHeaders(NetworkHeaders.Builder().set("Authorization", authorizationHeader).build())
        .allowHardware(false)
        .bitmapConfig(Bitmap.Config.RGB_565)
        .memoryCachePolicy(CachePolicy.DISABLED)
        .build()
    return SingletonImageLoader.get(context).execute(request).image?.toBitmap()
}

/**
 * Computes safe crop bounds within [imgWidth]x[imgHeight] for [frame], returning null if the
 * frame origin or size falls outside the bitmap.
 */
internal fun computeTrickplayCrop(imgWidth: Int, imgHeight: Int, frame: TrickplayFrame): Pair<IntOffset, IntSize>? {
    if (imgWidth <= 0 || imgHeight <= 0) return null
    if (frame.x < 0 || frame.y < 0 || frame.x >= imgWidth || frame.y >= imgHeight) return null
    val cropW = frame.width.coerceAtMost(imgWidth - frame.x)
    val cropH = frame.height.coerceAtMost(imgHeight - frame.y)
    if (cropW <= 0 || cropH <= 0) return null
    return IntOffset(frame.x, frame.y) to IntSize(cropW, cropH)
}

/**
 * The scrub preview: loads the tile sheet holding [positionMs] and draws just that thumbnail.
 */
@Composable
fun TrickplayThumb(trickplay: Trickplay, positionMs: Long, api: ApiClient, authorizationHeader: String, sheets: TrickplaySheets, width: Dp = PlayerDimens.ThumbWidth) {
    val context = LocalContext.current
    val frame = trickplay.frameAt(positionMs)
    val key = trickplay.sheetKey(frame.sheetIndex)
    // The sheet is kept with its item/source/index key: while the next sheet loads (or after switching
    // items), the old sheet must not be drawn at the new frame's offsets.
    val loaded by produceState(sheets.cache.get(key)?.let { key to it }, key) {
        sheets.cache.get(key)?.let { value = key to it; return@produceState }
        val bitmap = loadTrickplaySheet(context, trickplay, frame.sheetIndex, api, authorizationHeader)
        if (bitmap != null) {
            sheets.cache.put(key, bitmap)
            value = key to bitmap
        }
    }
    val sheet = loaded?.takeIf { it.first == key }?.second
    val image = remember(sheet) { sheet?.asImageBitmap() }
    val height = width * frame.height / frame.width
    Canvas(
        Modifier
            .size(width, height)
            .clip(PlayerButtonShape)
            .border(PlayerDimens.ThumbBorder, Color.White, PlayerButtonShape),
    ) {
        val img = image ?: return@Canvas
        val (srcOffset, srcSize) = computeTrickplayCrop(img.width, img.height, frame) ?: return@Canvas
        val dstW = size.width.toInt()
        val dstH = size.height.toInt()
        if (dstW <= 0 || dstH <= 0) return@Canvas
        drawImage(
            img,
            srcOffset = srcOffset,
            srcSize = srcSize,
            dstSize = IntSize(dstW, dstH),
        )
    }
}
