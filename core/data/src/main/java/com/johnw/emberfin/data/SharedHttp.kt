package com.johnw.emberfin.data

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * The one OkHttp base for the whole app: the SDK ([JellyfinClientFactory]), ExoPlayer
 * (`ServerDataSource`) and Coil each take [base]`.newBuilder()`, so they share one connection
 * pool and one dispatcher thread pool. The base itself has no interceptors and sends no token:
 * each user adds what it needs (the SDK its own auth plus [ApiHealth]; ExoPlayer the token for
 * the server's origin only).
 *
 * The dispatcher's limits are raised from OkHttp's defaults (64 total, 5 per host): almost every
 * call goes to the one Jellyfin server, the SDK uses `Call.enqueue`, and a WebSocket (SyncPlay)
 * holds a per-host slot for its whole life, so 5 lanes made Home's parallel rows queue up.
 */
object SharedHttp {
    const val MAX_REQUESTS = 64
    const val MAX_REQUESTS_PER_HOST = 20
    const val MAX_IDLE_CONNECTIONS = 16
    const val KEEP_ALIVE_MINUTES = 5L

    val base: OkHttpClient by lazy { build() }

    internal fun build(): OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply { maxRequests = MAX_REQUESTS; maxRequestsPerHost = MAX_REQUESTS_PER_HOST })
        .connectionPool(ConnectionPool(MAX_IDLE_CONNECTIONS, KEEP_ALIVE_MINUTES, TimeUnit.MINUTES))
        .build()
}
