package com.johnw.emberfin.profiles

import com.johnw.emberfin.data.ConnectionProblem
import com.johnw.emberfin.data.DifferentServerException
import com.johnw.emberfin.data.ServerNotFoundException
import com.johnw.emberfin.data.UnsupportedServerException
import com.johnw.emberfin.home.loadError
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.TimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException

class ConnectErrorTest {
    @Test fun connectingShowsTheKindAndTheServersVersion() {
        val none = ConnectError.connecting(ServerNotFoundException(ConnectionProblem.CERTIFICATE_EXPIRED))
        assertEquals(ConnectError(ConnectionProblem.CERTIFICATE_EXPIRED.message, ConnectionProblem.CERTIFICATE_EXPIRED), none)
        assertTrue(ConnectError.connecting(UnsupportedServerException("10.11.5")).message.contains("10.11.5"))
        assertEquals("Enter your server's address.", ConnectError.connecting(IllegalArgumentException("x")).message)
    }

    @Test fun aWrongPasswordIsNotReadAsBlocked() {
        val e = ConnectError.signingIn(InvalidStatusException(401))
        assertTrue(e.message.contains("username and password"))
        assertNull(e.problem)
        assertEquals(ConnectionProblem.NAME_NOT_FOUND.message, ConnectError.signingIn(TimeoutException("x", UnknownHostException("h"))).message)
    }

    @Test fun quickConnectOffIsSaid() {
        assertTrue(ConnectError.quickConnect(InvalidStatusException(401), started = false).message.contains("off"))
        assertTrue(ConnectError.quickConnect(InvalidStatusException(404), started = true).message.contains("404"))
    }

    @Test fun changingAddressTellsServersAndSignInsApart() {
        assertTrue(ConnectError.changingAddress(DifferentServerException()).message.contains("different"))
        assertTrue(ConnectError.changingAddress(InvalidStatusException(401)).message.contains("nothing was changed"))
        assertEquals(ConnectionProblem.TIMEOUT, ConnectError.changingAddress(TimeoutException("x")).problem)
    }

    @Test fun loadErrorsNameTheReason() {
        assertEquals("Couldn't load this title. ${ConnectionProblem.TIMEOUT.message}", loadError("this title", TimeoutException("x")))
        assertEquals(
            "Couldn't load this title. This TV can't find the server. Check the TV's network connection, then try again.",
            loadError("this title", TimeoutException("x", UnknownHostException("h"))),
        )
        assertEquals("Couldn't load this title (gone).", loadError("this title", IllegalStateException("gone")))
    }
}
