package com.johnw.emberfin.playback

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.api.client.extensions.videoApi
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.DeviceProfile
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod

/**
 * The fallback chain, best first. DIRECT_PLAY lets the server pick anything; DIRECT_STREAM
 * forbids direct play (the server remuxes into HLS, copying streams where it can); TRANSCODE
 * forbids stream copy too.
 */
enum class PlaybackTier { DIRECT_PLAY, DIRECT_STREAM, TRANSCODE }

/** A subtitle file ExoPlayer loads next to the video (`SubtitleConfiguration`). */
data class ExternalSubtitle(val index: Int, val url: String, val mimeType: String, val language: String?, val label: String)

/** What the player needs to start one item. */
data class StreamPlan(
    val itemId: UUID,
    val url: String,
    val mediaSourceId: String?,
    val playSessionId: String?,
    val playMethod: PlayMethod,
    val tier: PlaybackTier,
    val streams: List<MediaStream>,
    val audioStreamIndex: Int?,
    /** -1 or null = subtitles off. */
    val subtitleStreamIndex: Int?,
    val externalSubtitles: List<ExternalSubtitle>,
    val runTimeTicks: Long?,
    /**
     * The subtitle the server burns into this transcode's picture, or null. Turning it off or
     * switching away from it needs a new stream: ExoPlayer can't hide pixels.
     */
    val burnedSubtitleIndex: Int? = null,
    /** The file's container ("mkv") and bitrate (bits/s), for the stream info panel. */
    val container: String? = null,
    val sourceBitrate: Int? = null,
    /** The HLS segment container (`mp4` or `ts`) requested/used for transcoding, or null for direct play. */
    val hlsContainer: String? = null,
) {
    val isTranscoding: Boolean get() = playMethod == PlayMethod.TRANSCODE

    /** The server makes a new picture (lower quality, another codec, burned-in subtitles) instead of copying the file's. */
    val convertsVideo: Boolean
        get() = isTranscoding && (
            burnedSubtitleIndex != null ||
                StreamInfoText.queryParam(url, "TranscodeReasons").orEmpty().split(',').any {
                    it.contains("Video") || it == "ContainerBitrateExceedsLimit" || it == "RefFramesNotSupported"
                }
            )
}

data class PlaybackRequest(
    val itemId: UUID,
    val userId: UUID,
    val maxBitrate: Int,
    val tier: PlaybackTier = PlaybackTier.DIRECT_PLAY,
    val mediaSourceId: String? = null,
    /** null = let [AudioTrackPolicy] choose. */
    val audioStreamIndex: Int? = null,
    /** null = server default, -1 = off. */
    val subtitleStreamIndex: Int? = null,
    val startPositionMs: Long = 0,
    /** The series' remembered choice; used only where the index above is null. */
    val trackPreference: TrackPreference? = null,
    /** HLS segment container when transcoding (`mp4` primary, `ts` fallback). */
    val hlsContainer: String = DeviceProfileBuilder.DEFAULT_HLS_CONTAINER,
)

class PlaybackException(message: String) : Exception(message)

/**
 * PlaybackInfo -> stream URL. Two calls when needed: the first learns the item's tracks so
 * [AudioTrackPolicy] can pick one, the second asks for that track. The decision itself is the pure
 * [decide] so it can be unit-tested.
 */
