package com.toanbb.opendroidcam

import com.toanbb.opendroidcam.model.AppLanguage
import com.toanbb.opendroidcam.model.BackgroundMode
import com.toanbb.opendroidcam.model.PersistedSettings
import com.toanbb.opendroidcam.model.StreamOrientation
import com.toanbb.opendroidcam.model.VideoResolution
import com.toanbb.opendroidcam.model.WhiteBalance
import org.junit.Assert.assertEquals
import org.junit.Test

class PersistedSettingsTest {

    @Test
    fun roundTripPreservesAllFields() {
        val original = PersistedSettings(
            cameraId = "2",
            resolution = VideoResolution.UHD_4K,
            targetFps = 60,
            jpegQuality = 92,
            port = 5050,
            micEnabled = false,
            zoomRatio = 2.5f,
            exposureIndex = -3,
            keepScreenOn = false,
            whiteBalance = WhiteBalance.DAYLIGHT,
            aeLock = true,
            awbLock = true,
            manualFocus = true,
            focusDistance = 0.75f,
            stabilization = true,
            orientation = StreamOrientation.PORTRAIT,
            backgroundMode = BackgroundMode.OFFICE,
            h264BitrateMbps = 16,
            authEnabled = true,
            authToken = "654321",
            usbOnlyMode = true,
            language = AppLanguage.VI
        )

        val restored = PersistedSettings.fromMap(original.toMap())
        assertEquals(original, restored)
    }

    @Test
    fun invalidAndOutOfRangeValuesFallbackAndClamp() {
        val messy = mapOf(
            "cameraId" to "",
            "resolution" to "8K",
            "targetFps" to "999",
            "jpegQuality" to "5",
            "port" to "80",
            "micEnabled" to "maybe",
            "zoomRatio" to "50.0",
            "exposureIndex" to "-100",
            "whiteBalance" to "neon",
            "focusDistance" to "2.5",
            "orientation" to "upside_down",
            "backgroundMode" to "invalid_bg",
            "h264BitrateMbps" to "100",
            "authEnabled" to "nope",
            "usbOnlyMode" to "bad",
            "language" to "fr"
        )

        val parsed = PersistedSettings.fromMap(messy)
        assertEquals("0", parsed.cameraId)
        assertEquals(VideoResolution.HD_720P, parsed.resolution)
        assertEquals(60, parsed.targetFps)
        assertEquals(30, parsed.jpegQuality)
        assertEquals(1024, parsed.port)
        assertEquals(true, parsed.micEnabled)
        assertEquals(20.0f, parsed.zoomRatio, 0.001f)
        assertEquals(-24, parsed.exposureIndex)
        assertEquals(WhiteBalance.AUTO, parsed.whiteBalance)
        assertEquals(1.0f, parsed.focusDistance, 0.001f)
        assertEquals(StreamOrientation.LANDSCAPE, parsed.orientation)
        assertEquals(BackgroundMode.OFF, parsed.backgroundMode)
        assertEquals(50, parsed.h264BitrateMbps)
        assertEquals(false, parsed.authEnabled)
        assertEquals("", parsed.authToken)
        assertEquals(false, parsed.usbOnlyMode)
        assertEquals(AppLanguage.SYSTEM, parsed.language)
    }
}
