package com.johnw.emberfin.data

import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.TimeoutException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.ConnectException

class QuickConnectErrorTest {
    @Test fun `unknown or expired code`() {
        assertEquals(QuickConnectError.INVALID_CODE, QuickConnectError.of(InvalidStatusException(404)))
        assertEquals(QuickConnectError.INVALID_CODE, QuickConnectError.of(InvalidStatusException(400)))
    }

    @Test fun `quick connect off`() {
        assertEquals(QuickConnectError.DISABLED, QuickConnectError.of(InvalidStatusException(401)))
        assertEquals(QuickConnectError.DISABLED, QuickConnectError.of(InvalidStatusException(403)))
    }

    @Test fun `server unreachable`() {
        assertEquals(QuickConnectError.UNREACHABLE, QuickConnectError.of(ConnectException("refused")))
        assertEquals(QuickConnectError.UNREACHABLE, QuickConnectError.of(TimeoutException()))
        assertEquals(QuickConnectError.UNREACHABLE, QuickConnectError.of(ApiClientException("wrapped", ConnectException("refused"))))
    }

    @Test fun `anything else is a plain failure`() {
        assertEquals(QuickConnectError.FAILED, QuickConnectError.of(InvalidStatusException(500)))
        assertEquals(QuickConnectError.FAILED, QuickConnectError.of(IllegalStateException("odd answer")))
    }

    @Test fun `unreachable wins over a status`() {
        assertEquals(QuickConnectError.UNREACHABLE, QuickConnectError.of(status = 404, unreachable = true))
    }
}
