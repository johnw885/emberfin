package com.johnw.emberfin.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerDataSourceTest {
    private val server = ServerDataSource.origin("http://media.test:8096/jellyfin")

    @Test fun `origin keeps scheme, host and port only`() {
        assertEquals("http://media.test:8096", server)
        assertEquals("https://media.test:443", ServerDataSource.origin("https://MEDIA.test/x?y=1"))
        assertNull(ServerDataSource.origin("file:///sdcard/x.srt"))
        assertNull(ServerDataSource.origin("not a url"))
    }

    @Test fun `the server's own URLs get the token`() {
        assertTrue(ServerDataSource.isServer("http://media.test:8096/Videos/1/stream.mkv?static=true", server))
        assertTrue(ServerDataSource.isServer("http://MEDIA.test:8096/videos/1/master.m3u8", server))
    }

    @Test fun `other hosts, ports and schemes don't`() {
        assertFalse(ServerDataSource.isServer("http://subs.example.test/a.srt", server))
        assertFalse(ServerDataSource.isServer("http://media.test:8920/Videos/1/stream", server))
        assertFalse(ServerDataSource.isServer("https://media.test:8096/Videos/1/stream", server))
        assertFalse(ServerDataSource.isServer("http://media.test.evil.test:8096/x", server))
    }

    @Test fun `no server means no token`() {
        assertFalse(ServerDataSource.isServer("http://media.test:8096/x", null))
    }
}
