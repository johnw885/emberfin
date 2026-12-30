package com.johnw.emberfin.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread

class SubtitleFilesTest {
    private val asked = mutableListOf<String>()
    private val files = SubtitleFiles { url -> asked += url; url.toByteArray() }

    @Test fun `a file is fetched once and then at hand`() = runBlocking {
        assertNull(files["a"])
        assertTrue(files.load("a"))
        assertTrue(files.load("a"))
        assertArrayEquals("a".toByteArray(), files["a"])
        assertEquals(listOf("a"), asked)
    }

    @Test fun `a failed or empty file isn't kept, so picking it again asks again`() = runBlocking {
        var tries = 0
        val flaky = SubtitleFiles { if (tries++ == 0) throw IOException("no") else if (tries == 2) ByteArray(0) else byteArrayOf(1) }
        assertFalse(flaky.load("a"))
        assertFalse(flaky.load("a"))
        assertNull(flaky["a"])
        assertTrue(flaky.load("a"))
        assertNotNull(flaky["a"])
    }

    @Test fun `picking something else is not a failure`() {
        val cancelled = SubtitleFiles { throw CancellationException("another track") }
        assertThrows(CancellationException::class.java) { runBlocking { cancelled.load("a") } }
    }

    @Test fun `only the last used files stay`() = runBlocking {
        repeat(SubtitleFiles.MAX_FILES) { files.load("$it") }
        files["0"]
        files.load("new")
        assertNotNull(files["0"])
        assertNull(files["1"])
        assertNotNull(files["new"])
    }

    /** Answers one request with [response] and gives back what was asked. */
    private fun serveOnce(response: String, block: (base: String) -> Unit): String = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { socket ->
        val request = CompletableFuture<String>()
        thread {
            socket.accept().use { client ->
                val lines = client.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine()?.takeIf(String::isNotEmpty) }.toList() }
                client.getOutputStream().write(response.toByteArray())
                request.complete(lines.joinToString("\n"))
            }
        }
        block("http://127.0.0.1:${socket.localPort}")
        request.get()
    }

    @Test fun `a download sends the token to the server and returns the whole file`() {
        val request = serveOnce("HTTP/1.1 200 OK\r\nContent-Length: 5\r\nConnection: close\r\n\r\nlines") { base ->
            val bytes = runBlocking { ServerDataSource.download("$base/Subtitles/2/0/Stream.srt", base, "MediaBrowser Token=t") }
            assertEquals("lines", String(bytes))
        }
        assertTrue(request.startsWith("GET /Subtitles/2/0/Stream.srt"))
        assertTrue("Authorization: MediaBrowser Token=t" in request)
    }

    @Test fun `another host gets no token, and an error is a failure`() {
        val request = serveOnce("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n") { base ->
            assertThrows(IOException::class.java) {
                runBlocking { ServerDataSource.download("$base/a.srt", "http://media.test:8096", "MediaBrowser Token=t") }
            }
        }
        assertFalse("Authorization" in request)
    }
}
