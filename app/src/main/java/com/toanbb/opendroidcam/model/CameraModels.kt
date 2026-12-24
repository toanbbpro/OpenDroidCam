package com.toanbb.opendroidcam.model

enum class VideoResolution(
    val width: Int,
    val height: Int,
    val label: String
) {
    SD_480P(640, 480, "480p"),
    HD_720P(1280, 720, "720p"),
    FHD_1080P(1920, 1080, "1080p"),
    UHD_4K(3840, 2160, "4K");

    companion object {
        fun fromLabel(label: String): VideoResolution? =
            entries.firstOrNull { it.label.equals(label.trim(), ignoreCase = true) }

        fun fromDimensions(w: Int, h: Int): VideoResolution? =
            entries.firstOrNull { (it.width == w && it.height == h) || (it.width == h && it.height == w) }
    }
}

enum class WhiteBalance(
    val label: String,
    val awbMode: Int
) {
    AUTO("Auto", 1),
    INCANDESCENT("Incandescent", 2),
    FLUORESCENT("Fluorescent", 3),
    DAYLIGHT("Daylight", 5),
    CLOUDY("Cloudy", 6),
    SHADE("Shade", 8);

    companion object {
        fun fromLabel(label: String): WhiteBalance? =
            entries.firstOrNull { it.label.equals(label.trim(), ignoreCase = true) || it.name.equals(label.trim(), ignoreCase = true) }
    }
}

enum class StreamOrientation(val label: String) {
    AUTO("auto"),
    LANDSCAPE("landscape"),
    PORTRAIT("portrait");

    companion object {
        fun fromLabel(label: String): StreamOrientation? =
            entries.firstOrNull { it.label.equals(label.trim(), ignoreCase = true) || it.name.equals(label.trim(), ignoreCase = true) }
    }
}

enum class BackgroundMode(
    val label: String,
    val key: String
) {
    OFF("Off", "off"),
    BLUR("Blur", "blur"),
    GREEN_SCREEN("Green", "green"),
    OFFICE("Office", "office"),
    STUDIO("Studio", "studio"),
    SUNSET("Sunset", "sunset"),
    CUSTOM("Custom", "custom");

    companion object {
        fun fromKey(s: String): BackgroundMode? =
            entries.firstOrNull {
                it.key.equals(s.trim(), ignoreCase = true) ||
                    it.label.equals(s.trim(), ignoreCase = true) ||
                    it.name.equals(s.trim(), ignoreCase = true)
            }
    }
}

enum class AppLanguage(
    val code: String,
    val label: String
) {
    SYSTEM("system", "System"),
    EN("en", "English"),
    VI("vi", "Tiếng Việt");

    companion object {
        fun fromCode(code: String): AppLanguage? =
            entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) || it.name.equals(code.trim(), ignoreCase = true) }
    }
}

enum class LensRole {
    MAIN,
    FRONT,
    WIDE
}

data class CameraLensInfo(
    val cameraId: String,
    val isFront: Boolean,
    val label: String,
    val focalLength: Float? = null,
    val role: LensRole = LensRole.MAIN
)

data class StreamState(
    val isStreaming: Boolean = false,
    val ipAddress: String = "0.0.0.0",
    val port: Int = 4747,
    val resolution: VideoResolution = VideoResolution.HD_720P,
    val targetFps: Int = 30,
    val actualFps: Int = 0,
    val jpegQuality: Int = 80,
    val selectedCameraId: String = "0",
    val availableCameras: List<CameraLensInfo> = emptyList(),
    val torchEnabled: Boolean = false,
    val hasFlash: Boolean = false,
    val micEnabled: Boolean = true,
    val zoomRatio: Float = 1.0f,
    val minZoom: Float = 1.0f,
    val maxZoom: Float = 4.0f,
    val exposureIndex: Int = 0,
    val minExposure: Int = -6,
    val maxExposure: Int = 6,
    val whiteBalance: WhiteBalance = WhiteBalance.AUTO,
    val aeLock: Boolean = false,
    val awbLock: Boolean = false,
    val manualFocus: Boolean = false,
    val focusDistance: Float = 0f,
    val supportsManualFocus: Boolean = false,
    val stabilization: Boolean = false,
    val supportsStabilization: Boolean = false,
    val orientation: StreamOrientation = StreamOrientation.LANDSCAPE,
    val backgroundMode: BackgroundMode = BackgroundMode.OFF,
    val hasCustomBackground: Boolean = false,
    val h264BitrateMbps: Int = 8,
    val noiseSuppression: Boolean = true,
    val mirrorHorizontal: Boolean = false,
    val mirrorVertical: Boolean = false,
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val privacyPaused: Boolean = false,
    val idlePowerSave: Boolean = true,
    val onboardingSeen: Boolean = false,
    val thermalWarning: Boolean = false,
    val batteryTempC: Float = 0f,
    val activeVideoClients: Int = 0,
    val activeH264Clients: Int = 0,
    val activeAudioClients: Int = 0,
    val actualWidth: Int = 0,
    val actualHeight: Int = 0,
    val blackoutMode: Boolean = false,
    val keepScreenOn: Boolean = true,
    val authEnabled: Boolean = false,
    val authToken: String = "",
    val usbOnlyMode: Boolean = false,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val batteryPercent: Int = 100,
    val presetSlots: List<Boolean> = listOf(false, false, false),
    val errorMessage: String? = null
)
