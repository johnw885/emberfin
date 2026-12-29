package com.johnw.emberfin.player

import com.johnw.emberfin.data.ConnectionProblem
import com.johnw.emberfin.data.LocalNetworkNotAllowedException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.TimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException

class PlayerErrorTextTest {
    private fun text(code: Int, http: Int? = null, unreachable: Boolean = false, exhausted: Boolean = false) =
        PlayerErrorText.of(code, "CODE_$code", http, unreachable, exhausted)

    @Test fun `HTTP status comes first`() {
        assertTrue(text(2004, http = 416).contains("HTTP 416"))
    }

    @Test fun `connection errors and an unreachable server say so`() {
        assertEquals("Lost the connection to the server.", text(2001))
        assertEquals("Lost the connection to the server.", text(2002))
        assertEquals("Lost the connection to the server.", text(2000, unreachable = true))
    }

    @Test fun `other IO errors blame the stream, not the device`() {
        // Was "won't play on this device, even in compatibility mode" though nothing had been tried.
        val t = text(2000)
        assertTrue(t, t.startsWith("The stream from the server stopped"))
    }

    @Test fun `only an exhausted fallback says the title won't play here`() {
        assertTrue(text(4003, exhausted = true).contains("even in compatibility mode"))
        assertTrue(text(1004).startsWith("Playback stopped unexpectedly"))
    }

    @Test fun `a title that can't load names the connection problem`() {
        fun text(cause: Exception) = playLoadError(TimeoutException("x", cause))
        assertTrue(text(UnknownHostException("h")).endsWith(ConnectionProblem.NAME_NOT_FOUND.savedServerMessage))
        assertTrue(text(ConnectException("refused")).endsWith(ConnectionProblem.REFUSED.message))
        assertTrue(text(LocalNetworkNotAllowedException(ConnectException("x"))).endsWith(ConnectionProblem.LOCAL_NETWORK_NOT_ALLOWED.message))
        assertTrue(playLoadError(InvalidStatusException(503)).endsWith(ConnectionProblem.SERVER_ERROR.message))
        assertTrue(playLoadError(IOException("reset")).startsWith("Can't reach the server"))
    }

    @Test fun `answers about the title or sign-in aren't connection problems`() {
        assertEquals("Your sign-in has expired.", playLoadError(InvalidStatusException(401)))
        assertEquals("This title is no longer on the server.", playLoadError(InvalidStatusException(404)))
        assertEquals("Can't play this right now (bug).", playLoadError(IllegalStateException("bug")))
    }
}
