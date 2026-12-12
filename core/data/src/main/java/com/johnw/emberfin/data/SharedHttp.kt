package com.johnw.emberfin.data

import okhttp3.OkHttpClient

/**
 * The one OkHttp base for the whole app: the SDK ([JellyfinClientFactory]), ExoPlayer
 * (`ServerDataSource`) and Coil each take [base]`.newBuilder()`, so they share one connection
 * pool and one dispatcher thread pool. The base itself has no interceptors and sends no token:
 * each user adds what it needs (the SDK its own auth plus [ApiHealth]; ExoPlayer the token for
 * the server's origin only).
 */
object SharedHttp {
    val base: OkHttpClient by lazy { OkHttpClient() }
}
