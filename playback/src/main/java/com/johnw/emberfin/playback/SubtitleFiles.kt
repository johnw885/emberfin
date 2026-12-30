package com.johnw.emberfin.playback

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlinx.coroutines.CancellationException

/**
 * Side-loaded subtitle files, fetched before ExoPlayer is asked to show them.
 *
 * The server first has to read a subtitle out of the video file, which takes minutes for a big one.
 * ExoPlayer merges the subtitle with the video, so loading it itself it stops the video until the
 * file is there. And after two timeouts it starts the file, whose length it doesn't know, "from the
 * beginning", which takes the video back to 0:00 too. With the bytes at hand neither can happen.
 */
class SubtitleFiles(private val fetch: suspend (url: String) -> ByteArray) {
    private val files = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, ByteArray>): Boolean = size > MAX_FILES
    }

    /** The file at [url], or null while it hasn't been fetched. */
    operator fun get(url: String): ByteArray? = synchronized(files) { files[url] }

    /** Fetches [url] unless it's here already. False = it couldn't be fetched, or it's empty. */
    suspend fun load(url: String): Boolean {
        if (get(url) != null) return true
        val bytes = try {
            fetch(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Without the message: it can hold the URL, and that has the token in it.
            Log.w(TAG, "Couldn't fetch a subtitle file: ${e.javaClass.simpleName}")
            return false
        }
        if (bytes.isEmpty()) return false
        synchronized(files) { files[url] = bytes }
        return true
    }

    companion object {
        private const val TAG = "SubtitleFiles"
        /** The last few titles' files: a track or quality change needs the same one again. */
        const val MAX_FILES = 8
    }
}

/** Serves what [SubtitleFiles] holds; everything else comes from [upstream]. */
@OptIn(UnstableApi::class)
internal class SubtitleFileDataSource(private val files: SubtitleFiles, private val upstream: DataSource) : DataSource {
    class Factory(private val files: SubtitleFiles, private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = SubtitleFileDataSource(files, upstream.createDataSource())
    }

    private var current: DataSource = upstream

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        current = files[dataSpec.uri.toString()]?.let(::ByteArrayDataSource) ?: upstream
        return current.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current.read(buffer, offset, length)
    override fun getUri() = current.uri
    override fun getResponseHeaders(): Map<String, List<String>> = current.responseHeaders
    override fun close() = current.close()
}
