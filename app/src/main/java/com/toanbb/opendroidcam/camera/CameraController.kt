package com.toanbb.opendroidcam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.net.Uri
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.MeteringPointFactory
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.toanbb.opendroidcam.encoder.H264Encoder
import com.toanbb.opendroidcam.model.BackgroundMode
import com.toanbb.opendroidcam.model.CameraLensInfo
import com.toanbb.opendroidcam.model.LensRole
import com.toanbb.opendroidcam.model.StreamOrientation
import com.toanbb.opendroidcam.model.StreamState
import com.toanbb.opendroidcam.model.VideoResolution
import com.toanbb.opendroidcam.util.QrCodeScanner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class CameraCapabilities(
    val hasFlash: Boolean,
    val minZoom: Float,
    val maxZoom: Float,
    val minExposure: Int,
    val maxExposure: Int,
    val supportsManualFocus: Boolean,
    val supportsStabilization: Boolean
)

class CameraController(private val context: Context) {

    internal data class RawCameraCandidate(
        val cameraId: String,
        val isFront: Boolean,
        val focalLength: Float?,
        val sensorWidthMm: Float?,
        val sensorHeightMm: Float?
    )

    companion object {
        private const val TAG = "CameraController"
        private const val FULL_FRAME_DIAGONAL_MM = 43.2666f
        private const val WIDE_MAX_EQUIV_MM = 20.0f
        private const val MAIN_MAX_EQUIV_MM = 38.0f
        private const val TARGET_MAIN_EQUIV_MM = 24.0f

        internal fun equivalent35mmFocalLength(
            focalMm: Float?,
            sensorWidthMm: Float?,
            sensorHeightMm: Float?
        ): Float? {
            if (focalMm == null || focalMm <= 0f) return null
            if (sensorWidthMm == null || sensorHeightMm == null ||
                sensorWidthMm <= 0f || sensorHeightMm <= 0f
            ) {
                return null
            }
            val diag = kotlin.math.hypot(sensorWidthMm.toDouble(), sensorHeightMm.toDouble()).toFloat()
            if (diag <= 0f) return null
            return focalMm * (FULL_FRAME_DIAGONAL_MM / diag)
        }

        internal fun classifyLenses(candidates: List<RawCameraCandidate>): List<CameraLensInfo> {
            val frontCandidate = candidates.firstOrNull { it.isFront && it.cameraId == "1" }
                ?: candidates.firstOrNull { it.isFront }
            val frontCam = frontCandidate?.let {
                CameraLensInfo(
                    cameraId = it.cameraId,
                    isFront = true,
                    label = "Front Camera",
                    focalLength = it.focalLength,
                    role = LensRole.FRONT
                )
            }

            val rearWithEquiv = candidates
                .filter { !it.isFront }
                .map { it to equivalent35mmFocalLength(it.focalLength, it.sensorWidthMm, it.sensorHeightMm) }

            val mainCandidates = rearWithEquiv.filter { (_, eq) ->
                eq != null && eq >= WIDE_MAX_EQUIV_MM && eq < MAIN_MAX_EQUIV_MM
            }
            val pickedMainPair = mainCandidates.firstOrNull { it.first.cameraId == "0" }
                ?: mainCandidates.minByOrNull { (_, eq) -> kotlin.math.abs((eq ?: TARGET_MAIN_EQUIV_MM) - TARGET_MAIN_EQUIV_MM) }
                ?: rearWithEquiv.firstOrNull { it.first.cameraId == "0" }
                ?: rearWithEquiv.firstOrNull { it.second == null }
                ?: rearWithEquiv.minByOrNull { (_, eq) -> kotlin.math.abs((eq ?: TARGET_MAIN_EQUIV_MM) - TARGET_MAIN_EQUIV_MM) }

            val mainCam = pickedMainPair?.first?.let {
                CameraLensInfo(
                    cameraId = it.cameraId,
                    isFront = false,
                    label = "Main Camera",
                    focalLength = it.focalLength,
                    role = LensRole.MAIN
                )
            }

            val mainEquiv = pickedMainPair?.second
            val remainingRear = rearWithEquiv.filter { (cand, _) ->
                cand.cameraId != mainCam?.cameraId
            }
            val pickedWidePair = remainingRear
                .filter { (_, eq) -> eq != null && eq < WIDE_MAX_EQUIV_MM }
                .minByOrNull { (_, eq) -> eq ?: Float.MAX_VALUE }
                ?: remainingRear
                    .filter { (cand, eq) ->
                        eq == null && mainEquiv == null &&
                            cand.focalLength != null && mainCam?.focalLength != null &&
                            cand.focalLength < mainCam.focalLength * 0.75f
                    }
                    .minByOrNull { (cand, _) -> cand.focalLength ?: Float.MAX_VALUE }

            val wideCam = pickedWidePair?.first?.let {
                CameraLensInfo(
                    cameraId = it.cameraId,
                    isFront = false,
                    label = "Wide-Angle Camera",
                    focalLength = it.focalLength,
                    role = LensRole.WIDE
                )
            }

            val lenses = listOfNotNull(mainCam, frontCam, wideCam).toMutableList()
            if (lenses.isEmpty()) {
                lenses.add(CameraLensInfo("0", isFront = false, label = "Main Camera", role = LensRole.MAIN))
            }
            return lenses
        }
    }

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var cameraProvider: ProcessCameraProvider? = null
    private var activeCamera: Camera? = null
    private var previewUseCase: Preview? = null
    private var surfaceProvider: Preview.SurfaceProvider? = null
    private var currentLifecycleOwner: LifecycleOwner? = null

