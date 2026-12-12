package com.johnw.emberfin.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
