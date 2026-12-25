package com.artongx.ezwebp

import com.artongx.ezwebp.core.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    @Test
    fun compareSemver_ordersVersionsCorrectly() {
        assertTrue(UpdateChecker.compareSemver("1.3.0", "1.2.1") > 0)
        assertTrue(UpdateChecker.compareSemver("v1.2.1", "1.2.1") == 0)
        assertTrue(UpdateChecker.compareSemver("1.2.0", "1.2.1") < 0)
    }

    @Test
    fun parseChangelogAndDetectFeatureRelease() {
        val md = """
            # Changelog

            ## v1.3.0
            ### What's New
            - **Favorites**: Star items in your Library.
            - **OLED Mode**: Hold the theme button.

            ## v1.2.1
            ### Fixes
            - **Dialog Fix**: Fixed picker filters.
        """.trimIndent()

        val sec130 = UpdateChecker.getChangelogForVersion(md, "1.3.0")
        assertNotNull(sec130)
        assertEquals(2, sec130!!.bullets.size)
        assertTrue(UpdateChecker.isFeatureRelease("1.2.1", "1.3.0", sec130))

        val sec121 = UpdateChecker.getChangelogForVersion(md, "1.2.1")
        assertNotNull(sec121)
        assertFalse(sec121!!.isFeatureRelease)
        assertFalse(UpdateChecker.isFeatureRelease("1.2.0", "1.2.1", sec121))
    }
}
