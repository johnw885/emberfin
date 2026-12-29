package com.johnw.emberfin.playback

import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

/** [AudioOutputMode.MANUAL]: the codecs the user picked are passed through, whatever the TV reports. */
@OptIn(UnstableApi::class)
object ManualPassthrough {
    private const val MAX_CHANNELS = 8

    /**
     * The output encodings for [codecs]. Without [atmosEncoding], DD+ Atmos goes out as plain
     * E-AC-3: the same bitstream, so a receiver still finds the Atmos in it.
     */
    fun encodings(codecs: PassthroughCodecs, atmosEncoding: Boolean = true): Set<Int> = buildSet {
        add(C.ENCODING_PCM_16BIT)
        if (codecs.ac3) add(C.ENCODING_AC3)
        if (codecs.eac3 || codecs.atmos) add(C.ENCODING_E_AC3)
        if (codecs.atmos && atmosEncoding) add(C.ENCODING_E_AC3_JOC)
        // DTS-HD includes the core: plain DTS files, and what a DTS:X track falls back to.
        if (codecs.dts || codecs.dtsHd) add(C.ENCODING_DTS)
        if (codecs.dtsHd) add(C.ENCODING_DTS_HD)
        if (codecs.trueHd) add(C.ENCODING_DOLBY_TRUEHD)
    }

    /**
     * Capabilities that force [codecs]. Media3 asks the device for the channel count of the Atmos
     * encoding even with fixed capabilities, and would decode it when the TV denies support, so
     * that encoding is only used where it works.
     */
    @Suppress("DEPRECATION")
    fun capabilities(codecs: PassthroughCodecs, attributes: AudioAttributes): AudioCapabilities {
        val full = AudioCapabilities(encodings(codecs).toIntArray(), MAX_CHANNELS)
        val atmos = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC).setSampleRate(48_000).setChannelCount(6).build()
        if (!codecs.atmos || full.isPassthroughPlaybackSupported(atmos, attributes)) return full
        return AudioCapabilities(encodings(codecs, atmosEncoding = false).toIntArray(), MAX_CHANNELS)
    }

    /** Jellyfin's codec names for a passed-through [mime] type, or empty when it's never passed through. */
    fun codecsFor(mime: String?): Set<String> = when (mime) {
        MimeTypes.AUDIO_AC3 -> setOf("ac3")
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> setOf("eac3")
        MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS, MimeTypes.AUDIO_DTS_UHD_P2 -> setOf("dts", "dca", "dts-hd")
        MimeTypes.AUDIO_TRUEHD -> setOf("truehd", "mlp")
        else -> emptySet()
    }
}

/** Refuses passthrough of the [decodeInstead] codecs, so the renderers decode them to PCM. */
@OptIn(UnstableApi::class)
internal class ManualAudioSink(sink: AudioSink, private val decodeInstead: () -> Set<String>) : ForwardingAudioSink(sink) {
    override fun supportsFormat(format: Format): Boolean = !refuses(format) && super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (refuses(format)) AudioSink.SINK_FORMAT_UNSUPPORTED else super.getFormatSupport(format)

    private fun refuses(format: Format) = ManualPassthrough.codecsFor(format.sampleMimeType).any { it in decodeInstead() }
}