    private var currentCameraId: String = "0"
    private var currentResolution: VideoResolution = VideoResolution.HD_720P
    private var currentOrientation: StreamOrientation = StreamOrientation.LANDSCAPE

    private var minFocusDistance: Float = 0f
    private var supportsManualFocus: Boolean = false
    private var supportsStabilization: Boolean = false
    private var availableFpsRanges: Array<Range<Int>> = emptyArray()

    @Volatile
    var targetFps: Int = 30

    @Volatile
    var jpegQuality: Int = 80

    @Volatile
    var mjpegClients: Int = 0

    @Volatile
    var h264Encoder: H264Encoder? = null

    @Volatile
    var backgroundMode: BackgroundMode = BackgroundMode.OFF

    @Volatile
    var mirrorHorizontal: Boolean = false

    @Volatile
    var mirrorVertical: Boolean = false

    @Volatile
    var brightness: Float = 0f

    @Volatile
    var contrast: Float = 1f

    @Volatile
    var privacyPaused: Boolean = false

    @Volatile
    var onQrScanned: ((String) -> Unit)? = null

    private val lastQrScanMs = AtomicLong(0L)

    private val backgroundProcessor = BackgroundProcessor(context)

    private val lastFrameTimestampNs = AtomicLong(0L)
    private val lastJpegTimestampMs = AtomicLong(0L)
    private val fpsCounter = AtomicInteger(0)
    private val fpsWindowStartMs = AtomicLong(System.currentTimeMillis())

    private var nv21Buffer: ByteArray = ByteArray(0)
    private var compositedNv21Buffer: ByteArray = ByteArray(0)
    private var transformScratchBuffer: ByteArray = ByteArray(0)
    private val jpegOutStream = ByteArrayOutputStream(128 * 1024)

    private var cachedPrivacySize: Pair<Int, Int>? = null
    private var cachedPrivacyBitmap: Bitmap? = null
    private var cachedPrivacyNv21: ByteArray? = null
    private var cachedPrivacyJpeg: ByteArray? = null

    private val _actualFps = MutableStateFlow(0)
    val actualFps: StateFlow<Int> = _actualFps.asStateFlow()

    private val _actualDimensions = MutableStateFlow(0 to 0)
    val actualDimensions: StateFlow<Pair<Int, Int>> = _actualDimensions.asStateFlow()

    private val _latestJpegFrame = MutableStateFlow<ByteArray?>(null)
    val latestJpegFrame: StateFlow<ByteArray?> = _latestJpegFrame.asStateFlow()

    private val _processedPreview = MutableStateFlow<Bitmap?>(null)
    val processedPreview: StateFlow<Bitmap?> = _processedPreview.asStateFlow()

    private var onCameraMetadataChanged: ((CameraCapabilities) -> Unit)? = null

    fun setMetadataListener(listener: (CameraCapabilities) -> Unit) {
        onCameraMetadataChanged = listener
    }

