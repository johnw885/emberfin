package com.johnw.emberfin.playback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.HttpClientOptions
import org.jellyfin.sdk.api.client.HttpMethod
import org.jellyfin.sdk.api.client.RawResponse
import org.jellyfin.sdk.api.sockets.SocketApi
import org.jellyfin.sdk.model.ClientInfo
import org.jellyfin.sdk.model.DeviceInfo
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.PlayMethod
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Collections

class ProgressReporterTest {
    /** Records the calls in the order they finish; the "stopped" report takes until [stopGate] opens. */
    private class FakeApi(val stopGate: CompletableDeferred<Unit>) : ApiClient() {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override val baseUrl = "http://server.test"
        override val accessToken: String? = null
        override val clientInfo = ClientInfo("Emberfin", "test")
        override val deviceInfo = DeviceInfo("device", "TV")
        override val httpClientOptions = HttpClientOptions()
        override val webSocket: SocketApi get() = error("not used")
        override fun update(baseUrl: String?, accessToken: String?, clientInfo: ClientInfo, deviceInfo: DeviceInfo) = Unit
        override suspend fun request(
            method: HttpMethod, pathTemplate: String, pathParameters: Map<String, Any?>, queryParameters: Map<String, Any?>, requestBody: Any?,
        ): RawResponse {
            if (pathTemplate.endsWith("/Stopped")) stopGate.await()
            calls += pathTemplate
            return RawResponse(ByteArray(0), 204, emptyMap())
        }
    }

    private fun plan(session: String, method: PlayMethod) = StreamPlan(
        itemId = UUID(0, 1), url = "", mediaSourceId = null, playSessionId = session, playMethod = method,
        tier = PlaybackTier.DIRECT_PLAY, streams = emptyList(), audioStreamIndex = null, subtitleStreamIndex = null,
        externalSubtitles = emptyList(), runTimeTicks = null,
    )

    /** Changing the audio track restarted the stream: the server got "playing", then the old stream's "stopped". */
    @Test fun `the next stream's start waits for a slow stop of the one before`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val api = FakeApi(gate)
        val queue = SerialQueue(this, Dispatchers.Default)
        val old = ProgressReporter(api, plan("old", PlayMethod.TRANSCODE), queue)
        val new = ProgressReporter(api, plan("new", PlayMethod.DIRECT_PLAY), queue)
        old.start(0, paused = false)
        old.stop(10_000)
        new.start(10_000, paused = false)
        gate.complete(Unit)
        queue.submit {}.join()
        assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Stopped", "/Videos/ActiveEncodings", "/Sessions/Playing"), api.calls)
    }
}
