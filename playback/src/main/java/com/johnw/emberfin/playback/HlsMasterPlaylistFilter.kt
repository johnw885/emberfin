package com.johnw.emberfin.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Filters Jellyfin's HLS `master.m3u8` when a stream-copy video variant is paired with a fallback
 * `AllowVideoStreamCopy=false` re-encode variant (emitted for Dolby Vision HEVC audio-only transcodes).
 *
 * Some Android TV Dolby Vision decoders (e.g. MediaTek on Google TV Streamer) decode `dvhe.08.10`
 * cleanly when it is the only track, yet report `FORMAT_EXCEEDS_CAPABILITIES` for level 10. If a
 * software-transcoded `avc1` (`AllowVideoStreamCopy=false`) variant sits alongside it in the same
 * master playlist, Media3's `DefaultTrackSelector` silently chooses the SDR H.264 re-encode instead
 * of the 4K DV direct-stream copy. Removing the fallback variant lets ExoPlayer play the direct-stream
 * copy; if decoding actually fails, [FallbackPolicy] still retries at [PlaybackTier.TRANSCODE].
 */
object HlsMasterPlaylistFilter {

    fun isMasterPlaylistUri(uri: Uri?): Boolean = isMasterPlaylistUrl(uri?.toString())

    fun isMasterPlaylistUrl(url: String?): Boolean {
        val raw = url ?: return false
        val path = raw.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        if (!path.endsWith("/master.m3u8") && path != "master.m3u8") return false
        val query = raw.substringAfter('?', "").lowercase(Locale.ROOT)
        return !query.contains("allowvideostreamcopy=false")
    }

    /**
     * Drops `#EXT-X-STREAM-INF` + URI pairs whose URI forces `AllowVideoStreamCopy=false` when
     * the playlist also offers at least one stream-copy variant without `AllowVideoStreamCopy=false`.
     */
    fun stripVideoTranscodeFallback(playlist: String): String {
        val lines = playlist.split("\n")
        data class VariantRange(val startLine: Int, val endLine: Int, val isForcedReencode: Boolean)
        val variants = mutableListOf<VariantRange>()
        var i = 0
        while (i < lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed.startsWith("#EXT-X-STREAM-INF:")) {
                var j = i + 1
                while (j < lines.size && (lines[j].isBlank() || lines[j].trim().startsWith("#"))) {
                    j++
                }
                if (j < lines.size) {
                    val uriLine = lines[j].trim().lowercase(Locale.ROOT)
                    variants += VariantRange(i, j, uriLine.contains("allowvideostreamcopy=false"))
                    i = j + 1
                    continue
                }
            }
            i++
        }
        val hasDirectStream = variants.any { !it.isForcedReencode }
        val hasForcedFallback = variants.any { it.isForcedReencode }
        if (!hasDirectStream || !hasForcedFallback) return playlist

        val skip = BooleanArray(lines.size)
        for (v in variants) {
            if (v.isForcedReencode) {
                for (k in v.startLine..v.endLine) skip[k] = true
            }
        }
        return buildString(playlist.length) {
            var first = true
            for (idx in lines.indices) {
                if (skip[idx]) continue
                if (!first) append('\n')
                first = false
                append(lines[idx])
            }
        }
    }
}

/**
 * [DataSource] wrapper that applies [HlsMasterPlaylistFilter.stripVideoTranscodeFallback] to
 * Jellyfin HLS `master.m3u8` responses when stream-copy is enabled.
 */
@OptIn(UnstableApi::class)
class HlsMasterPlaylistFilteringDataSource(private val upstream: DataSource) : DataSource {

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = HlsMasterPlaylistFilteringDataSource(upstream.createDataSource())
    }

    private var buffered: ByteArray? = null
    private var offset = 0
    private var resolvedUri: Uri? = null
    private var headers: Map<String, List<String>> = emptyMap()

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        buffered = null
        offset = 0
        resolvedUri = null
        headers = emptyMap()
        if (!HlsMasterPlaylistFilter.isMasterPlaylistUri(dataSpec.uri) || dataSpec.position != 0L) {
            return upstream.open(dataSpec)
        }
        upstream.open(dataSpec)
        resolvedUri = upstream.uri
        headers = upstream.responseHeaders
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(4096)
        try {
            while (true) {
                val n = upstream.read(chunk, 0, chunk.size)
                if (n == C.RESULT_END_OF_INPUT || n <= 0) break
                out.write(chunk, 0, n)
                // Master playlists are ~1-4 KB; bail out if unexpectedly huge.
                if (out.size() > MAX_PLAYLIST_BYTES) break
            }
        } finally {
            upstream.close()
        }
        val rawBytes = out.toByteArray()
        val text = String(rawBytes, StandardCharsets.UTF_8)
        val filtered = HlsMasterPlaylistFilter.stripVideoTranscodeFallback(text)
        val bytes = if (filtered === text) rawBytes else filtered.toByteArray(StandardCharsets.UTF_8)
        buffered = bytes
        return bytes.size.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val data = buffered ?: return upstream.read(buffer, offset, length)
        if (this.offset >= data.size) return C.RESULT_END_OF_INPUT
        val take = minOf(length, data.size - this.offset)
        System.arraycopy(data, this.offset, buffer, offset, take)
        this.offset += take
        return take
    }

    override fun getUri(): Uri? = if (buffered != null) resolvedUri else upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = if (buffered != null) headers else upstream.responseHeaders

    override fun close() {
        if (buffered != null) {
            buffered = null
            offset = 0
            resolvedUri = null
            headers = emptyMap()
        } else {
            upstream.close()
        }
    }

    private companion object {
        const val MAX_PLAYLIST_BYTES = 256 * 1024
    }
}
