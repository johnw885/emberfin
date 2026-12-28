package com.johnw.emberfin.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.johnw.emberfin.data.SharedHttp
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

    /** Every player (and the billboard trailers) shares this, on the app-wide OkHttp base. */
    private val client: OkHttpClient by lazy { SharedHttp.base.newBuilder().build() }

    fun factory(serverUrl: String?, authorizationHeader: String): DataSource.Factory {
        val upstream = OkHttpDataSource.Factory(client).setUserAgent(USER_AGENT)
        val server = serverUrl?.let(::origin)
        val authorized = ResolvingDataSource.Factory(upstream) { spec ->
            if (isServer(spec.uri.toString(), server)) spec.withAdditionalHeaders(mapOf("Authorization" to authorizationHeader)) else spec
        }
        return HlsMasterPlaylistFilteringDataSource.Factory(TfdtSanitizingDataSource.Factory(authorized))
    }

    /** scheme://host:port, so http://x:8096/a and http://x:8096/b match. Null for anything that isn't http(s). */
    fun origin(url: String): String? = com.johnw.emberfin.data.ApiHealth.origin(url)

    /** Whether [url] goes to the server whose origin is [serverOrigin]. */
    fun isServer(url: String, serverOrigin: String?): Boolean = serverOrigin != null && origin(url) == serverOrigin
}