    fun discoverLenses(): List<CameraLensInfo> {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val candidates = mutableListOf<RawCameraCandidate>()

        try {
            for (id in manager.cameraIdList) {
                val chars = manager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: continue
                val isFront = facing == CameraCharacteristics.LENS_FACING_FRONT
                val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                val focal = focalLengths?.firstOrNull()
                val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                val equiv35 = equivalent35mmFocalLength(focal, sensorSize?.width, sensorSize?.height)
                Log.i(
                    TAG,
                    "Camera id=$id front=$isFront focal=${focal}mm sensor=${sensorSize?.width}x${sensorSize?.height}mm equiv35=${equiv35}mm"
                )
                candidates.add(
                    RawCameraCandidate(
                        cameraId = id,
                        isFront = isFront,
                        focalLength = focal,
                        sensorWidthMm = sensorSize?.width,
                        sensorHeightMm = sensorSize?.height
                    )
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to discover lenses", e)
        }

        val lenses = classifyLenses(candidates)
        Log.i(
            TAG,
            "Selected lenses: " + lenses.joinToString { "${it.role}(id=${it.cameraId},focal=${it.focalLength})" }
        )
        return lenses
    }

    fun startCamera(
        lifecycleOwner: LifecycleOwner,
        cameraId: String = currentCameraId,
        resolution: VideoResolution = currentResolution,
        orientation: StreamOrientation = currentOrientation
    ) {
        currentLifecycleOwner = lifecycleOwner
        currentCameraId = cameraId
        currentResolution = resolution
        currentOrientation = orientation

        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            try {
                cameraProvider = providerFuture.get()
                bindUseCases(lifecycleOwner)
            } catch (e: Exception) {
                Log.e(TAG, "CameraProvider init failed", e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun attachPreviewSurface(provider: Preview.SurfaceProvider?) {
        surfaceProvider = provider
        previewUseCase?.setSurfaceProvider(provider)
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindUseCases(lifecycleOwner: LifecycleOwner) {
        val provider = cameraProvider ?: return
        provider.unbindAll()

        val selector = CameraSelector.Builder()
            .addCameraFilter { cameraInfos ->
                val matched = cameraInfos.filter { info ->
                    Camera2CameraInfo.from(info).cameraId == currentCameraId
                }
                matched.ifEmpty { cameraInfos.take(1) }
            }
            .build()

        val isPortrait = when (currentOrientation) {
            StreamOrientation.PORTRAIT -> true
            StreamOrientation.LANDSCAPE -> false
            StreamOrientation.AUTO ->
                context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        }

        val targetSize = if (isPortrait) {
            Size(currentResolution.height, currentResolution.width)
        } else {
            Size(currentResolution.width, currentResolution.height)
        }

        val targetRotation = if (isPortrait) {
            Surface.ROTATION_0
        } else {
            Surface.ROTATION_90
        }

        val resolutionSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(
                    targetSize,
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        val preview = Preview.Builder()
            .setResolutionSelector(resolutionSelector)
            .setTargetRotation(targetRotation)
            .build()
            .also {
                it.setSurfaceProvider(surfaceProvider)
            }
        previewUseCase = preview

        val imageAnalysis = ImageAnalysis.Builder()
            .setResolutionSelector(resolutionSelector)
            .setTargetRotation(targetRotation)
            .setOutputImageRotationEnabled(true)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build()

        imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
            processFrame(imageProxy)
        }

        try {
            val camera = provider.bindToLifecycle(
                lifecycleOwner,
                selector,
                preview,
                imageAnalysis
            )
            activeCamera = camera

            val cam2Info = Camera2CameraInfo.from(camera.cameraInfo)
            minFocusDistance = cam2Info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            supportsManualFocus = minFocusDistance > 0f

            val stabModes = cam2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            supportsStabilization = stabModes?.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true

            availableFpsRanges = cam2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: emptyArray()

            val zoomState = camera.cameraInfo.zoomState.value
            val exposureRange = camera.cameraInfo.exposureState.exposureCompensationRange

            onCameraMetadataChanged?.invoke(
                CameraCapabilities(
                    hasFlash = camera.cameraInfo.hasFlashUnit(),
                    minZoom = zoomState?.minZoomRatio ?: 1.0f,
                    maxZoom = zoomState?.maxZoomRatio ?: 4.0f,
                    minExposure = exposureRange.lower,
                    maxExposure = exposureRange.upper,
                    supportsManualFocus = supportsManualFocus,
                    supportsStabilization = supportsStabilization
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to bind camera use cases", e)
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun applyParams(state: StreamState) {
        val camera = activeCamera ?: return
        val zoomRange = camera.cameraInfo.zoomState.value
        val minZ = zoomRange?.minZoomRatio ?: 1.0f
        val maxZ = zoomRange?.maxZoomRatio ?: 4.0f
        camera.cameraControl.setZoomRatio(state.zoomRatio.coerceIn(minZ, maxZ))

        val expRange = camera.cameraInfo.exposureState.exposureCompensationRange
        camera.cameraControl.setExposureCompensationIndex(
            state.exposureIndex.coerceIn(expRange.lower, expRange.upper)
        )

        if (camera.cameraInfo.hasFlashUnit()) {
            camera.cameraControl.enableTorch(state.torchEnabled)
        }

        val builder = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, state.whiteBalance.awbMode)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, state.awbLock)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, state.aeLock)

        if (state.manualFocus && supportsManualFocus && minFocusDistance > 0f) {
            builder.setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CameraMetadata.CONTROL_AF_MODE_OFF
            )
            builder.setCaptureRequestOption(
                CaptureRequest.LENS_FOCUS_DISTANCE,
                state.focusDistance.coerceIn(0f, 1f) * minFocusDistance
            )
        } else {
            builder.setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            )
        }

        if (supportsStabilization) {
            builder.setCaptureRequestOption(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                if (state.stabilization) {
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
                } else {
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                }
            )
        }

        pickBestFpsRange(state.targetFps)?.let { range ->
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
        }

        Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(builder.build())
    }

    private fun pickBestFpsRange(targetFps: Int): Range<Int>? {
        if (availableFpsRanges.isEmpty()) return null
        val exactUpper = availableFpsRanges.filter { it.upper == targetFps }
        if (exactUpper.isNotEmpty()) {
            return exactUpper.firstOrNull { it.lower == it.upper }
                ?: exactUpper.maxByOrNull { it.lower }
        }
        return availableFpsRanges.minByOrNull { abs(it.upper - targetFps) }
    }

    private fun processFrame(imageProxy: ImageProxy) {
        try {
            val nowNs = System.nanoTime()
            val minIntervalNs = 1_000_000_000L / targetFps.coerceIn(1, 60)
            if (nowNs - lastFrameTimestampNs.get() < minIntervalNs) {
                return
            }
            lastFrameTimestampNs.set(nowNs)

            val w = imageProxy.width
            val h = imageProxy.height
            if (_actualDimensions.value.first != w || _actualDimensions.value.second != h) {
                _actualDimensions.value = w to h
            }

            val qrCallback = onQrScanned
            val nowMs = System.currentTimeMillis()
            if (qrCallback != null && nowMs - lastQrScanMs.get() >= 250L) {
                lastQrScanMs.set(nowMs)
                val nv21ForQr = yuv420888ToNv21(imageProxy)
                val decoded = QrCodeScanner.decodeNv21(nv21ForQr, w, h)
                if (!decoded.isNullOrBlank()) {
                    qrCallback(decoded)
                }
            }

            val bgMode = backgroundMode
            val needJpeg = mjpegClients > 0 || (nowMs - lastJpegTimestampMs.get() >= 1000L)

            if (privacyPaused) {
                emitPrivacyFrame(w, h, imageProxy.imageInfo.timestamp, needJpeg, nowMs)
                updateFps()
                return
            }

            val needsTransform = mirrorHorizontal ||
                mirrorVertical ||
                kotlin.math.abs(brightness) > 0.01f ||
                kotlin.math.abs(contrast - 1.0f) > 0.01f

            if (bgMode == BackgroundMode.OFF) {
                if (_processedPreview.value != null) {
                    _processedPreview.value = null
                }
                if (!needsTransform) {
                    h264Encoder?.encode(imageProxy)
                    if (needJpeg) {
                        val jpeg = yuvToJpeg(imageProxy, jpegQuality)
                        if (jpeg != null) {
                            _latestJpegFrame.value = jpeg
                            lastJpegTimestampMs.set(nowMs)
                        }
                    }
                } else {
                    val nv21 = yuv420888ToNv21(imageProxy)
                    applyTransforms(nv21, w, h)
                    h264Encoder?.encodeNv21(nv21, w, h, imageProxy.imageInfo.timestamp)
                    if (needJpeg) {
                        val yuvImage = YuvImage(nv21, ImageFormat.NV21, w, h, null)
                        jpegOutStream.reset()
                        yuvImage.compressToJpeg(Rect(0, 0, w, h), jpegQuality.coerceIn(20, 100), jpegOutStream)
                        _latestJpegFrame.value = jpegOutStream.toByteArray()
                        lastJpegTimestampMs.set(nowMs)
                    }
                }
            } else {
                val nv21 = yuv420888ToNv21(imageProxy)
                if (needsTransform) {
                    applyTransforms(nv21, w, h)
                }
                val processed = backgroundProcessor.process(nv21, w, h, bgMode)
                if (processed != null) {
                    val previewCopy = processed.bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    _processedPreview.value = previewCopy

                    val enc = h264Encoder
                    if (enc != null) {
                        val needed = w * h * 3 / 2
                        if (compositedNv21Buffer.size != needed) {
                            compositedNv21Buffer = ByteArray(needed)
                        }
                        BackgroundCompositor.argbToNv21(processed.pixels, w, h, compositedNv21Buffer)
                        enc.encodeNv21(compositedNv21Buffer, w, h, imageProxy.imageInfo.timestamp)
                    }

                    if (needJpeg) {
                        jpegOutStream.reset()
                        processed.bitmap.compress(
                            Bitmap.CompressFormat.JPEG,
                            jpegQuality.coerceIn(20, 100),
                            jpegOutStream
                        )
                        _latestJpegFrame.value = jpegOutStream.toByteArray()
                        lastJpegTimestampMs.set(nowMs)
                    }
                } else {
                    h264Encoder?.encode(imageProxy)
                    if (needJpeg) {
                        val jpeg = yuvToJpeg(imageProxy, jpegQuality)
                        if (jpeg != null) {
                            _latestJpegFrame.value = jpeg
                            lastJpegTimestampMs.set(nowMs)
                        }
                    }
                }
            }
            updateFps()
        } catch (e: Exception) {
            Log.w(TAG, "Frame processing error", e)
        } finally {
            imageProxy.close()
        }
    }

    private fun applyTransforms(nv21: ByteArray, w: Int, h: Int) {
        val needed = w * h * 3 / 2
        if (transformScratchBuffer.size < needed) {
            transformScratchBuffer = ByteArray(needed)
        }
        FrameTransforms.applyNv21Transforms(
            nv21 = nv21,
            width = w,
            height = h,
            mirrorHorizontal = mirrorHorizontal,
            mirrorVertical = mirrorVertical,
            brightness = brightness,
            contrast = contrast,
            scratch = transformScratchBuffer
        )
    }

    private fun emitPrivacyFrame(
        w: Int,
        h: Int,
        timestampNs: Long,
        needJpeg: Boolean,
        nowMs: Long
    ) {
        if (cachedPrivacySize != (w to h) || cachedPrivacyBitmap == null) {
            val bmp = FrameTransforms.renderPrivacySlate(w, h, "Camera Paused", "Privacy Mode Active")
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val nv21 = ByteArray(w * h * 3 / 2)
            BackgroundCompositor.argbToNv21(pixels, w, h, nv21)
            val jpegOut = ByteArrayOutputStream(64 * 1024)
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, jpegOut)

            cachedPrivacySize = w to h
            cachedPrivacyBitmap = bmp
            cachedPrivacyNv21 = nv21
            cachedPrivacyJpeg = jpegOut.toByteArray()
        }

        val bmp = cachedPrivacyBitmap ?: return
        if (_processedPreview.value == null) {
            _processedPreview.value = bmp.copy(Bitmap.Config.ARGB_8888, false)
        }
        cachedPrivacyNv21?.let { nv21 ->
            h264Encoder?.encodeNv21(nv21, w, h, timestampNs)
        }
        if (needJpeg) {
            cachedPrivacyJpeg?.let {
                _latestJpegFrame.value = it
                lastJpegTimestampMs.set(nowMs)
            }
        }
    }

    private fun updateFps() {
        val count = fpsCounter.incrementAndGet()
        val nowMs = System.currentTimeMillis()
        val elapsed = nowMs - fpsWindowStartMs.get()
        if (elapsed >= 1000L) {
            _actualFps.value = ((count * 1000L) / elapsed).toInt()
            fpsCounter.set(0)
            fpsWindowStartMs.set(nowMs)
        }
    }

    private fun yuvToJpeg(image: ImageProxy, quality: Int): ByteArray? {
        val nv21 = yuv420888ToNv21(image)
        val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        jpegOutStream.reset()
        yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), quality.coerceIn(20, 100), jpegOutStream)
        return jpegOutStream.toByteArray()
    }

    private fun yuv420888ToNv21(image: ImageProxy): ByteArray {
        val width = image.width
        val height = image.height
        val ySize = width * height
        val uvSize = width * height / 4
        val neededSize = ySize + uvSize * 2
        if (nv21Buffer.size != neededSize) {
            nv21Buffer = ByteArray(neededSize)
        }
        val nv21 = nv21Buffer

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuffer = yPlane.buffer.duplicate()
        val uBuffer = uPlane.buffer.duplicate()
        val vBuffer = vPlane.buffer.duplicate()

        var pos = 0
        val yRowStride = yPlane.rowStride
        if (yRowStride == width) {
            yBuffer.get(nv21, 0, ySize)
            pos = ySize
        } else {
            for (row in 0 until height) {
                yBuffer.position(row * yRowStride)
                yBuffer.get(nv21, pos, width)
                pos += width
            }
        }

        val chromaHeight = height / 2
        val chromaWidth = width / 2
        val vRowStride = vPlane.rowStride
        val uRowStride = uPlane.rowStride
        val vPixelStride = vPlane.pixelStride
        val uPixelStride = uPlane.pixelStride

        for (row in 0 until chromaHeight) {
            for (col in 0 until chromaWidth) {
                val vIndex = row * vRowStride + col * vPixelStride
                val uIndex = row * uRowStride + col * uPixelStride
                nv21[pos++] = vBuffer.get(vIndex)
                nv21[pos++] = uBuffer.get(uIndex)
            }
        }
        return nv21
    }

    fun setZoom(ratio: Float) {
        activeCamera?.cameraControl?.setZoomRatio(ratio)
    }

    fun setExposure(index: Int) {
        activeCamera?.cameraControl?.setExposureCompensationIndex(index)
    }

    fun setTorch(enabled: Boolean) {
        activeCamera?.cameraControl?.enableTorch(enabled)
    }

    fun focusAt(factory: MeteringPointFactory, x: Float, y: Float, isManualFocus: Boolean) {
        if (isManualFocus) return
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        activeCamera?.cameraControl?.startFocusAndMetering(action)
    }

    fun switchCamera(cameraId: String) {
        currentCameraId = cameraId
        currentLifecycleOwner?.let { bindUseCases(it) }
    }

    fun setResolution(resolution: VideoResolution) {
        currentResolution = resolution
        currentLifecycleOwner?.let { bindUseCases(it) }
    }

    fun setOrientation(orientation: StreamOrientation) {
        currentOrientation = orientation
        currentLifecycleOwner?.let { bindUseCases(it) }
    }

    fun rebind(cameraId: String, resolution: VideoResolution, orientation: StreamOrientation) {
        currentCameraId = cameraId
        currentResolution = resolution
        currentOrientation = orientation
        currentLifecycleOwner?.let { bindUseCases(it) }
    }

    fun hasCustomBackground(): Boolean = backgroundProcessor.hasCustomBackground()

    fun saveCustomBackground(bytes: ByteArray): Boolean = backgroundProcessor.saveCustomBackground(bytes)

    fun saveCustomBackgroundFromUri(uri: Uri): Boolean = backgroundProcessor.saveCustomBackgroundFromUri(uri)

    fun stopCamera() {
        cameraProvider?.unbindAll()
        activeCamera = null
    }

    fun shutdown() {
        stopCamera()
        backgroundProcessor.close()
        cameraExecutor.shutdown()
    }
}
