package com.toanbb.opendroidcam.model

data class PersistedSettings(
    val cameraId: String = "0",
    val resolution: VideoResolution = VideoResolution.HD_720P,
    val targetFps: Int = 30,
    val jpegQuality: Int = 80,
    val port: Int = 4747,
    val micEnabled: Boolean = true,
    val zoomRatio: Float = 1.0f,
    val exposureIndex: Int = 0,
    val keepScreenOn: Boolean = true,
    val whiteBalance: WhiteBalance = WhiteBalance.AUTO,
    val aeLock: Boolean = false,
    val awbLock: Boolean = false,
    val manualFocus: Boolean = false,
    val focusDistance: Float = 0f,
    val stabilization: Boolean = false,
    val orientation: StreamOrientation = StreamOrientation.LANDSCAPE,
    val backgroundMode: BackgroundMode = BackgroundMode.OFF,
    val h264BitrateMbps: Int = 8,
    val authEnabled: Boolean = false,
    val authToken: String = "",
    val usbOnlyMode: Boolean = false,
    val language: AppLanguage = AppLanguage.SYSTEM
) {
    fun toMap(): Map<String, String> = mapOf(
        "cameraId" to cameraId,
        "resolution" to resolution.label,
        "targetFps" to targetFps.toString(),
        "jpegQuality" to jpegQuality.toString(),
        "port" to port.toString(),
        "micEnabled" to micEnabled.toString(),
        "zoomRatio" to zoomRatio.toString(),
        "exposureIndex" to exposureIndex.toString(),
        "keepScreenOn" to keepScreenOn.toString(),
        "whiteBalance" to whiteBalance.label,
        "aeLock" to aeLock.toString(),
        "awbLock" to awbLock.toString(),
        "manualFocus" to manualFocus.toString(),
        "focusDistance" to focusDistance.toString(),
        "stabilization" to stabilization.toString(),
        "orientation" to orientation.label,
        "backgroundMode" to backgroundMode.key,
        "h264BitrateMbps" to h264BitrateMbps.toString(),
        "authEnabled" to authEnabled.toString(),
        "authToken" to authToken,
        "usbOnlyMode" to usbOnlyMode.toString(),
        "language" to language.code
    )

    companion object {
        fun fromMap(m: Map<String, String>): PersistedSettings {
            val defaults = PersistedSettings()
            return PersistedSettings(
                cameraId = m["cameraId"]?.takeIf { it.isNotBlank() } ?: defaults.cameraId,
                resolution = m["resolution"]?.let { VideoResolution.fromLabel(it) } ?: defaults.resolution,
                targetFps = (m["targetFps"]?.toIntOrNull() ?: defaults.targetFps).coerceIn(10, 60),
                jpegQuality = (m["jpegQuality"]?.toIntOrNull() ?: defaults.jpegQuality).coerceIn(30, 98),
                port = (m["port"]?.toIntOrNull() ?: defaults.port).coerceIn(1024, 65535),
                micEnabled = m["micEnabled"]?.toBooleanStrictOrNull() ?: defaults.micEnabled,
                zoomRatio = (m["zoomRatio"]?.toFloatOrNull() ?: defaults.zoomRatio).coerceIn(1.0f, 20.0f),
                exposureIndex = (m["exposureIndex"]?.toIntOrNull() ?: defaults.exposureIndex).coerceIn(-24, 24),
                keepScreenOn = m["keepScreenOn"]?.toBooleanStrictOrNull() ?: defaults.keepScreenOn,
                whiteBalance = m["whiteBalance"]?.let { WhiteBalance.fromLabel(it) } ?: defaults.whiteBalance,
                aeLock = m["aeLock"]?.toBooleanStrictOrNull() ?: defaults.aeLock,
                awbLock = m["awbLock"]?.toBooleanStrictOrNull() ?: defaults.awbLock,
                manualFocus = m["manualFocus"]?.toBooleanStrictOrNull() ?: defaults.manualFocus,
                focusDistance = (m["focusDistance"]?.toFloatOrNull() ?: defaults.focusDistance).coerceIn(0f, 1f),
                stabilization = m["stabilization"]?.toBooleanStrictOrNull() ?: defaults.stabilization,
                orientation = m["orientation"]?.let { StreamOrientation.fromLabel(it) } ?: defaults.orientation,
                backgroundMode = m["backgroundMode"]?.let { BackgroundMode.fromKey(it) } ?: defaults.backgroundMode,
                h264BitrateMbps = (m["h264BitrateMbps"]?.toIntOrNull() ?: defaults.h264BitrateMbps).coerceIn(1, 50),
                authEnabled = m["authEnabled"]?.toBooleanStrictOrNull() ?: defaults.authEnabled,
                authToken = (m["authToken"] ?: defaults.authToken).take(64),
                usbOnlyMode = m["usbOnlyMode"]?.toBooleanStrictOrNull() ?: defaults.usbOnlyMode,
                language = m["language"]?.let { AppLanguage.fromCode(it) } ?: defaults.language
            )
        }
    }
}

fun StreamState.toPersisted(): PersistedSettings = PersistedSettings(
    cameraId = selectedCameraId,
    resolution = resolution,
    targetFps = targetFps,
    jpegQuality = jpegQuality,
    port = port,
    micEnabled = micEnabled,
    zoomRatio = zoomRatio,
    exposureIndex = exposureIndex,
    keepScreenOn = keepScreenOn,
    whiteBalance = whiteBalance,
    aeLock = aeLock,
    awbLock = awbLock,
    manualFocus = manualFocus,
    focusDistance = focusDistance,
    stabilization = stabilization,
    orientation = orientation,
    backgroundMode = backgroundMode,
    h264BitrateMbps = h264BitrateMbps,
    authEnabled = authEnabled,
    authToken = authToken,
    usbOnlyMode = usbOnlyMode,
    language = language
)

fun StreamState.withPersisted(p: PersistedSettings): StreamState = copy(
    selectedCameraId = p.cameraId,
    resolution = p.resolution,
    targetFps = p.targetFps,
    jpegQuality = p.jpegQuality,
    port = if (isStreaming) port else p.port,
    micEnabled = p.micEnabled,
    zoomRatio = p.zoomRatio.coerceIn(minZoom, maxZoom),
    exposureIndex = p.exposureIndex.coerceIn(minExposure, maxExposure),
    keepScreenOn = p.keepScreenOn,
    whiteBalance = p.whiteBalance,
    aeLock = p.aeLock,
    awbLock = p.awbLock,
    manualFocus = p.manualFocus,
    focusDistance = p.focusDistance.coerceIn(0f, 1f),
    stabilization = p.stabilization,
    orientation = p.orientation,
    backgroundMode = p.backgroundMode,
    h264BitrateMbps = p.h264BitrateMbps,
    authEnabled = p.authEnabled,
    authToken = p.authToken,
    usbOnlyMode = p.usbOnlyMode,
    language = p.language
)
