package com.johnw.emberfin.playback

import com.johnw.emberfin.playback.Fixtures.audio
import com.johnw.emberfin.playback.Fixtures.source
import com.johnw.emberfin.playback.Fixtures.sub
import com.johnw.emberfin.playback.Fixtures.video
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Burn in styled (ASS) subtitles": the profile, the track mapping and the negotiator must agree. */
class BurnInSubtitlesTest {
    private val caps = DeviceCapabilities(
        videoDecoders = emptyList(), hdr = emptySet(), audioCodecs = setOf("aac"), maxAudioChannels = 2,
        atmosPassthrough = false, passthroughCodecs = emptySet(),
    )
    private val streams = listOf(video(0), audio(1, "aac"), sub(2, "ass"), sub(3, "subrip"))
    private val asked = PlaybackRequest(UUID(0, 1), UUID(0, 2), 120_000_000)

    private fun formats(burnIn: Boolean, method: SubtitleDeliveryMethod) =
        DeviceProfileBuilder.from(caps, PlaybackSettings(burnInStyledSubtitles = burnIn)).build(1_000_000)
            .subtitleProfiles.filter { it.method == method }.mapNotNull { it.format }

    @Test fun `the profile leaves out ASS and SSA only when burning in`() {
        listOf(SubtitleDeliveryMethod.EMBED, SubtitleDeliveryMethod.EXTERNAL).forEach { method ->
            assertTrue(formats(burnIn = false, method).containsAll(listOf("ass", "ssa")))
            assertEquals(formats(burnIn = false, method) - setOf("ass", "ssa"), formats(burnIn = true, method))
            assertTrue("subrip" in formats(burnIn = true, method))
        }
    }

    private fun plan(subtitle: Int, burned: Boolean): StreamPlan {
        val sent = if (burned) streams.map { if (it.index == subtitle) it.copy(deliveryMethod = SubtitleDeliveryMethod.ENCODE) else it } else streams
        return PlaybackNegotiator.decide(
            PlaybackInfoResponse(listOf(source(streams = sent, directPlay = !burned, transcodingUrl = if (burned) "/m.m3u8" else null)), "ps", null),
            asked.copy(audioStreamIndex = 1, subtitleStreamIndex = subtitle), "http://s.test",
        ) { _, _ -> "http://s.test/static" }
    }

    @Test fun `picking an ASS track asks for a new stream only when burning in`() {
        val direct = plan(subtitle = -1, burned = false)
        assertEquals(TrackTarget.Embedded(0), TrackMapper.subtitle(direct, 2))
        assertEquals(TrackTarget.Renegotiate, TrackMapper.subtitle(direct, 2, burnInStyled = true))
        assertEquals(TrackTarget.Embedded(1), TrackMapper.subtitle(direct, 3, burnInStyled = true))
        assertEquals(TrackTarget.Off, TrackMapper.subtitle(direct, null, burnInStyled = true))
    }

    @Test fun `a burned-in ASS track is part of the picture`() {
        val burned = plan(subtitle = 2, burned = true)
        assertEquals(2, burned.burnedSubtitleIndex)
        assertEquals(TrackTarget.BurnedIn, TrackMapper.subtitle(burned, 2, burnInStyled = true))
        assertEquals(TrackTarget.Renegotiate, TrackMapper.subtitle(burned, null, burnInStyled = true))
    }

    @Test fun `a default ASS track needs the second call when burning in`() {
        fun answers(defaultSubtitle: Int, burnIn: Boolean): Boolean {
            val src = source(streams = streams, defaultAudio = 1, defaultSubtitle = defaultSubtitle)
            val resolved = asked.copy(mediaSourceId = src.id, audioStreamIndex = 1, subtitleStreamIndex = defaultSubtitle)
            return PlaybackNegotiator.answersAlready(PlaybackInfoResponse(listOf(src), "ps", null), asked, resolved, burnIn)
        }
        assertTrue(answers(2, burnIn = false))
        assertFalse(answers(2, burnIn = true))
        assertTrue(answers(3, burnIn = true))
        assertTrue(answers(-1, burnIn = true))
    }
}