class PlaybackNegotiator(
    private val profile: () -> DeviceProfile,
    private val audioPolicy: AudioTrackPolicy,
    private val profileForContainer: ((String) -> DeviceProfile)? = null,
    /** See [PlaybackSettings.burnInStyledSubtitles]; the profile must say the same. */
    private val burnInStyledSubtitles: Boolean = false,
) {
    constructor(
        audioPolicy: AudioTrackPolicy,
        burnInStyledSubtitles: Boolean = false,
        profileForContainer: (String) -> DeviceProfile,
    ) : this(
        profile = { profileForContainer(DeviceProfileBuilder.DEFAULT_HLS_CONTAINER) },
        audioPolicy = audioPolicy,
        profileForContainer = profileForContainer,
        burnInStyledSubtitles = burnInStyledSubtitles,
    )

    suspend fun plan(api: ApiClient, request: PlaybackRequest): StreamPlan = withContext(Dispatchers.IO) {
        var info = fetch(api, request)
        val source = info.mediaSources.firstOrNull { request.mediaSourceId == null || it.id == request.mediaSourceId }
            ?: throw PlaybackException("This item has no playable file")
        val remembered = TrackMemory.resolve(request.trackPreference, source.mediaStreams.orEmpty(), audioPolicy)
        val wanted = request.audioStreamIndex ?: remembered.audioIndex ?: when (val choice = audioPolicy.choose(source.mediaStreams.orEmpty(), preferredLanguage(source))) {
            is AudioChoice.Track -> choice.index
            is AudioChoice.TranscodeFrom -> choice.index
            AudioChoice.None -> null
        }
        val subtitle = request.subtitleStreamIndex ?: remembered.subtitleIndex ?: source.defaultSubtitleStreamIndex ?: -1
        val resolved = request.copy(mediaSourceId = source.id, audioStreamIndex = wanted, subtitleStreamIndex = subtitle)
        if (!answersAlready(info, request, resolved, burnInStyledSubtitles)) info = fetch(api, resolved)
        decide(info, resolved, api.baseUrl.orEmpty()) { src, playSessionId ->
            api.videoApi.getVideoStreamUrl(
                itemId = request.itemId,
                container = src.container,
                static = true,
                mediaSourceId = src.id,
                playSessionId = playSessionId,
                tag = src.eTag,
            )
        }
    }

    private suspend fun fetch(api: ApiClient, r: PlaybackRequest): PlaybackInfoResponse {
        val directPlay = r.tier == PlaybackTier.DIRECT_PLAY
        val allowCopy = r.tier != PlaybackTier.TRANSCODE
        val deviceProfile = profileForContainer?.invoke(r.hlsContainer) ?: profile()
        return api.mediaInfoApi.getPostedPlaybackInfo(
            itemId = r.itemId,
            data = PlaybackInfoDto(
                userId = r.userId,
                maxStreamingBitrate = r.maxBitrate,
                startTimeTicks = r.startPositionMs * TICKS_PER_MS,
                audioStreamIndex = r.audioStreamIndex,
                subtitleStreamIndex = r.subtitleStreamIndex,
                mediaSourceId = r.mediaSourceId,
                deviceProfile = deviceProfile,
                enableDirectPlay = directPlay,
                enableDirectStream = allowCopy,
                enableTranscoding = true,
                allowVideoStreamCopy = allowCopy,
                allowAudioStreamCopy = allowCopy,
                autoOpenLiveStream = true,
            ),
        ).content
    }

    companion object {
        const val TICKS_PER_MS = 10_000L

        /** The language the server's default audio track uses, which follows the user's Jellyfin settings. */
        fun preferredLanguage(source: MediaSourceInfo): String? =
            source.mediaStreams?.firstOrNull { it.type == MediaStreamType.AUDIO && it.index == source.defaultAudioStreamIndex }?.language
                ?.takeUnless { it.equals("und", true) }

        /**
         * Whether the first PlaybackInfo answer (to [asked]) already is the answer for [resolved], so
         * the second call can be skipped: one media source that direct-plays, with the tracks the
         * server assumed (the request's, or the source's defaults where it left them out) being the
         * ones chosen. That's most starts; a transcode still asks again with the exact tracks, and so does
         * a styled subtitle the server must burn in ([burnInStyled]): only naming it gets the burn-in.
         */
        fun answersAlready(
            info: PlaybackInfoResponse,
            asked: PlaybackRequest,
            resolved: PlaybackRequest,
            burnInStyled: Boolean = false,
        ): Boolean {
            if (resolved == asked) return true
            if (resolved.tier != PlaybackTier.DIRECT_PLAY || info.errorCode != null) return false
            val source = info.mediaSources.singleOrNull() ?: return false
            if (source.id != resolved.mediaSourceId || !source.supportsDirectPlay) return false
            if (burnInStyled) {
                val chosen = source.mediaStreams?.firstOrNull { it.type == MediaStreamType.SUBTITLE && it.index == resolved.subtitleStreamIndex }
                if (DeviceProfileBuilder.isStyledSubtitle(chosen?.codec)) return false
            }
            val audio = asked.audioStreamIndex ?: source.defaultAudioStreamIndex
            val subtitle = asked.subtitleStreamIndex ?: source.defaultSubtitleStreamIndex ?: -1
            return audio == resolved.audioStreamIndex && subtitle == resolved.subtitleStreamIndex
        }

        /** Picks direct play or the server's HLS URL from a PlaybackInfo answer. */
        fun decide(
            info: PlaybackInfoResponse,
            request: PlaybackRequest,
            baseUrl: String,
            staticUrl: (MediaSourceInfo, String?) -> String,
        ): StreamPlan {
            info.errorCode?.let { throw PlaybackException("The server refused playback ($it)") }
            val source = info.mediaSources.firstOrNull { request.mediaSourceId == null || it.id == request.mediaSourceId }
                ?: info.mediaSources.firstOrNull()
                ?: throw PlaybackException("This item has no playable file")
            val streams = source.mediaStreams.orEmpty()
            val base = baseUrl.trimEnd('/')
            val (url, method, tier) = when {
                request.tier == PlaybackTier.DIRECT_PLAY && source.supportsDirectPlay ->
                    Triple(staticUrl(source, info.playSessionId), PlayMethod.DIRECT_PLAY, PlaybackTier.DIRECT_PLAY)
                source.transcodingUrl != null ->
                    Triple(base + source.transcodingUrl, PlayMethod.TRANSCODE, maxOf(request.tier, PlaybackTier.DIRECT_STREAM))
                else -> throw PlaybackException("The server can't stream this item to this device")
            }
            val externals = externalSubtitles(streams, base)
            val resolvedHlsContainer = if (method == PlayMethod.TRANSCODE) {
                StreamInfoText.queryParam(url, "SegmentContainer")?.lowercase() ?: request.hlsContainer
            } else {
                null
            }
            return StreamPlan(
                itemId = request.itemId,
                url = url,
                mediaSourceId = source.id,
                playSessionId = info.playSessionId,
                playMethod = method,
                tier = tier,
                streams = streams,
                audioStreamIndex = request.audioStreamIndex,
                subtitleStreamIndex = request.subtitleStreamIndex,
                externalSubtitles = externals,
                runTimeTicks = source.runTimeTicks,
                burnedSubtitleIndex = burnedSubtitle(method, request.subtitleStreamIndex, streams, externals),
                container = source.container,
                sourceBitrate = source.bitrate,
                hlsContainer = resolvedHlsContainer,
            )
        }

        /** The chosen subtitle when a transcode burns it into the picture (delivery ENCODE, not side-loaded). */
        fun burnedSubtitle(method: PlayMethod, subtitleIndex: Int?, streams: List<MediaStream>, externals: List<ExternalSubtitle>): Int? {
            if (method != PlayMethod.TRANSCODE || subtitleIndex == null || subtitleIndex < 0) return null
            if (externals.any { it.index == subtitleIndex }) return null
            val stream = streams.firstOrNull { it.type == MediaStreamType.SUBTITLE && it.index == subtitleIndex } ?: return null
            return subtitleIndex.takeIf { stream.deliveryMethod == SubtitleDeliveryMethod.ENCODE }
        }

        fun externalSubtitles(streams: List<MediaStream>, baseUrl: String): List<ExternalSubtitle> =
            streams.filter {
                it.type == MediaStreamType.SUBTITLE && it.deliveryMethod == SubtitleDeliveryMethod.EXTERNAL && it.deliveryUrl != null
            }.mapNotNull { s ->
                val mime = subtitleMime(s.codec) ?: return@mapNotNull null
                val url = s.deliveryUrl!!.let { if (s.isExternalUrl == true) it else baseUrl + it }
                ExternalSubtitle(s.index, url, mime, s.language, s.displayTitle ?: s.language ?: "Subtitle ${s.index}")
            }

        fun subtitleMime(codec: String?): String? = when (codec?.lowercase()) {
            "srt", "subrip" -> "application/x-subrip"
            "ass", "ssa" -> "text/x-ssa"
            "vtt", "webvtt" -> "text/vtt"
            else -> null
        }
    }
}
