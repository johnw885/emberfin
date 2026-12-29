package com.johnw.emberfin.data

import com.johnw.emberfin.data.ConnectionProblem.*
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.exception.InvalidContentException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.SecureConnectionException
import org.jellyfin.sdk.api.client.exception.TimeoutException
import org.jellyfin.sdk.discovery.RecommendedServerIssue
import org.jellyfin.sdk.model.ServerVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

class ConnectionProblemTest {
    private fun ssl(cause: Throwable) = SecureConnectionException("Unknown SSL error occurred", SSLHandshakeException("handshake").apply { initCause(cause) })

    @Test fun `name not found`() {
        assertEquals(NAME_NOT_FOUND, ConnectionProblem.of(TimeoutException("HTTP host unreachable", UnknownHostException("tv.example.com"))))
    }

    @Test fun `refused`() {
        val inner = ConnectException("connect failed: ECONNREFUSED (Connection refused)")
        assertEquals(REFUSED, ConnectionProblem.of(TimeoutException("Connection failed", ConnectException("Failed to connect").apply { initCause(inner) })))
    }

    @Test fun `timeout, however it's reported`() {
        listOf(
            TimeoutException("slow"),
            TimeoutException("slow", SocketTimeoutException("after 6000ms")),
            ApiClientException("io", NoRouteToHostException("no route")),
            TimeoutException("failed", ConnectException("connect failed: EHOSTUNREACH (No route to host)")),
        ).forEach { assertEquals(it.toString(), TIMEOUT, ConnectionProblem.of(it)) }
    }

    @Test fun `certificate problems`() {
        assertEquals(CERTIFICATE_UNTRUSTED, ConnectionProblem.of(ssl(CertificateException(CertPathValidatorException("Trust anchor for certification path not found.")))))
        assertEquals(CERTIFICATE_EXPIRED, ConnectionProblem.of(ssl(CertificateException("Chain validation failed", CertPathValidatorException("timestamp", CertificateExpiredException("x"))))))
        assertEquals(
            CERTIFICATE_EXPIRED,
            ConnectionProblem.of(ssl(CertPathValidatorException("timestamp", null, null, -1, CertPathValidatorException.BasicReason.EXPIRED))),
        )
        assertEquals(CERTIFICATE_NOT_YET_VALID, ConnectionProblem.of(ssl(CertificateException("Chain", CertificateNotYetValidException("x")))))
        assertEquals(CERTIFICATE_WRONG_NAME, ConnectionProblem.of(SecureConnectionException("x", SSLPeerUnverifiedException("Hostname tv.example.com not verified"))))
    }

    @Test fun `https to a port that speaks http isn't a certificate problem`() {
        assertEquals(NOT_SECURE, ConnectionProblem.of(SecureConnectionException("x", SSLException("Unable to parse TLS packet header"))))
    }

    @Test fun `statuses while looking for a server`() {
        listOf(401, 403).forEach { assertEquals(BLOCKED, ConnectionProblem.of(InvalidStatusException(it), probing = true)) }
        listOf(500, 502, 503).forEach { assertEquals(SERVER_ERROR, ConnectionProblem.of(InvalidStatusException(it), probing = true)) }
        listOf(302, 404).forEach { assertEquals(NOT_JELLYFIN, ConnectionProblem.of(InvalidStatusException(it), probing = true)) }
    }

    @Test fun `once connected, 401, 403 and 404 may be Jellyfin's own answers`() {
        listOf(401, 403, 404).forEach { assertEquals(UNKNOWN, ConnectionProblem.of(InvalidStatusException(it))) }
        assertEquals(SERVER_ERROR, ConnectionProblem.of(InvalidStatusException(503)))
    }

    @Test fun `not jellyfin, old version, local network, unknown`() {
        assertEquals(NOT_JELLYFIN, ConnectionProblem.of(InvalidContentException("Serialization failed")))
        assertEquals(UNSUPPORTED_VERSION, ConnectionProblem.of(UnsupportedServerException("10.11.5")))
        assertEquals(LOCAL_NETWORK_NOT_ALLOWED, ConnectionProblem.of(TimeoutException("x", LocalNetworkNotAllowedException(SocketTimeoutException()))))
        assertEquals(UNKNOWN, ConnectionProblem.of(ApiClientException("Unknown IO error occurred!", IOException("odd"))))
        assertEquals(UNKNOWN, ConnectionProblem.of(IllegalStateException("bug")))
    }

    @Test fun `a cause loop ends`() {
        val a = IOException("a")
        a.initCause(IOException("b", a))
        assertEquals(UNKNOWN, ConnectionProblem.of(a))
    }

    @Test fun `discovery issues`() {
        assertEquals(REFUSED, ConnectionProblem.of(RecommendedServerIssue.ServerUnreachable(TimeoutException("x", ConnectException("refused")))))
        assertEquals(CERTIFICATE_UNTRUSTED, ConnectionProblem.of(RecommendedServerIssue.SecureConnectionFailed(ssl(CertificateException("x")))))
        assertEquals(BLOCKED, ConnectionProblem.of(RecommendedServerIssue.MissingSystemInfo(InvalidStatusException(403))))
        assertEquals(NOT_JELLYFIN, ConnectionProblem.of(RecommendedServerIssue.MissingSystemInfo(null)))
        assertEquals(NOT_JELLYFIN, ConnectionProblem.of(RecommendedServerIssue.InvalidProductName("Other")))
        assertEquals(UNSUPPORTED_VERSION, ConnectionProblem.of(RecommendedServerIssue.UnsupportedServerVersion(ServerVersion(10, 11, 5))))
        assertNull(ConnectionProblem.of(RecommendedServerIssue.SlowResponse(2_000)))
        assertNull(ConnectionProblem.of(RecommendedServerIssue.MissingVersion))
    }

    @Test fun `the most useful problem wins, whatever the order`() {
        val ranked = listOf(CERTIFICATE_UNTRUSTED, BLOCKED, NOT_JELLYFIN, TIMEOUT, REFUSED, NAME_NOT_FOUND)
        ranked.indices.forEach { i ->
            assertEquals(ranked[i], ConnectionProblem.mostUseful(ranked.drop(i)))
            assertEquals(ranked[i], ConnectionProblem.mostUseful(ranked.drop(i).reversed()))
        }
        assertEquals(SERVER_ERROR, ConnectionProblem.mostUseful(listOf(NOT_SECURE, SERVER_ERROR)))
        assertEquals(LOCAL_NETWORK_NOT_ALLOWED, ConnectionProblem.mostUseful(listOf(NAME_NOT_FOUND, LOCAL_NETWORK_NOT_ALLOWED)))
        assertEquals(UNKNOWN, ConnectionProblem.mostUseful(emptyList()))
    }

    @Test fun `every message is one line that ends in a full stop`() {
        entries.forEach {
            assertFalse(it.name, '\n' in it.message)
            assertEquals(it.name, '.', it.message.last())
        }
    }
}
