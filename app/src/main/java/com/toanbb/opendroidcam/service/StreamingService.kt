package com.toanbb.opendroidcam.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.camera.core.MeteringPointFactory
import androidx.camera.core.Preview
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.toanbb.opendroidcam.MainActivity
import com.toanbb.opendroidcam.R
import com.toanbb.opendroidcam.audio.AudioCaptureEngine
import com.toanbb.opendroidcam.camera.CameraController
import com.toanbb.opendroidcam.encoder.EncodedFrame
import com.toanbb.opendroidcam.encoder.H264Encoder
import com.toanbb.opendroidcam.model.AppLanguage
import com.toanbb.opendroidcam.model.BackgroundMode
import com.toanbb.opendroidcam.model.StreamOrientation
import com.toanbb.opendroidcam.model.StreamState
import com.toanbb.opendroidcam.model.VideoResolution
import com.toanbb.opendroidcam.model.WhiteBalance
import com.toanbb.opendroidcam.model.toPersisted
import com.toanbb.opendroidcam.model.withPersisted
import com.toanbb.opendroidcam.server.ServerControlCallback
import com.toanbb.opendroidcam.server.StreamHttpServer
import com.toanbb.opendroidcam.settings.SettingsStore
import com.toanbb.opendroidcam.ui.localizedContext
import com.toanbb.opendroidcam.util.AuthUtils
import com.toanbb.opendroidcam.util.DiscoveryBroadcaster
import com.toanbb.opendroidcam.util.HttpQuery
import com.toanbb.opendroidcam.util.NetworkUtils
import com.toanbb.opendroidcam.util.QrCodeScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class StreamingService : LifecycleService(), ServerControlCallback {

    companion object {
        const val ACTION_STOP = "com.toanbb.opendroidcam.ACTION_STOP"
        private const val CHANNEL_ID = "opendroidcam_stream"
        private const val NOTIFICATION_ID = 4747
    }

    inner class LocalBinder : Binder() {
        fun getService(): StreamingService = this@StreamingService
    }

    private val binder = LocalBinder()
    private lateinit var settingsStore: SettingsStore
    private lateinit var cameraController: CameraController
    private lateinit var audioEngine: AudioCaptureEngine
    private lateinit var httpServer: StreamHttpServer
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var h264Encoder: H264Encoder? = null
    private val h264Lock = Any()
    private val discoveryBroadcaster = DiscoveryBroadcaster { _state.value }

    private val _state = MutableStateFlow(StreamState())
    val state: StateFlow<StreamState> = _state.asStateFlow()

    val processedPreview: StateFlow<Bitmap?>
        get() = cameraController.processedPreview

    private val cachedDashboardHtml: String by lazy {
        try {
            assets.open("dashboard.html").bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            "<html><body><h2>OpenDroidCam Dashboard</h2><img src='/video'/></body></html>"
        }
    }

    private val cachedLogoPng: ByteArray? by lazy {
        try {
            assets.open("logo.png").use { it.readBytes() }
        } catch (_: Exception) {
            null
        }
    }

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        settingsStore = SettingsStore(this)

        cameraController = CameraController(this).apply {
            setMetadataListener { caps ->
                _state.update {
                    it.copy(
                        hasFlash = caps.hasFlash,
                        minZoom = caps.minZoom,
                        maxZoom = caps.maxZoom,
                        zoomRatio = it.zoomRatio.coerceIn(caps.minZoom, caps.maxZoom),
                        minExposure = caps.minExposure,
                        maxExposure = caps.maxExposure,
                        exposureIndex = it.exposureIndex.coerceIn(caps.minExposure, caps.maxExposure),
                        supportsManualFocus = caps.supportsManualFocus,
                        supportsStabilization = caps.supportsStabilization,
                        manualFocus = if (caps.supportsManualFocus) it.manualFocus else false,
                        stabilization = if (caps.supportsStabilization) it.stabilization else false,
                        torchEnabled = if (caps.hasFlash) it.torchEnabled else false
                    )
                }
                applyParams(_state.value)
            }
        }

        audioEngine = AudioCaptureEngine()

        httpServer = StreamHttpServer(
            latestFrameFlow = cameraController.latestJpegFrame,
            audioEngine = audioEngine,
            controlCallback = this,
            onClientCountChanged = { videoClients, audioClients ->
                cameraController.mjpegClients = videoClients
                _state.update {
                    it.copy(
                        activeVideoClients = videoClients,
                        activeAudioClients = audioClients
                    )
                }
                updateEffectiveFps()
            }
        )

        val lenses = cameraController.discoverLenses()
        val hasCustomBg = cameraController.hasCustomBackground()
        val saved = settingsStore.loadCurrent()
        val initialState = StreamState(
            availableCameras = lenses,
            selectedCameraId = lenses.firstOrNull()?.cameraId ?: "0",
            ipAddress = NetworkUtils.getLocalIpAddress(),
            batteryPercent = NetworkUtils.getBatteryPercent(this),
            hasCustomBackground = hasCustomBg,
            presetSlots = settingsStore.presetFlags()
        ).let { base ->
            if (saved != null) {
                val restored = base.withPersisted(saved)
                val validCam = if (lenses.any { it.cameraId == restored.selectedCameraId }) {
                    restored.selectedCameraId
                } else {
                    lenses.firstOrNull()?.cameraId ?: "0"
                }
                val validBg = if (restored.backgroundMode == BackgroundMode.CUSTOM && !hasCustomBg) {
                    BackgroundMode.OFF
                } else {
                    restored.backgroundMode
                }
                restored.copy(selectedCameraId = validCam, backgroundMode = validBg)
            } else {
                base
            }
        }

        _state.value = initialState
        cameraController.targetFps = initialState.targetFps
        cameraController.jpegQuality = initialState.jpegQuality
        cameraController.backgroundMode = initialState.backgroundMode

        lifecycleScope.launch {
            cameraController.actualFps.collect { fps ->
                _state.update { it.copy(actualFps = fps) }
            }
        }

        lifecycleScope.launch {
            cameraController.actualDimensions.collect { (w, h) ->
                _state.update { it.copy(actualWidth = w, actualHeight = h) }
            }
        }

        lifecycleScope.launch {
            _state
                .map { it.toPersisted() }
                .distinctUntilChanged()
                .debounce(500)
                .collect { persisted ->
                    settingsStore.saveCurrent(persisted)
                }
        }

        lifecycleScope.launch {
            while (isActive) {
                val tempC = NetworkUtils.getBatteryTemperatureC(this@StreamingService)
                val hot = NetworkUtils.isThermalWarning(this@StreamingService, tempC)
                _state.update {
                    it.copy(
                        ipAddress = NetworkUtils.getLocalIpAddress(),
                        batteryPercent = NetworkUtils.getBatteryPercent(this@StreamingService),
                        batteryTempC = tempC,
                        thermalWarning = hot
                    )
                }
                delay(5000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopStreaming()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    fun attachPreview(provider: Preview.SurfaceProvider?) {
        cameraController.attachPreviewSurface(provider)
    }

    fun initializePreviewIfPermitted() {
        val current = _state.value
        cameraController.startCamera(
            lifecycleOwner = this,
            cameraId = current.selectedCameraId,
            resolution = current.resolution,
            orientation = current.orientation
        )
    }

    fun startStreaming() {
        val current = _state.value
        if (current.isStreaming) return

        ContextCompat.startForegroundService(this, Intent(this, StreamingService::class.java))
        acquireWakeLock()
        acquireWifiLock()
        startForegroundNotification(if (current.usbOnlyMode) "127.0.0.1" else current.ipAddress, current.port)

        cameraController.targetFps = current.targetFps
        cameraController.jpegQuality = current.jpegQuality
        cameraController.mirrorHorizontal = current.mirrorHorizontal
        cameraController.mirrorVertical = current.mirrorVertical
        cameraController.brightness = current.brightness
        cameraController.contrast = current.contrast
        cameraController.privacyPaused = current.privacyPaused
        audioEngine.noiseSuppressionEnabled = current.noiseSuppression
        cameraController.startCamera(
            lifecycleOwner = this,
            cameraId = current.selectedCameraId,
            resolution = current.resolution,
            orientation = current.orientation
        )

        if (current.micEnabled && hasAudioPermission()) {
            audioEngine.start(lifecycleScope)
        }

        httpServer.start(lifecycleScope, current.port, current.usbOnlyMode)
        discoveryBroadcaster.start(lifecycleScope)
        _state.update { it.copy(isStreaming = true, errorMessage = null) }
        updateEffectiveFps()
    }

    fun stopStreaming() {
        discoveryBroadcaster.stop()
        httpServer.stop()
        releaseH264Encoder()
        audioEngine.stop()
        releaseWakeLock()
        releaseWifiLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        _state.update {
            it.copy(
                isStreaming = false,
                activeVideoClients = 0,
                activeH264Clients = 0,
                activeAudioClients = 0
            )
        }
        updateEffectiveFps()
    }

    fun toggleStreaming() {
        if (_state.value.isStreaming) stopStreaming() else startStreaming()
    }

    private fun runOnMainSync(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            runBlocking(Dispatchers.Main.immediate) {
                block()
            }
        }
    }

    override fun onControlCommand(cmd: String, params: Map<String, String>) {
        runOnMainSync {
            when (cmd.trim().lowercase()) {
                "switch_camera" -> switchCamera(params["id"])
                "torch" -> setTorch(HttpQuery.parseToggle(params["value"], _state.value.torchEnabled))
                "zoom" -> params["value"]?.toFloatOrNull()?.let { setZoom(it) }
                "exposure" -> params["value"]?.toIntOrNull()?.let { setExposure(it) }
                "resolution" -> params["value"]?.let { label ->
                    VideoResolution.fromLabel(label)?.let { setResolutionInternal(it) }
                }
                "fps" -> params["value"]?.toIntOrNull()?.let { setTargetFps(it) }
                "quality" -> params["value"]?.toIntOrNull()?.let { setJpegQuality(it) }
                "bitrate" -> params["value"]?.toIntOrNull()?.let { setH264BitrateMbps(it) }
                "mic" -> setMicEnabled(HttpQuery.parseToggle(params["value"], _state.value.micEnabled))
                "wb" -> params["value"]?.let { label ->
                    WhiteBalance.fromLabel(label)?.let { setWhiteBalance(it) }
                }
                "focus" -> {
                    val v = params["value"]?.trim()?.lowercase()
                    if (v == "auto") {
                        setManualFocus(false)
                    } else {
                        v?.toFloatOrNull()?.let { dist ->
                            setManualFocus(true)
                            setFocusDistance(dist)
                        }
                    }
                }
                "ae_lock" -> setAeLock(HttpQuery.parseToggle(params["value"], _state.value.aeLock))
                "awb_lock" -> setAwbLock(HttpQuery.parseToggle(params["value"], _state.value.awbLock))
                "stabilization" -> setStabilization(HttpQuery.parseToggle(params["value"], _state.value.stabilization))
                "orientation" -> params["value"]?.let { label ->
                    StreamOrientation.fromLabel(label)?.let { setOrientation(it) }
                }
                "bg" -> params["value"]?.let { key ->
                    BackgroundMode.fromKey(key)?.let { setBackgroundMode(it) }
                }
                "blackout" -> setBlackoutMode(HttpQuery.parseToggle(params["value"], _state.value.blackoutMode))
                "noise_suppression" -> setNoiseSuppression(HttpQuery.parseToggle(params["value"], _state.value.noiseSuppression))
                "mirror_h" -> setMirrorHorizontal(HttpQuery.parseToggle(params["value"], _state.value.mirrorHorizontal))
                "mirror_v" -> setMirrorVertical(HttpQuery.parseToggle(params["value"], _state.value.mirrorVertical))
                "brightness" -> params["value"]?.toFloatOrNull()?.let { setBrightness(it) }
                "contrast" -> params["value"]?.toFloatOrNull()?.let { setContrast(it) }
                "privacy" -> setPrivacyPaused(HttpQuery.parseToggle(params["value"], _state.value.privacyPaused))
                "preset_save" -> params["value"]?.toIntOrNull()?.let { savePreset(it) }
                "preset_load" -> params["value"]?.toIntOrNull()?.let { loadPreset(it) }
                "reset" -> resetToDefaults()
            }
        }
    }

    override fun onSetResolution(resolution: VideoResolution) {
        runOnMainSync {
            setResolutionInternal(resolution)
        }
    }

    override fun onH264ClientCountChanged(count: Int) {
        val safeCount = count.coerceAtLeast(0)
        _state.update { it.copy(activeH264Clients = safeCount) }
        updateEffectiveFps()
        synchronized(h264Lock) {
            if (safeCount > 0 && h264Encoder == null) {
                val s = _state.value
                val encoder = H264Encoder(
                    initialFps = s.targetFps,
                    bitrateBps = s.h264BitrateMbps * 1_000_000,
                    onError = { err -> _state.update { it.copy(errorMessage = err) } }
                )
                val w = if (s.actualWidth > 0) s.actualWidth else s.resolution.width
                val h = if (s.actualHeight > 0) s.actualHeight else s.resolution.height
                encoder.configure(w, h, s.targetFps, s.h264BitrateMbps * 1_000_000)
                h264Encoder = encoder
                cameraController.h264Encoder = encoder
            } else if (safeCount == 0 && h264Encoder != null) {
                releaseH264Encoder()
            }
        }
    }

    private fun releaseH264Encoder() {
        synchronized(h264Lock) {
            cameraController.h264Encoder = null
            h264Encoder?.release()
            h264Encoder = null
        }
    }

    private fun recreateH264EncoderIfActive() {
        synchronized(h264Lock) {
            if (h264Encoder != null) {
                releaseH264Encoder()
                val s = _state.value
                val encoder = H264Encoder(
                    initialFps = s.targetFps,
                    bitrateBps = s.h264BitrateMbps * 1_000_000,
                    onError = { err -> _state.update { it.copy(errorMessage = err) } }
                )
                val w = if (s.actualWidth > 0) s.actualWidth else s.resolution.width
                val h = if (s.actualHeight > 0) s.actualHeight else s.resolution.height
                encoder.configure(w, h, s.targetFps, s.h264BitrateMbps * 1_000_000)
                h264Encoder = encoder
                cameraController.h264Encoder = encoder
            }
        }
    }

    override fun h264Frames(): SharedFlow<EncodedFrame>? = h264Encoder?.frames

    override fun h264Config(): ByteArray? = h264Encoder?.configData

    override fun requestKeyFrame() {
        h264Encoder?.requestKeyFrame()
    }

    override fun dashboardHtml(): String = cachedDashboardHtml

    override fun logoPngBytes(): ByteArray? = cachedLogoPng

    override fun onUploadBackgroundImage(bytes: ByteArray): Boolean {
        val ok = cameraController.saveCustomBackground(bytes)
        if (ok) {
            runOnMainSync {
                cameraController.backgroundMode = BackgroundMode.CUSTOM
                _state.update {
                    it.copy(
                        hasCustomBackground = true,
                        backgroundMode = BackgroundMode.CUSTOM
                    )
                }
            }
        }
        return ok
    }

    fun setBackgroundMode(mode: BackgroundMode) {
        val effective = if (mode == BackgroundMode.CUSTOM && !cameraController.hasCustomBackground()) {
            BackgroundMode.STUDIO
        } else {
            mode
        }
        cameraController.backgroundMode = effective
        _state.update {
            it.copy(
                backgroundMode = effective,
                hasCustomBackground = cameraController.hasCustomBackground()
            )
        }
    }

    fun setCustomBackgroundFromUri(uri: Uri): Boolean {
        val ok = cameraController.saveCustomBackgroundFromUri(uri)
        if (ok) {
            cameraController.backgroundMode = BackgroundMode.CUSTOM
            _state.update {
                it.copy(
                    hasCustomBackground = true,
                    backgroundMode = BackgroundMode.CUSTOM
                )
            }
        }
        return ok
    }

    fun switchCamera(cameraId: String? = null) {
        val cameras = _state.value.availableCameras
        if (cameras.isEmpty()) return
        val nextId = if (cameraId != null && cameras.any { it.cameraId == cameraId }) {
            cameraId
        } else {
            val idx = cameras.indexOfFirst { it.cameraId == _state.value.selectedCameraId }
            cameras[(idx + 1) % cameras.size].cameraId
        }
        _state.update { it.copy(selectedCameraId = nextId, torchEnabled = false) }
        cameraController.switchCamera(nextId)
    }

    fun toggleTorch() = setTorch(!_state.value.torchEnabled)

    fun setTorch(enabled: Boolean) {
        if (!_state.value.hasFlash) return
        _state.update { it.copy(torchEnabled = enabled) }
        cameraController.setTorch(enabled)
    }

    fun setZoom(zoom: Float) {
        val s = _state.value
        val clamped = zoom.coerceIn(s.minZoom, s.maxZoom)
        _state.update { it.copy(zoomRatio = clamped) }
        cameraController.setZoom(clamped)
    }

    fun setExposure(index: Int) {
        val s = _state.value
        val clamped = index.coerceIn(s.minExposure, s.maxExposure)
        _state.update { it.copy(exposureIndex = clamped) }
        cameraController.setExposure(clamped)
    }

    private fun setResolutionInternal(resolution: VideoResolution) {
        _state.update { it.copy(resolution = resolution, errorMessage = null) }
        cameraController.setResolution(resolution)
    }

    fun setWhiteBalance(wb: WhiteBalance) {
        _state.update { it.copy(whiteBalance = wb) }
        cameraController.applyParams(_state.value)
    }

    fun setAeLock(locked: Boolean) {
        _state.update { it.copy(aeLock = locked) }
        cameraController.applyParams(_state.value)
    }

    fun setAwbLock(locked: Boolean) {
        _state.update { it.copy(awbLock = locked) }
        cameraController.applyParams(_state.value)
    }

    fun setManualFocus(manual: Boolean) {
        if (!_state.value.supportsManualFocus && manual) return
        _state.update { it.copy(manualFocus = manual) }
        cameraController.applyParams(_state.value)
    }

    fun setFocusDistance(distance: Float) {
        val clamped = distance.coerceIn(0f, 1f)
        _state.update { it.copy(focusDistance = clamped) }
        cameraController.applyParams(_state.value)
    }

    fun setStabilization(enabled: Boolean) {
        if (!_state.value.supportsStabilization && enabled) return
        _state.update { it.copy(stabilization = enabled) }
        cameraController.applyParams(_state.value)
    }

    fun setOrientation(orientation: StreamOrientation) {
        if (_state.value.orientation == orientation) return
        _state.update { it.copy(orientation = orientation) }
        cameraController.setOrientation(orientation)
    }

    fun setH264BitrateMbps(mbps: Int) {
        val clamped = mbps.coerceIn(1, 50)
        _state.update { it.copy(h264BitrateMbps = clamped) }
        recreateH264EncoderIfActive()
    }

    fun toggleMic() = setMicEnabled(!_state.value.micEnabled)

    fun setMicEnabled(enabled: Boolean) {
        _state.update { it.copy(micEnabled = enabled) }
        if (_state.value.isStreaming) {
            if (enabled && hasAudioPermission()) {
                audioEngine.start(lifecycleScope)
            } else {
                audioEngine.stop()
            }
        }
    }

    fun setTargetFps(fps: Int) {
        val clamped = fps.coerceIn(10, 60)
        cameraController.targetFps = clamped
        _state.update { it.copy(targetFps = clamped) }
        cameraController.applyParams(_state.value)
    }

    fun setJpegQuality(quality: Int) {
        val clamped = quality.coerceIn(30, 98)
        cameraController.jpegQuality = clamped
        _state.update { it.copy(jpegQuality = clamped) }
    }

    fun setPort(port: Int) {
        if (_state.value.isStreaming) return
        val clamped = port.coerceIn(1024, 65535)
        _state.update { it.copy(port = clamped) }
    }

    fun toggleBlackoutMode() = setBlackoutMode(!_state.value.blackoutMode)

    fun setBlackoutMode(enabled: Boolean) {
        _state.update { it.copy(blackoutMode = enabled) }
    }

    fun setNoiseSuppression(enabled: Boolean) {
        audioEngine.noiseSuppressionEnabled = enabled
        _state.update { it.copy(noiseSuppression = enabled) }
    }

    fun setMirrorHorizontal(enabled: Boolean) {
        cameraController.mirrorHorizontal = enabled
        _state.update { it.copy(mirrorHorizontal = enabled) }
    }

    fun setMirrorVertical(enabled: Boolean) {
        cameraController.mirrorVertical = enabled
        _state.update { it.copy(mirrorVertical = enabled) }
    }

    fun setBrightness(value: Float) {
        val clamped = value.coerceIn(-0.5f, 0.5f)
        cameraController.brightness = clamped
        _state.update { it.copy(brightness = clamped) }
    }

    fun setContrast(value: Float) {
        val clamped = value.coerceIn(0.5f, 1.8f)
        cameraController.contrast = clamped
        _state.update { it.copy(contrast = clamped) }
    }

    fun setPrivacyPaused(enabled: Boolean) {
        cameraController.privacyPaused = enabled
        _state.update { it.copy(privacyPaused = enabled) }
    }

    fun setIdlePowerSave(enabled: Boolean) {
        _state.update { it.copy(idlePowerSave = enabled) }
        updateEffectiveFps()
    }

    fun markOnboardingSeen(seen: Boolean = true) {
        _state.update { it.copy(onboardingSeen = seen) }
    }

    fun setQrScanListener(listener: ((String) -> Unit)?) {
        cameraController.onQrScanned = listener
    }

    fun connectFromPcQr(rawQr: String): String? {
        val target = QrCodeScanner.parseConnectUri(rawQr) ?: return null
        if (!_state.value.isStreaming) {
            startStreaming()
        }
        lifecycleScope.launch(Dispatchers.IO) {
            repeat(3) {
                discoveryBroadcaster.sendDirectBeacon(target.host, target.port)
                delay(150)
            }
        }
        return target.host
    }

    private fun updateEffectiveFps() {
        val s = _state.value
        val idle = s.isStreaming && s.idlePowerSave && s.activeVideoClients == 0 && s.activeH264Clients == 0
        cameraController.targetFps = if (idle) 5 else s.targetFps
    }

    fun setKeepScreenOn(enabled: Boolean) {
        _state.update { it.copy(keepScreenOn = enabled) }
    }

    fun setAuthEnabled(enabled: Boolean) {
        _state.update { cur ->
            val token = if (enabled && cur.authToken.isBlank()) {
                AuthUtils.generatePin()
            } else {
                cur.authToken
            }
            cur.copy(authEnabled = enabled, authToken = token)
        }
    }

    fun setAuthToken(token: String) {
        _state.update { it.copy(authToken = token.take(64)) }
    }

    fun regeneratePin() {
        _state.update { it.copy(authToken = AuthUtils.generatePin()) }
    }

    fun setUsbOnlyMode(enabled: Boolean) {
        val prev = _state.value
        if (prev.usbOnlyMode == enabled) return
        _state.update { it.copy(usbOnlyMode = enabled) }
        if (prev.isStreaming) {
            httpServer.stop()
            httpServer.start(lifecycleScope, prev.port, enabled)
            startForegroundNotification(if (enabled) "127.0.0.1" else prev.ipAddress, prev.port)
        }
    }

    fun setLanguage(lang: AppLanguage) {
        _state.update { it.copy(language = lang) }
        if (_state.value.isStreaming) {
            val s = _state.value
            startForegroundNotification(if (s.usbOnlyMode) "127.0.0.1" else s.ipAddress, s.port)
        }
    }

    fun savePreset(slot: Int) {
        if (slot !in 1..3) return
        settingsStore.savePreset(slot, _state.value.toPersisted())
        _state.update { it.copy(presetSlots = settingsStore.presetFlags()) }
    }

    fun loadPreset(slot: Int) {
        val preset = settingsStore.loadPreset(slot) ?: return
        val old = _state.value
        val validCam = if (old.availableCameras.any { it.cameraId == preset.cameraId }) {
            preset.cameraId
        } else {
            old.selectedCameraId
        }
        val next = old.withPersisted(preset.copy(cameraId = validCam)).copy(
            authEnabled = old.authEnabled,
            authToken = old.authToken,
            usbOnlyMode = old.usbOnlyMode,
            language = old.language
        )
        _state.value = next
        cameraController.targetFps = next.targetFps
        cameraController.jpegQuality = next.jpegQuality
        cameraController.backgroundMode = next.backgroundMode

        if (old.selectedCameraId != next.selectedCameraId ||
            old.resolution != next.resolution ||
            old.orientation != next.orientation
        ) {
            cameraController.rebind(next.selectedCameraId, next.resolution, next.orientation)
        } else {
            cameraController.applyParams(next)
        }
        if (old.h264BitrateMbps != next.h264BitrateMbps) {
            recreateH264EncoderIfActive()
        }
        if (old.micEnabled != next.micEnabled && next.isStreaming) {
            if (next.micEnabled && hasAudioPermission()) audioEngine.start(lifecycleScope) else audioEngine.stop()
        }
    }

    fun resetToDefaults() {
        settingsStore.clearCurrent()
        val old = _state.value
        val defaultCam = old.availableCameras.firstOrNull()?.cameraId ?: "0"
        val resetState = StreamState(
            isStreaming = old.isStreaming,
            ipAddress = old.ipAddress,
            port = if (old.isStreaming) old.port else 4747,
            selectedCameraId = defaultCam,
            availableCameras = old.availableCameras,
            activeVideoClients = old.activeVideoClients,
            activeH264Clients = old.activeH264Clients,
            activeAudioClients = old.activeAudioClients,
            authEnabled = old.authEnabled,
            authToken = old.authToken,
            usbOnlyMode = old.usbOnlyMode,
            language = old.language,
            batteryPercent = old.batteryPercent,
            hasCustomBackground = cameraController.hasCustomBackground(),
            presetSlots = settingsStore.presetFlags()
        )
        _state.value = resetState
        cameraController.targetFps = resetState.targetFps
        cameraController.jpegQuality = resetState.jpegQuality
        cameraController.backgroundMode = resetState.backgroundMode
        cameraController.rebind(resetState.selectedCameraId, resetState.resolution, resetState.orientation)
        recreateH264EncoderIfActive()
    }

    fun focusAt(factory: MeteringPointFactory, x: Float, y: Float) {
        cameraController.focusAt(factory, x, y, _state.value.manualFocus)
    }

    override fun getState(): StreamState = _state.value

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun startForegroundNotification(ip: String, port: Int) {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, StreamingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val lCtx = localizedContext(_state.value.language)
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(lCtx.getString(R.string.notification_live_title))
            .setContentText(lCtx.getString(R.string.notification_live_text, ip, port))
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(android.R.drawable.ic_media_pause, lCtx.getString(R.string.action_stop), stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (hasAudioPermission()) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIFICATION_ID, notification, type)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenDroidCam::StreamWakeLock").apply {
            acquire(12 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wm.createWifiLock(mode, "OpenDroidCam::WifiLock").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWifiLock() {
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    override fun onDestroy() {
        stopStreaming()
        cameraController.shutdown()
        super.onDestroy()
    }
}
