package com.johnw.emberfin.syncplay

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.jellyfin.sdk.api.client.util.ApiSerializer
import org.jellyfin.sdk.model.api.OutboundWebSocketMessage

/** The server refused the socket with an HTTP 4xx (token revoked, no access): retrying can't help. */
class SocketRejected(val code: Int) : Exception("The server refused the socket (HTTP $code)")

/**
 * SyncPlay's own connection to the server's WebSocket. The SDK's socket hands messages over
 * through a StateFlow, which keeps only the latest one, so of a burst (the server sends
 * GroupJoined, PlayQueue, StateUpdate and a command within a millisecond) only the first and last
 * arrive. Here every message is queued. The server sends to every socket of a session, so this
 * runs alongside the SDK's (remote control keeps using that one).
 */
class SyncPlaySocket(private val client: OkHttpClient = com.johnw.emberfin.data.SharedHttp.base) {
    /** Completes when the socket is open, so a join isn't sent before its answer can be heard. */
    val opened = CompletableDeferred<Unit>()

    fun messages(baseUrl: String, authorization: String): Flow<OutboundWebSocketMessage> = callbackFlow {
        val request = Request.Builder().url(socketUrl(baseUrl)).header("Authorization", authorization).build()
        val ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "Open")
                opened.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { ApiSerializer.decodeSocketMessage(text) }
                    .onSuccess { trySend(it) }
                    .onFailure { Log.w(TAG, "Couldn't read a socket message", it) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                channel.close()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                if (code != null && code in 400..499) {
                    val rejected = SocketRejected(code)
                    opened.completeExceptionally(rejected)
                    channel.close(rejected)
                } else {
                    channel.close(t)
                }
            }
        })
        // The server drops a socket that stays quiet past its keep-alive timeout (60 s by default).
        launch {
            while (true) {
                delay(KEEP_ALIVE_MS)
                ws.send(KEEP_ALIVE)
            }
        }
        awaitClose { ws.close(NORMAL_CLOSURE, null) }
    }
        .buffer(Channel.UNLIMITED)
        .retryWhen { cause, attempt ->
            if (!shouldRetry(cause)) {
                Log.w(TAG, "Socket refused; not retrying", cause)
                return@retryWhen false
            }
            Log.w(TAG, "Socket lost (attempt ${attempt + 1})", cause)
            delay(RETRY_MS * (attempt + 1).coerceAtMost(6))
            true
        }

    companion object {
        private const val TAG = "SyncPlaySocket"
        private const val KEEP_ALIVE = """{"MessageType":"KeepAlive"}"""
        private const val KEEP_ALIVE_MS = 25_000L
        private const val RETRY_MS = 2_000L
        private const val NORMAL_CLOSURE = 1000

        /** A lost socket is retried (network, server restart); one the server refused with a 4xx isn't. */
        fun shouldRetry(cause: Throwable): Boolean = cause !is SocketRejected

        /** `http://host:8096/jf` → `ws://host:8096/jf/socket`. Pure, so it's unit-tested. */
        fun socketUrl(baseUrl: String): String {
            val trimmed = baseUrl.trimEnd('/')
            val ws = when {
                trimmed.startsWith("https://", ignoreCase = true) -> "wss://" + trimmed.substring(8)
                trimmed.startsWith("http://", ignoreCase = true) -> "ws://" + trimmed.substring(7)
                else -> trimmed
            }
            return "$ws/socket"
        }
    }
}
