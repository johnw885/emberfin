package com.johnw.emberfin.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BundledLicensesTest {
    private val bundled = mapOf(
        BundledLicenses.APACHE_2_0 to "Apache License, Version 2.0 full text",
        BundledLicenses.BSD_3_CLAUSE to "BSD 3-Clause full text",
        BundledLicenses.MIT to "MIT full text",
        BundledLicenses.LGPL_2_1 to "GNU Lesser General Public License v2.1 full text",
        BundledLicenses.LGPL_3_0 to "GNU Lesser General Public License v3.0 full text",
        BundledLicenses.OFL_1_1 to "SIL Open Font License 1.1 full text",
    )

    @Test fun resolvesAllDependencyLicenseFamiliesWhenContentIsBlank() {
        assertTrue(
            BundledLicenses.resolveText("Apache-2.0", "The Apache License, Version 2.0", "http://www.apache.org/licenses/LICENSE-2.0.txt", null, bundled)
                .contains("Apache License, Version 2.0 full text"),
        )
        assertTrue(
            BundledLicenses.resolveText("BSD-3-Clause", "BSD-3-Clause", "https://opensource.org/licenses/BSD-3-Clause", "", bundled)
                .contains("BSD 3-Clause full text"),
        )
        assertTrue(
            BundledLicenses.resolveText("MIT", "MIT", "https://opensource.org/license/mit", null, bundled)
                .contains("MIT full text"),
        )
        assertTrue(
            BundledLicenses.resolveText("LGPL-2.1-or-later", "GNU Lesser General Public License v2.1 or later", "https://ffmpeg.org", null, bundled)
                .contains("GNU Lesser General Public License v2.1 full text"),
        )
        assertTrue(
            BundledLicenses.resolveText(null, "GNU Lesser General Public License v3.0", "https://www.gnu.org/licenses/lgpl-3.0.txt", null, bundled)
                .contains("GNU Lesser General Public License v3.0 full text"),
        )
    }

    @Test fun bundledExtrasIncludeFfmpegLgpl21Media3FfmpegAndInterOfl() {
        val extras = BundledLicenses.bundledExtras(bundled).associateBy { it.name }
        val inter = extras.getValue("Inter (font)")
        assertEquals("4", inter.version)
        assertEquals("OFL-1.1", inter.licenses)
        assertTrue(inter.text.contains("SIL Open Font License 1.1 full text"))

        val ffmpeg = extras.getValue("FFmpeg (audio decoders)")
        assertEquals("6.0", ffmpeg.version)
        assertEquals("GNU Lesser General Public License v2.1 or later", ffmpeg.licenses)
        assertTrue(ffmpeg.text.contains("https://ffmpeg.org"))
        assertTrue(ffmpeg.text.contains("GNU Lesser General Public License v2.1 full text"))

        val media3Ffmpeg = extras.getValue("Media3 FFmpeg extension")
        assertEquals("1.11.1", media3Ffmpeg.version)
        assertEquals("Apache-2.0", media3Ffmpeg.licenses)
        assertTrue(media3Ffmpeg.text.contains("https://developer.android.com/media/media3"))
        assertTrue(media3Ffmpeg.text.contains("Apache License, Version 2.0 full text"))
    }

    @Test fun prefersEmbeddedLicenseContentWhenPresent() {
        assertEquals(
            "Custom embedded text",
            BundledLicenses.resolveText("MIT", "MIT", null, "Custom embedded text", bundled),
        )
    }
}
