package com.johnw.emberfin.diagnostics

/**
 * Lets only expected values into a diagnostics report. The report ends up in a public bug report,
 * so anything that isn't recognised becomes "other" or "unknown" instead of being passed on.
 */
internal object SafeText {
    const val OTHER = "other"
    const val UNKNOWN = "unknown"

    private val CODECS = setOf(
        "h264", "avc", "hevc", "h265", "av1", "vp8", "vp9", "vc1", "mpeg1video", "mpeg2video", "mpeg4", "msmpeg4v2", "msmpeg4v3",
        "h263", "theora", "wmv1", "wmv2", "wmv3", "mjpeg", "prores", "dvvideo", "vvc",
        "aac", "aac_latm", "ac3", "eac3", "ac4", "dts", "dca", "dts-hd", "truehd", "mlp", "flac", "alac", "mp1", "mp2", "mp3", "opus", "vorbis",
        "wmav1", "wmav2", "wmapro", "wmalossless", "ape", "amr_nb", "amr_wb",
        "pcm_s16le", "pcm_s16be", "pcm_s24le", "pcm_s24be", "pcm_s32le", "pcm_f32le", "pcm_u8", "pcm_bluray", "pcm_dvd", "pcm_alaw", "pcm_mulaw",
    )
    private val CONTAINERS = setOf(
        "mkv", "matroska", "webm", "mp4", "m4v", "mov", "3gp", "ts", "mpegts", "m2ts", "mts", "avi", "asf", "wmv", "flv", "ogg", "ogv",
        "mpeg", "mpg", "vob", "iso", "wtv", "hls", "mp3", "m4a", "flac", "wav", "aac", "ac3", "eac3", "dts",
    )
    private val ABIS = setOf("arm64-v8a", "armeabi-v7a", "armeabi", "x86", "x86_64", "riscv64")

    private val ERROR_CODE = Regex("ERROR_CODE_[A-Z0-9_]{1,60}")
    private val ERROR_CLASS = Regex("[A-Z][A-Za-z0-9]{0,60}(Exception|Error)")
    private val SERVER_VERSION = Regex("""(\d{1,4}(?:\.\d{1,4}){1,2}(?:-(?:alpha|beta|rc)\.?\d{0,3})?)""")
    private val APP_VERSION = Regex("""\d{1,4}(\.\d{1,4}){1,2}(-[a-z]{1,10}\.?\d{0,3})?""")
    private val IPV4 = Regex("""\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}""")
    private val LONG_HEX = Regex("[0-9a-fA-F]{16,}")
    private val NOT_PLAIN = Regex("[^A-Za-z0-9 ._+()-]")

    fun codec(value: String): String = value.lowercase().takeIf { it in CODECS } ?: OTHER

    /** Jellyfin lists every name of a format ("mov,mp4,m4a"): the first says enough. */
    fun container(value: String): String = value.lowercase().substringBefore(',').takeIf { it in CONTAINERS } ?: OTHER

    fun abi(value: String): String = value.takeIf { it in ABIS } ?: OTHER

    fun errorCode(value: String): String =
        value.takeIf { it == PlaybackErrorRecord.LOAD_FAILED || ERROR_CODE.matches(it) } ?: OTHER

    fun errorClass(value: String): String = value.takeIf { ERROR_CLASS.matches(it) } ?: OTHER

    fun httpStatus(value: Int?): Int? = value?.takeIf { it in 100..599 }

    fun serverVersion(value: String?): String = value?.trim()?.takeIf { SERVER_VERSION.matches(it) } ?: UNKNOWN

    fun appVersion(value: String): String = value.takeIf { APP_VERSION.matches(it) } ?: UNKNOWN

    /** The device's maker, model or Android version, as Android reports them. */
    fun device(value: String?): String {
        val text = value.orEmpty()
        if ("://" in text || '@' in text || IPV4.containsMatchIn(text) || LONG_HEX.containsMatchIn(text)) return UNKNOWN
        return text.replace(NOT_PLAIN, "").trim().take(40).ifEmpty { UNKNOWN }
    }
}
