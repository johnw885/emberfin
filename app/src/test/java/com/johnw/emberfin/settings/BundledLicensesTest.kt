package com.johnw.emberfin.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BundledLicensesTest {
    private val bundled = mapOf(
        BundledLicenses.APACHE_2_0 to "Apache License, Version 2.0 full text",
        BundledLicenses.BSD_3_CLAUSE to "BSD 3-Clause full text",
        BundledLicenses.MIT to "MIT full text",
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
            BundledLicenses.resolveText(null, "GNU Lesser General Public License v3.0", "https://www.gnu.org/licenses/lgpl-3.0.txt", null, bundled)
                .contains("GNU Lesser General Public License v3.0 full text"),
        )
    }

    @Test fun prefersEmbeddedLicenseContentWhenPresent() {
        assertEquals(
            "Custom embedded text",
            BundledLicenses.resolveText("MIT", "MIT", null, "Custom embedded text", bundled),
        )
    }
}
