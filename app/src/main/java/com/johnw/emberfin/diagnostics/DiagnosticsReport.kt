package com.johnw.emberfin.diagnostics

import com.johnw.emberfin.data.ConnectionProblem
import com.johnw.emberfin.playback.AudioOutputMode
import com.johnw.emberfin.playback.DeviceCapabilities
import com.johnw.emberfin.playback.FrameRateMode
import com.johnw.emberfin.playback.HdrFormat
import com.johnw.emberfin.playback.PassthroughCodecs
import com.johnw.emberfin.playback.VideoDecoder
import com.johnw.emberfin.settings.AboutFormat
import com.johnw.emberfin.settings.SettingsOptions
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The display's current mode. */
data class DisplayFacts(val width: Int, val height: Int, val refreshRate: Float)

/**
 * Everything a report may say, and nothing else: there is deliberately no field for an address,
 * a name, a title, an id or an exception's message.
 */
data class DiagnosticsFacts(
    val appVersion: String,
    val versionCode: Int,
    val buildType: String,
    val maker: String?,
    val model: String?,
    val androidVersion: String?,
    val apiLevel: Int,
    val abis: List<String>,
    val display: DisplayFacts?,
    val capabilities: DeviceCapabilities,
    val audioOutputMode: AudioOutputMode,
    /** The codecs chosen for [AudioOutputMode.MANUAL]. */
    val manualCodecs: PassthroughCodecs,
    val ffmpegAvailable: Boolean,
    /** "Decode on TV" is switched on in Settings. */
    val ffmpegEnabled: Boolean,
    val frameRateMode: FrameRateMode,
    val maxBitrate: Int,
    val serverVersion: String?,
    val https: Boolean,
    val lastProblem: ConnectionProblem?,
    /** Oldest first. */
    val errors: List<PlaybackErrorRecord>,
)

/**
 * The text for bug reports: [text] for the screen and Copy, [link] for the QR code. Pure, so it's
 * unit-tested. Texts from outside go through [SafeText]; the rest are numbers and the app's own words.
 */
class DiagnosticsReport(private val facts: DiagnosticsFacts) {
    private val version = "${SafeText.appVersion(facts.appVersion)} (${AboutFormat.build(facts.versionCode, buildType(facts.buildType))})"
    private val android = "Android ${SafeText.device(facts.androidVersion)} (API ${facts.apiLevel})"
    private val device = "${SafeText.device(facts.maker)} ${SafeText.device(facts.model)}"
    private val server = "${SafeText.serverVersion(facts.serverVersion)} over ${if (facts.https) "https" else "http"}"
    private val output = buildString {
        append(SettingsOptions.label(SettingsOptions.audioOutputModes, facts.audioOutputMode))
        if (facts.audioOutputMode == AudioOutputMode.MANUAL) append(": ${SettingsOptions.passthroughSummary(facts.manualCodecs)}")
    }
    private val passthrough = buildList {
        addAll(facts.capabilities.passthroughCodecs.map(SafeText::codec).distinct())
        if (facts.capabilities.atmosPassthrough) add("Atmos")
    }.ifEmpty { listOf("none") }.joinToString(", ") + ", up to ${facts.capabilities.maxAudioChannels} channels"

    /** What the bug form has no box of its own for. */
    private val technical: List<String> = listOf(
        "CPU: " + facts.abis.map(SafeText::abi).distinct().joinToString(", ").ifEmpty { SafeText.UNKNOWN },
        "Display: " + display(),
        "Video decoders: " + facts.capabilities.videoDecoders.joinToString("; ", transform = ::decoder).ifEmpty { "none" },
        "FFmpeg audio: " + when {
            !facts.ffmpegAvailable -> "not available"
            facts.ffmpegEnabled -> "available"
            else -> "available, turned off"
        },
        "Frame rate matching: " + facts.frameRateMode.name.lowercase(),
        "Bitrate cap: ${facts.maxBitrate / 1_000_000} Mbps",
        "Last connection problem: " + (facts.lastProblem?.name ?: "none"),
    )
    private val errors: List<String> = facts.errors.sortedBy { it.timeMs }.takeLast(PlaybackErrorLog.MAX).map(::error)

    /** The whole report, newest error first. */
    val text: String = buildList {
        add("Emberfin: $version")
        add("Device: $device, $android")
        add("Jellyfin: $server")
        add("Audio passthrough: $passthrough")
        add("Audio output: $output")
        addAll(technical)
        if (errors.isEmpty()) add("Playback errors: none") else {
            add("Playback errors (UTC):")
            errors.asReversed().forEach { add("- $it") }
        }
    }.joinToString("\n")

    /**
     * The GitHub bug form with its boxes filled in. At most [maxLength] characters, so a phone can
     * read the QR code from the couch: the oldest errors go first, then the last technical lines.
     */
    fun link(maxLength: Int = MAX_LINK): String {
        val base = FORM +
            "&version=" + encode(version) +
            "&device=" + encode("$device, $android") +
            "&server=" + encode(server) +
            "&audio=" + encode("Passthrough: $passthrough. Output: $output") +
            "&diagnostics="
        var newest = errors.asReversed()
        var lines = technical
        while (true) {
            val link = base + encode((lines + newest).joinToString("\n"))
            when {
                link.length <= maxLength -> return link
                newest.isNotEmpty() -> newest = newest.dropLast(1)
                lines.isNotEmpty() -> lines = lines.dropLast(1)
                else -> return FORM
            }
        }
    }

    private fun display(): String {
        val mode = facts.display?.let { "${it.width}x${it.height} at ${String.format(Locale.ROOT, "%.2f", it.refreshRate)} Hz" } ?: SafeText.UNKNOWN
        val hdr = HdrFormat.entries.filter { it in facts.capabilities.hdr }.joinToString(", ") { it.name }.ifEmpty { "no HDR" }
        return "$mode, $hdr"
    }

    private fun decoder(d: VideoDecoder): String = buildList {
        add(SafeText.codec(d.codec))
        d.maxLevel?.let { add("level $it") }
        if (d.supports10Bit) add("10-bit")
        add("${d.maxWidth}x${d.maxHeight}")
    }.joinToString(" ")

    private fun error(e: PlaybackErrorRecord): String = buildList {
        add(TIME.format(Instant.ofEpochMilli(e.timeMs)))
        add(SafeText.errorCode(e.code).removePrefix("ERROR_CODE_"))
        add(SafeText.errorClass(e.cause))
        SafeText.httpStatus(e.httpStatus)?.let { add("HTTP $it") }
        e.tier?.let { add(it.name) }
        e.container?.let { add(SafeText.container(it)) }
        listOfNotNull(e.videoCodec, e.audioCodec).map(SafeText::codec).takeIf { it.isNotEmpty() }?.let { add(it.joinToString("+")) }
        val next = listOfNotNull(e.nextTier?.name, e.nextContainer?.let(SafeText::container)).joinToString(" ")
        add("- " + e.outcome.text + if (next.isEmpty()) "" else " as $next")
    }.joinToString(" ")

    companion object {
        const val MAX_LINK = 1_200
        const val FORM = "https://github.com/johnw885/emberfin/issues/new?template=bug_report.yml"
        private val TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT).withZone(ZoneOffset.UTC)

        private fun buildType(value: String) = value.takeIf { it in setOf("release", "debug", "profiling") } ?: SafeText.OTHER

        /** Commas and colons are allowed in a query as they are, which keeps the code smaller. */
        private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("%2C", ",").replace("%3A", ":")
    }
}
