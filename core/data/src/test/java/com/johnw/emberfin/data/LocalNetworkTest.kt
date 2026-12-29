package com.johnw.emberfin.data

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLPeerUnverifiedException

class LocalNetworkTest {
    private fun local(ip: String) = LocalNetwork.isLocal(InetAddress.getByName(ip))

    @Test fun `only Android 17 and newer need the permission`() {
        assertFalse(LocalNetwork.isMissing(36) { false })
        assertTrue(LocalNetwork.isMissing(37) { false })
        assertFalse(LocalNetwork.isMissing(37) { true })
    }

    @Test fun `private addresses are local`() {
        listOf("10.0.0.5", "172.16.0.1", "172.31.255.1", "169.254.1.1", "100.64.0.1", "100.127.0.1", "fe80::1", "fd00::5").forEach { assertTrue(it, local(it)) }
        listOf("192.0.2.1", "172.32.0.1", "100.128.0.1", "100.63.0.1", "127.0.0.1", "::1", "2001:db8::1").forEach { assertFalse(it, local(it)) }
    }

    @Test fun `names are local by suffix or by what they resolve to`() {
        val unused: (String) -> List<InetAddress> = { error("no lookup needed") }
        listOf("jellyfin", "tv.local", "tv.lan", "TV.Home.Arpa.").forEach { assertTrue(it, LocalNetwork.isLocal(it, unused)) }
        assertTrue(LocalNetwork.isLocal("tv.example.com") { listOf(InetAddress.getByName("10.0.0.5")) })
        assertFalse(LocalNetwork.isLocal("tv.example.com") { listOf(InetAddress.getByName("192.0.2.1")) })
        assertFalse(LocalNetwork.isLocal("tv.example.com") { throw UnknownHostException() })
        assertFalse(LocalNetwork.isLocal("localhost", unused))
    }

    private fun call(health: ApiHealth, url: String, answer: () -> Int): Result<Unit> = runCatching {
        OkHttpClient.Builder().addInterceptor(health.interceptor).addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(answer()).message("").body("".toResponseBody()).build()
        }.build().newCall(Request.Builder().url(url).build()).execute().close()
    }

    @Test fun `a timeout at home without the permission is reported as not allowed`() {
        val health = ApiHealth(localNetworkMissing = { true })
        health.setActiveServer("http://10.0.0.5:8096")
        val e = call(health, "http://10.0.0.5:8096/x") { throw SocketTimeoutException() }.exceptionOrNull()!!
        assertEquals(ConnectionProblem.LOCAL_NETWORK_NOT_ALLOWED, ConnectionProblem.of(e))
        assertTrue(e.isUnreachable())
        assertTrue(health.unreachable.value)
        assertEquals(ConnectionProblem.LOCAL_NETWORK_NOT_ALLOWED, health.lastProblem.value)
    }

    @Test fun `other failures keep their own reason`() {
        val timeout: () -> Int = { throw SocketTimeoutException() }
        fun problem(missing: Boolean, url: String, answer: () -> Int) =
            ConnectionProblem.of(call(ApiHealth { missing }, url, answer).exceptionOrNull()!!)
        assertEquals(ConnectionProblem.TIMEOUT, problem(false, "http://10.0.0.5:8096", timeout))
        assertEquals(ConnectionProblem.TIMEOUT, problem(true, "http://192.0.2.1:8096", timeout))
        assertEquals(ConnectionProblem.CERTIFICATE_WRONG_NAME, problem(true, "http://10.0.0.5:8096") { throw SSLPeerUnverifiedException("x") })
    }

    @Test fun `the last problem outlives the outage, and only the active server counts`() {
        val health = ApiHealth()
        health.setActiveServer("http://10.0.0.5:8096")
        call(health, "http://192.0.2.1/x") { throw IOException("elsewhere") }
        assertNull(health.lastProblem.value)
        call(health, "http://10.0.0.5:8096/x") { throw SocketTimeoutException() }
        call(health, "http://10.0.0.5:8096/x") { 200 }
        assertFalse(health.unreachable.value)
        assertEquals(ConnectionProblem.TIMEOUT, health.lastProblem.value)
        call(health, "http://10.0.0.5:8096/x") { 503 }
        assertFalse(health.unreachable.value)
        assertEquals(ConnectionProblem.SERVER_ERROR, health.lastProblem.value)
    }
}
