package com.johnw.emberfin.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AboutFormatTest {
    @Test fun buildLabel() {
        assertEquals("Build 10203", AboutFormat.build(10203, "release"))
        assertEquals("Build 10203 (debug)", AboutFormat.build(10203, "debug"))
    }

    @Test fun serverVersion() {
        assertEquals("Jellyfin 10.11.5", AboutFormat.server("10.11.5"))
        assertEquals("Version unknown", AboutFormat.server(null))
        assertEquals("Version unknown", AboutFormat.server(""))
    }

    @Test fun cacheSize() {
        assertEquals("Empty", AboutFormat.cacheSize(0))
        assertEquals("1 MB", AboutFormat.cacheSize(10_000))
        assertEquals("48 MB", AboutFormat.cacheSize(48L * 1_048_576 + 1000))
    }
}
