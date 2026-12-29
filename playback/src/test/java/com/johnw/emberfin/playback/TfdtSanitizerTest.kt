package com.johnw.emberfin.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class TfdtSanitizerTest {

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteBuffer.allocate(8 + payload.size)
        out.putInt(8 + payload.size)
        out.put(type.toByteArray(Charsets.US_ASCII))
        out.put(payload)
        return out.array()
    }

    private fun extendedBox(type: String, payload: ByteArray): ByteArray {
        val out = ByteBuffer.allocate(16 + payload.size)
        out.putInt(1)
        out.put(type.toByteArray(Charsets.US_ASCII))
        out.putLong((16 + payload.size).toLong())
        out.put(payload)
        return out.array()
    }

    private fun tfdtV1(baseMediaDecodeTime: Long): ByteArray {
        val payload = ByteBuffer.allocate(12)
        payload.put(1) // version 1
        payload.put(0); payload.put(0); payload.put(0) // flags
        payload.putLong(baseMediaDecodeTime)
        return box("tfdt", payload.array())
    }

    private fun tfdtV0(baseMediaDecodeTime: Int): ByteArray {
        val payload = ByteBuffer.allocate(8)
        payload.put(0) // version 0
        payload.put(0); payload.put(0); payload.put(0)
        payload.putInt(baseMediaDecodeTime)
        return box("tfdt", payload.array())
    }

    private fun fmp4Segment(tfdtBox: ByteArray, mdatPayload: ByteArray = byteArrayOf(1, 2, 3, 4)): ByteArray {
        val mfhd = box("mfhd", ByteArray(8))
        val traf = box("traf", tfdtBox)
        val moof = box("moof", mfhd + traf)
        val mdat = box("mdat", mdatPayload)
        return moof + mdat
    }

    private fun readTfdtV1Time(segment: ByteArray): Long {
        val idx = findAscii(segment, "tfdt")
        assertTrue("tfdt box missing", idx >= 0)
        return ByteBuffer.wrap(segment, idx + 8, 8).long
    }

    private fun findAscii(bytes: ByteArray, fourCc: String): Int {
        val target = fourCc.toByteArray(Charsets.US_ASCII)
        for (i in 0..bytes.size - target.size) {
            if ((0 until target.size).all { bytes[i + it] == target[it] }) return i
        }
        return -1
    }

    @Test fun `clamps negative version-1 tfdt (-256) to zero`() {
        val bad = fmp4Segment(tfdtV1(-256L))
        assertEquals(-256L, readTfdtV1Time(bad))
        val clean = TfdtSanitizer.sanitize(bad)
        assertEquals(0L, readTfdtV1Time(clean))
    }

    @Test fun `clamps Long MIN_VALUE and -1L version-1 tfdt to zero`() {
        assertEquals(0L, readTfdtV1Time(TfdtSanitizer.sanitize(fmp4Segment(tfdtV1(Long.MIN_VALUE)))))
        assertEquals(0L, readTfdtV1Time(TfdtSanitizer.sanitize(fmp4Segment(tfdtV1(-1L)))))
    }

    @Test fun `preserves positive version-1 tfdt unchanged`() {
        val segment = fmp4Segment(tfdtV1(90_000L))
        assertArrayEquals(segment, TfdtSanitizer.sanitize(segment))
    }

    @Test fun `preserves version-0 tfdt even when high bit is set`() {
        val segment = fmp4Segment(tfdtV0(0x80000100.toInt()))
        assertArrayEquals(segment, TfdtSanitizer.sanitize(segment))
    }

    @Test fun `does not touch tfdt-like bytes inside mdat`() {
        val fakeTfdtInsideMdat = tfdtV1(-256L)
        val segment = fmp4Segment(tfdtV1(12345L), mdatPayload = fakeTfdtInsideMdat)
        val sanitized = TfdtSanitizer.sanitize(segment)
        assertArrayEquals(segment, sanitized)
    }

    @Test fun `sanitizes multiple moof and traf boxes in one stream`() {
        val s1 = fmp4Segment(tfdtV1(-256L), byteArrayOf(9, 9))
        val s2 = fmp4Segment(tfdtV1(45_000L), byteArrayOf(8, 8))
        val s3 = fmp4Segment(tfdtV1(-12L), byteArrayOf(7, 7))
        val combined = s1 + s2 + s3
        val clean = TfdtSanitizer.sanitize(combined)
        val expected = fmp4Segment(tfdtV1(0L), byteArrayOf(9, 9)) +
            fmp4Segment(tfdtV1(45_000L), byteArrayOf(8, 8)) +
            fmp4Segment(tfdtV1(0L), byteArrayOf(7, 7))
        assertArrayEquals(expected, clean)
    }

    @Test fun `streaming filter works with 1-byte chunks across box and tfdt boundaries`() {
        val bad = fmp4Segment(tfdtV1(-256L), byteArrayOf(1, 2, 3, 4, 5))
        val expected = fmp4Segment(tfdtV1(0L), byteArrayOf(1, 2, 3, 4, 5))
        val filter = TfdtSanitizer.StreamFilter()
        val out = ByteArrayOutputStream()
        for (b in bad) {
            val single = byteArrayOf(b)
            filter.process(single, 0, 1)
            out.write(single)
        }
        assertArrayEquals(expected, out.toByteArray())
    }

    @Test fun `streaming filter works with split 3-byte and 7-byte chunks`() {
        val bad = fmp4Segment(tfdtV1(-512L))
        val expected = fmp4Segment(tfdtV1(0L))
        for (chunkSize in listOf(2, 3, 5, 7, 13)) {
            val copy = bad.copyOf()
            val filter = TfdtSanitizer.StreamFilter()
            var offset = 0
            while (offset < copy.size) {
                val n = minOf(chunkSize, copy.size - offset)
                filter.process(copy, offset, n)
                offset += n
            }
            assertArrayEquals("chunkSize=$chunkSize", expected, copy)
        }
    }

    @Test fun `handles 64-bit extended size box before tfdt`() {
        val mfhd = extendedBox("mfhd", ByteArray(8))
        val traf = box("traf", tfdtV1(-256L))
        val moof = box("moof", mfhd + traf)
        val expected = box("moof", mfhd + box("traf", tfdtV1(0L)))
        assertArrayEquals(expected, TfdtSanitizer.sanitize(moof))
    }

    @Test fun `non-BMFF data falls back to passthrough without modification`() {
        val m3u8 = "#EXTM3U\n#EXT-X-VERSION:6\n#EXTINF:6.0,\nseg0.m4s\n".toByteArray()
        assertArrayEquals(m3u8, TfdtSanitizer.sanitize(m3u8))
    }

    @Test fun `URL detection identifies fMP4 segments`() {
        assertTrue(TfdtSanitizer.isFmp4SegmentUrl("http://s.test/videos/1/hls1/main/0.m4s?ApiKey=abc"))
        assertTrue(TfdtSanitizer.isFmp4SegmentUrl("http://s.test/videos/1/hls1/main/-1.mp4"))
        assertTrue(TfdtSanitizer.isFmp4SegmentUrl("http://s.test/seg.CMFV"))
        assertFalse(TfdtSanitizer.isFmp4SegmentUrl("http://s.test/videos/1/master.m3u8"))
        assertFalse(TfdtSanitizer.isFmp4SegmentUrl("http://s.test/videos/1/hls1/main/0.ts"))
        assertFalse(TfdtSanitizer.isFmp4SegmentUrl("http://s.test/videos/1/stream.mkv"))
    }
}
