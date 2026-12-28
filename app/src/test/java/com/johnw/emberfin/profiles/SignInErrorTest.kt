package com.johnw.emberfin.profiles

import org.junit.Assert.assertTrue
import org.junit.Test

class SignInErrorTest {
    @Test fun differentiatesNetworkForbiddenServerAndCredentialsErrors() {
        val net = signInErrorMessage(status = null, unreachable = true)
        val forbidden = signInErrorMessage(status = 403, unreachable = false)
        val server = signInErrorMessage(status = 500, unreachable = false)
        val badCreds = signInErrorMessage(status = 401, unreachable = false)
        assertTrue(net.contains("reach", ignoreCase = true))
        assertTrue(forbidden.contains("403"))
        assertTrue(server.contains("500"))
        assertTrue(badCreds.contains("username and password", ignoreCase = true))
    }
}
