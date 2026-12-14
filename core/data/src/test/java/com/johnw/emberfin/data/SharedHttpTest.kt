package com.johnw.emberfin.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SharedHttpTest {
    @Test
    fun dispatcherHasRaisedLimits() {
        val d = SharedHttp.build().dispatcher
        assertEquals(64, d.maxRequests)
        assertEquals(20, d.maxRequestsPerHost)
    }

    @Test
    fun derivedClientsShareDispatcherAndPool() {
        val base = SharedHttp.base
        val derived = base.newBuilder().build()
        assertSame(base.dispatcher, derived.dispatcher)
        assertSame(base.connectionPool, derived.connectionPool)
        assertEquals(20, derived.dispatcher.maxRequestsPerHost)
    }
}
