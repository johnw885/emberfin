package com.johnw.emberfin.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.Locale

/**
 * Sanitizes fragmented MP4 (fMP4 / ISO BMFF) segments whose `tfdt` (Track Fragment Base Media
 * Decode Time) version-1 box carries a negative 64-bit value (top bit set, e.g. `-256` from
 * FFmpeg audio encoder delay during DTS/TrueHD -> AC-3 HLS transcoding).
 *
 * Media3 1.11.x `FragmentedMp4Extractor.parseTfdt` calls `readUnsignedLongToLong()`, which throws
 * `IllegalStateException("Top bit not zero")` on negative version-1 `tfdt` values (upstream issue #3412).
 * Clamping negative version-1 `baseMediaDecodeTime` values to `0` lets Media3 parse the segment cleanly.
 */
object TfdtSanitizer {

    private const val BOX_MOOF = 0x6D6F6F66 // "moof"
    private const val BOX_TRAF = 0x74726166 // "traf"
    private const val BOX_TFDT = 0x74666474 // "tfdt"

    /** Pure in-memory sanitizer for tests and small buffers. Returns a new sanitized array. */
    fun sanitize(bytes: ByteArray): ByteArray {
        val copy = bytes.copyOf()
        val filter = StreamFilter()
        filter.process(copy, 0, copy.size)
        return copy
    }

    /** True for HLS fMP4 segment URIs (`.m4s`, `.mp4`, `.cmfv`, `.cmfa`, `.m4a`, `.m4v`). */
    fun isFmp4SegmentUri(uri: Uri?): Boolean = isFmp4SegmentUrl(uri?.toString())

    /** Pure-Kotlin URL check (safe in JVM unit tests where `android.net.Uri` returns defaults). */
    fun isFmp4SegmentUrl(url: String?): Boolean {
        val path = url?.substringBefore('?')?.substringBefore('#')?.lowercase(Locale.ROOT) ?: return false
        return path.endsWith(".m4s") ||
            path.endsWith(".mp4") ||
            path.endsWith(".cmfv") ||
            path.endsWith(".cmfa") ||
            path.endsWith(".m4a") ||
            path.endsWith(".m4v")
    }

    /**
     * Stateful, zero-allocation, in-place ISO BMFF box stream transformer.
     * Handles arbitrary read chunk boundaries (even 1 byte at a time) and skips `mdat` in O(1)
     * per `read()` call.
     */
    class StreamFilter {
        private enum class State {
            HEADER,
            EXTENDED_SIZE,
            SKIP_PAYLOAD,
            TFDT_BODY,
            PASSTHROUGH,
        }

        private var state = State.HEADER
        private val header = ByteArray(8)
        private var headerPos = 0
        private val extSize = ByteArray(8)
        private var extPos = 0

        private var currentBoxType = 0
        private var boxRemaining = 0L // -1L means until EOF
        private var moofRemaining = 0L
        private var trafRemaining = 0L

        private var tfdtOffset = 0
        private var tfdtClamp = false

        fun reset() {
            state = State.HEADER
            headerPos = 0
            extPos = 0
            currentBoxType = 0
            boxRemaining = 0L
            moofRemaining = 0L
            trafRemaining = 0L
            tfdtOffset = 0
            tfdtClamp = false
        }

        fun process(buffer: ByteArray, offset: Int, length: Int) {
            if (length <= 0 || state == State.PASSTHROUGH) return
            var idx = offset
            val end = offset + length
            while (idx < end) {
                when (state) {
                    State.PASSTHROUGH -> return
                    State.HEADER -> {
                        val take = minOf(8 - headerPos, end - idx)
                        System.arraycopy(buffer, idx, header, headerPos, take)
                        headerPos += take
                        consumeContainers(take.toLong())
                        idx += take
                        if (headerPos == 8) {
                            onHeaderComplete()
                        }
                    }
                    State.EXTENDED_SIZE -> {
                        val take = minOf(8 - extPos, end - idx)
                        System.arraycopy(buffer, idx, extSize, extPos, take)
                        extPos += take
                        consumeContainers(take.toLong())
                        idx += take
                        if (extPos == 8) {
                            onExtendedSizeComplete()
                        }
                    }
                    State.SKIP_PAYLOAD -> {
                        if (boxRemaining < 0L) {
                            // Unbounded box (size == 0) runs to EOF.
                            return
                        }
                        val avail = (end - idx).toLong()
                        val step = minOf(avail, boxRemaining)
                        consumeContainers(step)
                        boxRemaining -= step
                        idx += step.toInt()
                        if (boxRemaining == 0L) {
                            finishBox()
                        }
                    }
                    State.TFDT_BODY -> {
                        val b = buffer[idx]
                        when (tfdtOffset) {
                            0 -> {
                                // version == 1 uses 64-bit baseMediaDecodeTime; version == 0 is 32-bit (never negative here).
                                tfdtClamp = (b.toInt() and 0xFF) == 1
                            }
                            4 -> {
                                if (tfdtClamp && (b.toInt() and 0x80) != 0) {
                                    buffer[idx] = 0
                                } else {
                                    tfdtClamp = false
                                }
                            }
                            in 5..11 -> {
                                if (tfdtClamp) buffer[idx] = 0
                            }
                        }
                        tfdtOffset++
                        consumeContainers(1L)
                        if (boxRemaining > 0L) boxRemaining--
                        idx++
                        if (boxRemaining == 0L) {
                            finishBox()
                        }
                    }
                }
            }
        }

