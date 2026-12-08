package com.johnw.emberfin.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.jellyfin.sdk.discovery.RecommendedServerInfoScore
import org.junit.Test

class ServerVersionsTest {
    @Test fun `12 and newer are supported`() {
        listOf("12.0.0", "12.4.0", "12.4", "13.0.0", "12.0.0-rc1").forEach { assertTrue(it, ServerVersions.isSupported(it)) }
    }

    @Test fun `older servers are refused`() {
        listOf("10.11.5", "10.10.7", "11.9.9").forEach { assertFalse(it, ServerVersions.isSupported(it)) }
    }

    @Test fun `unknown versions are let through`() {
        assertTrue(ServerVersions.isSupported(""))
        assertTrue(ServerVersions.isSupported("unstable"))
    }

    @Test fun `parse splits dotted numbers`() {
        assertEquals(listOf(12, 4, 0), ServerVersions.parse("12.4.0"))
        assertNull(ServerVersions.parse("x.y"))
    }
}

class NormalizeTest {
    @Test fun `bare host gets http`() {
        assertEquals("http://tv.example:8096", ServerRepository.normalize("  tv.example:8096/ "))
    }

    @Test fun `scheme is matched case-insensitively and lower-cased`() {
        assertEquals("https://TV.EXAMPLE", ServerRepository.normalize("HTTPS://TV.EXAMPLE"))
        assertEquals("http://tv.example:8096", ServerRepository.normalize("Http://tv.example:8096/"))
        assertTrue(ServerRepository.hasScheme("HTTPS://x"))
        assertFalse(ServerRepository.hasScheme("x:8096"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `empty input is refused`() {
        ServerRepository.normalize("  / ")
    }

    @Test fun `best reachable candidate wins by score then speed`() {
        val info = org.jellyfin.sdk.model.api.PublicSystemInfo(version = "12.0.0")
        val pick = ServerRepository.pickBest(listOf(
            ServerRepository.Candidate("https://a", RecommendedServerInfoScore.GREAT, 10, null),
            ServerRepository.Candidate("http://b", RecommendedServerInfoScore.OK, 5, info),
            ServerRepository.Candidate("https://c", RecommendedServerInfoScore.GOOD, 50, info),
            ServerRepository.Candidate("http://d", RecommendedServerInfoScore.GOOD, 20, info),
        ))
        assertEquals("http://d", pick?.address)
        assertNull(ServerRepository.pickBest(listOf(ServerRepository.Candidate("x", RecommendedServerInfoScore.GREAT, 1, null))))
    }
}
