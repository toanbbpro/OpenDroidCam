package com.toanbb.opendroidcam

import com.toanbb.opendroidcam.util.AppUpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {
    @Test
    fun comparesSemverCorrectly() {
        assertTrue(AppUpdateChecker.isNewerVersion("v1.2.0", "1.1.5"))
        assertTrue(AppUpdateChecker.isNewerVersion("v1.1.6", "1.1.5"))
        assertFalse(AppUpdateChecker.isNewerVersion("v1.1.5", "1.1.5"))
        assertFalse(AppUpdateChecker.isNewerVersion("v1.1.4", "1.1.5"))
    }

    @Test
    fun parsesGithubReleaseJsonWithApkAsset() {
        val json = """
            {
              "tag_name": "v1.2.0",
              "html_url": "https://github.com/toanbbpro/OpenDroidCam/releases/tag/v1.2.0",
              "assets": [
                {"name": "OpenDroidCam-v1.2.0-android.apk", "browser_download_url": "https://example.com/app.apk"}
              ]
            }
        """.trimIndent()
        val info = AppUpdateChecker.parseReleaseJson(json, "1.1.5", "com.toanbb.opendroidcam")
        assertNotNull(info)
        assertEquals("v1.2.0", info!!.latestVersion)
        assertEquals("https://example.com/app.apk", info.apkDownloadUrl)
        assertTrue(info.playStoreUrl.contains("com.toanbb.opendroidcam"))
        assertNull(AppUpdateChecker.parseReleaseJson(json, "1.2.0", "com.toanbb.opendroidcam"))
    }
}
