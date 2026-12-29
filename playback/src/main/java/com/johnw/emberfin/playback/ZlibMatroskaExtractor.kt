package com.johnw.emberfin.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser

/** Which compressed Matroska tracks the player can read. Plain Kotlin, so it's unit-tested. */
internal object MatroskaCompression {
    /** The ContentCompAlgo element, and its value for zlib. */
    const val ID_CONTENT_COMP_ALGO = 0x4254
    const val ZLIB = 0L

    /** Subtitle pictures: Media3's parsers for these inflate each sample themselves. */
    private val INFLATED_BY_PARSER = setOf("S_HDMV/PGS", "S_VOBSUB")

    fun isReadable(elementId: Int, value: Long, codecId: String?): Boolean =
        elementId == ID_CONTENT_COMP_ALGO && value == ZLIB && codecId in INFLATED_BY_PARSER
}

/**
 * Media3 1.11.x reads zlib-compressed PGS and VobSub tracks when the file leaves the compression
 * algorithm out (zlib is Matroska's default), but gives up on the whole file ("ContentCompAlgo 0
 * not supported") when it's written down. Such a file then lost direct play over a subtitle track
 * nobody had picked. This accepts the written-down form for the tracks whose parser inflates.
 */
@OptIn(UnstableApi::class)
internal class ZlibMatroskaExtractor(parsers: SubtitleParser.Factory, flags: Int) : MatroskaExtractor(parsers, flags) {
    override fun integerElement(id: Int, value: Long) {
        if (id == MatroskaCompression.ID_CONTENT_COMP_ALGO &&
            MatroskaCompression.isReadable(id, value, getCurrentTrack(id).codecId)
        ) return
        super.integerElement(id, value)
    }
}

/** Media3's default extractors, with [ZlibMatroskaExtractor] in place of its Matroska one. */
@OptIn(UnstableApi::class, ExperimentalApi::class)
internal class EmberfinExtractorsFactory : ExtractorsFactory {
    private val defaults = DefaultExtractorsFactory()
    private var parsers: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var parseSubtitles = true
    private var parseHagc = true

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory = apply {
        parsers = subtitleParserFactory
        defaults.setSubtitleParserFactory(subtitleParserFactory)
    }

    @Deprecated("Follows the interface")
    @Suppress("DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory = apply {
        parseSubtitles = textTrackTranscodingEnabled
        defaults.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int): ExtractorsFactory = apply {
        defaults.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies)
    }

    override fun setParseHagcMetadata(parseHagcMetadata: Boolean): ExtractorsFactory = apply {
        parseHagc = parseHagcMetadata
        defaults.setParseHagcMetadata(parseHagcMetadata)
    }

    override fun createExtractors(): Array<Extractor> = withZlib(defaults.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        withZlib(defaults.createExtractors(uri, responseHeaders))

    private fun withZlib(extractors: Array<Extractor>): Array<Extractor> = Array(extractors.size) { i ->
        if (extractors[i] is MatroskaExtractor) ZlibMatroskaExtractor(parsers, matroskaFlags()) else extractors[i]
    }

    /** As [DefaultExtractorsFactory] sets them. */
    private fun matroskaFlags(): Int =
        (if (parseSubtitles) 0 else MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA) or
            (if (parseHagc) 0 else MatroskaExtractor.FLAG_DISABLE_HAGC_METADATA)
}
