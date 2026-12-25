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

    @Test
    fun pickLatestAndroidRelease_skipsWindowsOnlyReleases() {
        val raw = """
            [
              {
                "tag_name": "v1.4.1",
                "name": "EzWEBP v1.4.1",
                "html_url": "https://github.com/ArtonGX/EzWEBP/releases/tag/v1.4.1",
                "body": "Windows custom toolbar",
                "draft": false,
                "prerelease": false,
                "assets": [
                  {
                    "name": "EzWEBP-Setup-v1.4.1.exe",
                    "browser_download_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.4.1/EzWEBP-Setup-v1.4.1.exe"
                  },
                  {
                    "name": "EzWEBP-v1.4.1-win64.zip",
                    "browser_download_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.4.1/EzWEBP-v1.4.1-win64.zip"
                  }
                ]
              },
              {
                "tag_name": "v1.4.0",
                "name": "EzWEBP v1.4.0",
                "html_url": "https://github.com/ArtonGX/EzWEBP/releases/tag/v1.4.0",
                "body": "Both platforms",
                "draft": false,
                "prerelease": false,
                "assets": [
                  {
                    "name": "EzWEBP-Setup-v1.4.0.exe",
                    "browser_download_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.4.0/EzWEBP-Setup-v1.4.0.exe"
                  },
                  {
                    "name": "EzWEBP-v1.4.0-android.apk",
                    "browser_download_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.4.0/EzWEBP-v1.4.0-android.apk"
                  }
                ]
              }
            ]
        """.trimIndent()

        val cur = UpdateChecker.pickLatestAndroidRelease(raw, "1.4.0", "ArtonGX/EzWEBP")
        assertFalse(cur.updateAvailable)
        assertEquals("1.4.0", cur.latestVersion)

        val older = UpdateChecker.pickLatestAndroidRelease(raw, "1.3.1", "ArtonGX/EzWEBP")
        assertTrue(older.updateAvailable)
        assertEquals("1.4.0", older.latestVersion)
        assertTrue(older.apkDownloadUrl!!.endsWith("EzWEBP-v1.4.0-android.apk"))
    }
}
