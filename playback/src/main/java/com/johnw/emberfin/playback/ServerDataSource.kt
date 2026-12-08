package com.johnw.emberfin.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/**
 * HTTP for ExoPlayer that sends the Jellyfin token only to the Jellyfin server. A default
 * header would go with every request: external subtitle URLs, trailers on other hosts, and
 * redirects. Here the header is added per request, only when its origin is the server's, and
 * OkHttp drops `Authorization` itself when a redirect leaves that host.
 */
@OptIn(UnstableApi::class)
object ServerDataSource {
    private const val USER_AGENT = "Emberfin"

    /** One connection pool for every player. */
    private val client: OkHttpClient by lazy { OkHttpClient.Builder().build() }

    fun factory(serverUrl: String?, authorizationHeader: String): DataSource.Factory {
        val upstream = OkHttpDataSource.Factory(client).setUserAgent(USER_AGENT)
        val server = serverUrl?.let(::origin)
        return ResolvingDataSource.Factory(upstream) { spec ->
            if (isServer(spec.uri.toString(), server)) spec.withAdditionalHeaders(mapOf("Authorization" to authorizationHeader)) else spec
        }
    }

    /** scheme://host:port, so http://x:8096/a and http://x:8096/b match. Null for anything that isn't http(s). */
    fun origin(url: String): String? = url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }

    /** Whether [url] goes to the server whose origin is [serverOrigin]. */
    fun isServer(url: String, serverOrigin: String?): Boolean = serverOrigin != null && origin(url) == serverOrigin
}
