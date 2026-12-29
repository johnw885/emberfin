package com.johnw.emberfin.diagnostics

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.johnw.emberfin.data.ConnectionProblem
import com.johnw.emberfin.playback.AudioOutputMode
import com.johnw.emberfin.playback.DeviceCapabilities
import com.johnw.emberfin.playback.FrameRateMode
import com.johnw.emberfin.playback.HdrFormat
import com.johnw.emberfin.playback.PassthroughCodecs
import com.johnw.emberfin.playback.PlaybackTier
import com.johnw.emberfin.playback.StreamPlan
import com.johnw.emberfin.playback.VideoDecoder
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.PlayMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URLDecoder

class DiagnosticsReportTest {
    private val facts = DiagnosticsFacts(
        appVersion = "0.1.0", versionCode = 100, buildType = "release",
        maker = "Google", model = "Google TV Streamer", androidVersion = "14", apiLevel = 34, abis = listOf("arm64-v8a", "armeabi-v7a"),
        display = DisplayFacts(3840, 2160, 59.94f),
        capabilities = DeviceCapabilities(
            videoDecoders = listOf(
                VideoDecoder("hevc", 153, true, 4096, 2176), VideoDecoder("h264", 52, false, 4096, 2176),
                VideoDecoder("av1", null, true, 4096, 2176), VideoDecoder("vp9", null, true, 4096, 2176),
            ),
            hdr = setOf(HdrFormat.HDR10, HdrFormat.DOLBY_VISION),
            audioCodecs = setOf("aac", "eac3"), maxAudioChannels = 8, atmosPassthrough = true, passthroughCodecs = setOf("ac3", "eac3"),
        ),
        audioOutputMode = AudioOutputMode.AUTO, manualCodecs = PassthroughCodecs(), ffmpegAvailable = true, ffmpegEnabled = true,
        frameRateMode = FrameRateMode.SEAMLESS, maxBitrate = 120_000_000, serverVersion = "12.4.0", https = true,
        lastProblem = ConnectionProblem.TIMEOUT, errors = emptyList(),
    )

    /** Errors number 1 (oldest) to [n]; the number is the HTTP status' last digit. */
    private fun errors(n: Int) = (1..n).map { i ->
        PlaybackErrorRecord(
            timeMs = 1_766_000_000_000 + i * 60_000L, code = "ERROR_CODE_IO_BAD_HTTP_STATUS", cause = "InvalidResponseCodeException",
            httpStatus = 500 + i, tier = PlaybackTier.DIRECT_PLAY, container = "mkv", videoCodec = "hevc", audioCodec = "eac3",
            outcome = ErrorOutcome.RETRIED, nextTier = PlaybackTier.TRANSCODE, nextContainer = "ts",
        )
    }

    private fun parameters(link: String): Map<String, String> = link.substringAfter('?').split('&')
        .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    @Test fun listsEveryFact() {
        val text = DiagnosticsReport(facts.copy(errors = errors(1))).text
        listOf(
            "0.1.0 (Build 100)", "Google TV Streamer", "Android 14 (API 34)", "arm64-v8a, armeabi-v7a", "3840x2160 at 59.94 Hz, HDR10, DOLBY_VISION",
            "hevc level 153 10-bit 4096x2176", "ac3, eac3, Atmos, up to 8 channels", "Automatic (TV / HDMI)", "FFmpeg audio: available",
            "Frame rate matching: seamless", "Bitrate cap: 120 Mbps", "12.4.0 over https", "Last connection problem: TIMEOUT",
            "IO_BAD_HTTP_STATUS InvalidResponseCodeException HTTP 501 DIRECT_PLAY mkv hevc+eac3 - retried as TRANSCODE ts",
        ).forEach { assertTrue("$it missing in\n$text", it in text) }
    }

    @Test fun saysWhenThingsAreMissing() {
        val text = DiagnosticsReport(
            facts.copy(
                display = null, lastProblem = null, serverVersion = null, https = false, ffmpegAvailable = false,
                capabilities = DeviceCapabilities(emptyList(), emptySet(), emptySet(), 2, false),
                audioOutputMode = AudioOutputMode.MANUAL, manualCodecs = PassthroughCodecs(ac3 = true, eac3 = false, atmos = false, dts = true),
            ),
        ).text
        listOf(
            "Display: unknown, no HDR", "Video decoders: none", "Audio passthrough: none, up to 2 channels", "Manual passthrough: AC-3, DTS",
            "unknown over http", "FFmpeg audio: not available", "Last connection problem: none", "Playback errors: none",
        ).forEach { assertTrue("$it missing in\n$text", it in text) }
    }