        private fun onHeaderComplete() {
            val size = readUInt32(header, 0)
            val type = readInt32(header, 4)
            if (!isPrintableFourCc(header, 4)) {
                state = State.PASSTHROUGH
                return
            }
            currentBoxType = type
            when (size) {
                1L -> {
                    extPos = 0
                    state = State.EXTENDED_SIZE
                }
                0L -> enterBox(-1L)
                in 2L..7L -> state = State.PASSTHROUGH
                else -> enterBox(size - 8L)
            }
        }

        private fun onExtendedSizeComplete() {
            val largeSize = readInt64(extSize, 0)
            if (largeSize < 16L) {
                state = State.PASSTHROUGH
                return
            }
            enterBox(largeSize - 16L)
        }

        private fun enterBox(payloadSize: Long) {
            if (payloadSize == 0L) {
                finishBox()
                return
            }
            when {
                currentBoxType == BOX_MOOF && moofRemaining == 0L -> {
                    moofRemaining = payloadSize
                    headerPos = 0
                    state = State.HEADER
                }
                currentBoxType == BOX_TRAF && moofRemaining > 0L && trafRemaining == 0L -> {
                    trafRemaining = payloadSize
                    headerPos = 0
                    state = State.HEADER
                }
                currentBoxType == BOX_TFDT && moofRemaining > 0L && trafRemaining > 0L -> {
                    boxRemaining = payloadSize
                    tfdtOffset = 0
                    tfdtClamp = false
                    state = State.TFDT_BODY
                }
                else -> {
                    boxRemaining = payloadSize
                    state = State.SKIP_PAYLOAD
                }
            }
        }

        private fun finishBox() {
            headerPos = 0
            state = State.HEADER
        }

        private fun consumeContainers(bytes: Long) {
            if (trafRemaining > 0L) {
                trafRemaining = (trafRemaining - bytes).coerceAtLeast(0L)
            }
            if (moofRemaining > 0L) {
                moofRemaining = (moofRemaining - bytes).coerceAtLeast(0L)
                if (moofRemaining == 0L) trafRemaining = 0L
            }
        }

        private fun readUInt32(b: ByteArray, off: Int): Long =
            ((b[off].toLong() and 0xFF) shl 24) or
                ((b[off + 1].toLong() and 0xFF) shl 16) or
                ((b[off + 2].toLong() and 0xFF) shl 8) or
                (b[off + 3].toLong() and 0xFF)

        private fun readInt32(b: ByteArray, off: Int): Int =
            ((b[off].toInt() and 0xFF) shl 24) or
                ((b[off + 1].toInt() and 0xFF) shl 16) or
                ((b[off + 2].toInt() and 0xFF) shl 8) or
                (b[off + 3].toInt() and 0xFF)

        private fun readInt64(b: ByteArray, off: Int): Long =
            (readUInt32(b, off) shl 32) or readUInt32(b, off + 4)

        private fun isPrintableFourCc(b: ByteArray, off: Int): Boolean {
            for (i in 0 until 4) {
                val c = b[off + i].toInt() and 0xFF
                if (c < 0x20 || c > 0x7E) return false
            }
            return true
        }
    }
}

/**
 * [DataSource] wrapper that applies [TfdtSanitizer.StreamFilter] to fMP4 HLS segments so negative
 * version-1 `tfdt` boxes never crash Media3's `FragmentedMp4Extractor`.
 */
@OptIn(UnstableApi::class)
class TfdtSanitizingDataSource(private val upstream: DataSource) : DataSource {

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = TfdtSanitizingDataSource(upstream.createDataSource())
    }

    private val filter = TfdtSanitizer.StreamFilter()
    private var active = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        filter.reset()
        active = TfdtSanitizer.isFmp4SegmentUri(dataSpec.uri) &&
            (dataSpec.position == 0L || dataSpec.length != C.LENGTH_UNSET.toLong())
        return upstream.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = upstream.read(buffer, offset, length)
        if (active && read > 0) {
            filter.process(buffer, offset, read)
        }
        return read
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        active = false
        filter.reset()
        upstream.close()
    }
}