    @Test fun nothingPrivateComesOut() {
        val secrets = listOf(
            "10.0.0.5", "192.0.2.1", "media.example.com", "8096", "s3cr3tT0ken", "0123456789abcdef0123456789abcdef", "alice", "Secret Film",
        )
        val url = "https://media.example.com:8096/Videos/0123456789abcdef0123456789abcdef/stream.mkv?api_key=s3cr3tT0ken"
        val messages = "alice can't play Secret Film from $url (10.0.0.5, 192.0.2.1)"
        val plan = StreamPlan(
            itemId = UUID(0x0123456789abcdefL, 0x0123456789abcdefL), url = url, mediaSourceId = "0123456789abcdef0123456789abcdef",
            playSessionId = "s3cr3tT0ken", playMethod = PlayMethod.DIRECT_PLAY, tier = PlaybackTier.DIRECT_PLAY, streams = emptyList(),
            audioStreamIndex = 1, subtitleStreamIndex = null, externalSubtitles = emptyList(), runTimeTicks = null, container = "Secret Film",
        )
        val recorded = PlaybackErrorRecord.of(
            1_766_000_000_000, messages, IOException(messages, SocketTimeoutException(messages)), plan, 1, ErrorOutcome.SHOWN, nextContainer = url,
        )
        assertEquals("SocketTimeoutException", recorded.cause)
        // As if the file on disk held them, and each free text in turn.
        val tampered = secrets.map { s ->
            PlaybackErrorRecord(1_766_000_000_000, code = s, cause = s, httpStatus = 8096, container = s, videoCodec = s, audioCodec = s, outcome = ErrorOutcome.SHOWN, nextContainer = s)
        }
        val reports = (listOf(recorded) + tampered).map { DiagnosticsReport(facts.copy(errors = listOf(it))) } + listOf(url, messages, "10.0.0.5", "alice@media.example.com", secrets[5]).map { s ->
            DiagnosticsReport(
                facts.copy(
                    appVersion = s, buildType = s, maker = s, model = s, androidVersion = s, abis = listOf(s), serverVersion = s,
                    capabilities = facts.capabilities.copy(videoDecoders = listOf(VideoDecoder(s, null, false, 1, 1)), passthroughCodecs = setOf(s)),
                ),
            )
        }
        reports.forEach { report ->
            val out = report.text + "\n" + report.link() + "\n" + URLDecoder.decode(report.link(), "UTF-8")
            secrets.forEach { assertFalse("$it leaked in\n$out", out.contains(it, ignoreCase = true)) }
        }
    }

    @Test fun recordKeepsTheStatusOfAFailedRequest() {
        val record = PlaybackErrorRecord.of(0, PlaybackErrorRecord.LOAD_FAILED, InvalidStatusException(500), plan = null, audioIndex = null, ErrorOutcome.SHOWN)
        assertEquals(500, record.httpStatus)
        assertEquals("InvalidStatusException", record.cause)
        assertEquals("LOAD_FAILED", record.code)
    }

    @Test fun linkFillsTheFormsBoxes() {
        val link = DiagnosticsReport(facts.copy(errors = errors(1))).link()
        val p = parameters(link)
        assertTrue(link.startsWith("https://github.com/johnw885/emberfin/issues/new?template=bug_report.yml&"))
        assertEquals(setOf("template", "version", "device", "server", "audio", "diagnostics"), p.keys)
        assertEquals("0.1.0 (Build 100)", p["version"])
        assertEquals("Google Google TV Streamer, Android 14 (API 34)", p["device"])
        assertEquals("12.4.0 over https", p["server"])
        assertTrue("HTTP 501" in p.getValue("diagnostics"))
    }

    @Test fun linkStaysShortAndDropsTheOldestErrorsFirst() {
        val report = DiagnosticsReport(facts.copy(errors = errors(5)))
        fun kept(max: Int): List<Int> {
            val link = report.link(max)
            assertTrue("${link.length} > $max", link.length <= max)
            return Regex("HTTP (\\d+)").findAll(parameters(link)["diagnostics"].orEmpty()).map { it.groupValues[1].toInt() }.toList()
        }
        assertEquals(listOf(505, 504, 503, 502, 501), kept(5_000))
        val normal = kept(DiagnosticsReport.MAX_LINK)
        assertTrue("$normal", normal.isNotEmpty())
        assertEquals(listOf(505, 504, 503, 502, 501).take(normal.size), normal)
        // Too small for any error: the technical lines go from the end, then the form alone is left.
        val small = report.link(600)
        assertTrue(small.length <= 600)
        assertTrue("CPU" in small)
        assertEquals(DiagnosticsReport.FORM, report.link(200))
    }

    @Test fun qrCodeReadsBackAsTheLink() {
        val link = DiagnosticsReport(facts.copy(errors = errors(5))).link()
        val qr = QrCode.encode(link)
        // The screen gives it 680 px on a 1080p TV: at least 5 px per module.
        assertTrue("${qr.width} modules", qr.width <= 136)
        val scale = 4
        val size = qr.width * scale
        val pixels = IntArray(size * size) { i -> if (qr[(i % size) / scale, (i / size) / scale]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        val read = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, pixels))))
        assertEquals(link, read.text)
    }
}
