package com.toanbb.opendroidcam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.toanbb.opendroidcam.model.BackgroundMode
import java.io.File
import java.util.concurrent.TimeUnit

data class ProcessedFrame(
    val bitmap: Bitmap,
    val pixels: IntArray,
    val width: Int,
    val height: Int
)

class BackgroundProcessor(private val context: Context) {

    companion object {
        private const val TAG = "BackgroundProcessor"
        private const val CUSTOM_BG_FILENAME = "custom_bg.jpg"
        private const val GREEN_SCREEN_COLOR = 0xFF00B140.toInt()
    }

    private val segmenter: Segmenter by lazy {
        val options = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
            .enableRawSizeMask()
            .build()
        Segmentation.getClient(options)
    }

    private val customBgFile: File
        get() = File(context.filesDir, CUSTOM_BG_FILENAME)

    private var srcPixels = IntArray(0)
    private var bgPixels = IntArray(0)
    private var outPixels = IntArray(0)
    private var outBitmap: Bitmap? = null
    private var segInputBitmap: Bitmap? = null
    private var lastMaskArray: FloatArray? = null
    private var lastMaskW: Int = 0
    private var lastMaskH: Int = 0

    private var cachedSceneKey: Triple<BackgroundMode, Int, Int>? = null
    private var cachedScenePixels: IntArray? = null

    private var cachedCustomMtime: Long = -1L
    private var cachedCustomDims: Pair<Int, Int>? = null
    private var cachedCustomPixels: IntArray? = null

    fun hasCustomBackground(): Boolean = customBgFile.exists() && customBgFile.length() > 0L

    fun saveCustomBackground(bytes: ByteArray): Boolean {
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0 || srcW > 8192 || srcH > 8192) {
                Log.w(TAG, "Rejected invalid or oversized custom background: ${srcW}x${srcH}")
                return false
            }

            var sampleSize = 1
            while (srcW / sampleSize > 2048 || srcH / sampleSize > 2048) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return false
            customBgFile.outputStream().use { out ->
                decoded.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            decoded.recycle()
            cachedCustomMtime = -1L
            cachedCustomDims = null
            cachedCustomPixels = null
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save custom background", e)
            false
        }
    }

    fun saveCustomBackgroundFromUri(uri: Uri): Boolean {
        return try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return false
            saveCustomBackground(bytes)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read custom background URI", e)
            false
        }
    }

    fun process(nv21: ByteArray, width: Int, height: Int, mode: BackgroundMode): ProcessedFrame? {
        if (mode == BackgroundMode.OFF || width <= 0 || height <= 0) return null

        val pixelCount = width * height
        if (srcPixels.size != pixelCount) srcPixels = IntArray(pixelCount)
        if (bgPixels.size != pixelCount) bgPixels = IntArray(pixelCount)
        if (outPixels.size != pixelCount) outPixels = IntArray(pixelCount)

        BackgroundCompositor.nv21ToArgb(nv21, width, height, srcPixels)
        val srcBmp = ensureOutBitmap(width, height)
        srcBmp.setPixels(srcPixels, 0, width, 0, 0, width, height)

        val segW = 256.coerceAtMost(width)
        val segH = ((segW.toFloat() * height) / width).toInt().coerceIn(64, height)
        val segBmp = Bitmap.createScaledBitmap(srcBmp, segW, segH, false)
        segInputBitmap?.recycle()
        segInputBitmap = segBmp

        val mask = try {
            val inputImage = InputImage.fromBitmap(segBmp, 0)
            Tasks.await(segmenter.process(inputImage), 600, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            Log.w(TAG, "Segmentation skipped: ${e.message}")
            null
        }

        val maskW: Int
        val maskH: Int
        val maskArray: FloatArray
        if (mask != null) {
            maskW = mask.width
            maskH = mask.height
            val floatBuf = mask.buffer.asFloatBuffer()
            maskArray = FloatArray(maskW * maskH)
            floatBuf.rewind()
            floatBuf.get(maskArray)
            lastMaskArray = maskArray
            lastMaskW = maskW
            lastMaskH = maskH
        } else if (lastMaskArray != null && lastMaskW > 0 && lastMaskH > 0) {
            maskW = lastMaskW
            maskH = lastMaskH
            maskArray = lastMaskArray!!
        } else {
            return ProcessedFrame(srcBmp, srcPixels, width, height)
        }

        fillBackgroundPixels(mode, width, height)

        val scaleX = maskW.toFloat() / width.toFloat()
        val scaleY = maskH.toFloat() / height.toFloat()

        for (y in 0 until height) {
            val fy = (y * scaleY).coerceIn(0f, (maskH - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = (y0 + 1).coerceAtMost(maskH - 1)
            val dy = fy - y0
            val row0 = y0 * maskW
            val row1 = y1 * maskW
            val outRow = y * width

            for (x in 0 until width) {
                val fx = (x * scaleX).coerceIn(0f, (maskW - 1).toFloat())
                val x0 = fx.toInt()
                val x1 = (x0 + 1).coerceAtMost(maskW - 1)
                val dx = fx - x0

                val c00 = maskArray[row0 + x0]
                val c10 = maskArray[row0 + x1]
                val c01 = maskArray[row1 + x0]
                val c11 = maskArray[row1 + x1]
                val top = c00 + (c10 - c00) * dx
                val bot = c01 + (c11 - c01) * dx
                val confidence = top + (bot - top) * dy

                val alpha = BackgroundCompositor.featherAlpha(confidence)
                val idx = outRow + x
                outPixels[idx] = BackgroundCompositor.blendPixel(srcPixels[idx], bgPixels[idx], alpha)
            }
        }

        val bmp = ensureOutBitmap(width, height)
        bmp.setPixels(outPixels, 0, width, 0, 0, width, height)
        return ProcessedFrame(bmp, outPixels, width, height)
    }

    private fun ensureOutBitmap(width: Int, height: Int): Bitmap {
        val current = outBitmap
        if (current != null && !current.isRecycled && current.width == width && current.height == height) {
            return current
        }
        current?.recycle()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { outBitmap = it }
    }

    private fun fillBackgroundPixels(mode: BackgroundMode, width: Int, height: Int) {
        when (mode) {
            BackgroundMode.OFF -> System.arraycopy(srcPixels, 0, bgPixels, 0, width * height)
            BackgroundMode.GREEN_SCREEN -> bgPixels.fill(GREEN_SCREEN_COLOR)
            BackgroundMode.BLUR -> fillBlurredBackground(width, height)
            BackgroundMode.CUSTOM -> {
                val custom = getOrLoadCustomPixels(width, height)
                if (custom != null) {
                    System.arraycopy(custom, 0, bgPixels, 0, width * height)
                } else {
                    val studio = getOrBuildScenePixels(BackgroundMode.STUDIO, width, height)
                    System.arraycopy(studio, 0, bgPixels, 0, width * height)
                }
            }
            BackgroundMode.OFFICE, BackgroundMode.STUDIO, BackgroundMode.SUNSET -> {
                val scene = getOrBuildScenePixels(mode, width, height)
                System.arraycopy(scene, 0, bgPixels, 0, width * height)
            }
        }
    }

    private fun fillBlurredBackground(width: Int, height: Int) {
        val smallW = (width / 12).coerceAtLeast(16)
        val smallH = (height / 12).coerceAtLeast(16)
        val rawBmp = Bitmap.createBitmap(srcPixels, width, height, Bitmap.Config.ARGB_8888)
        val tinyBmp = Bitmap.createScaledBitmap(rawBmp, smallW, smallH, true)
        rawBmp.recycle()

        val smallCount = smallW * smallH
        val bufA = IntArray(smallCount)
        val bufB = IntArray(smallCount)
        tinyBmp.getPixels(bufA, 0, smallW, 0, 0, smallW, smallH)

        boxBlur3x3(bufA, bufB, smallW, smallH)
        boxBlur3x3(bufB, bufA, smallW, smallH)

        tinyBmp.setPixels(bufA, 0, smallW, 0, 0, smallW, smallH)
        val upscaled = Bitmap.createScaledBitmap(tinyBmp, width, height, true)
        tinyBmp.recycle()
        upscaled.getPixels(bgPixels, 0, width, 0, 0, width, height)
        upscaled.recycle()
    }

    private fun boxBlur3x3(src: IntArray, dst: IntArray, w: Int, h: Int) {
        for (y in 0 until h) {
            val y0 = (y - 1).coerceAtLeast(0)
            val y2 = (y + 1).coerceAtMost(h - 1)
            for (x in 0 until w) {
                val x0 = (x - 1).coerceAtLeast(0)
                val x2 = (x + 1).coerceAtMost(w - 1)
                var r = 0
                var g = 0
                var b = 0
                for (yy in y0..y2) {
                    val row = yy * w
                    for (xx in x0..x2) {
                        val px = src[row + xx]
                        r += (px ushr 16) and 0xFF
                        g += (px ushr 8) and 0xFF
                        b += px and 0xFF
                    }
                }
                dst[y * w + x] = (0xFF shl 24) or ((r / 9) shl 16) or ((g / 9) shl 8) or (b / 9)
            }
        }
    }

    private fun getOrBuildScenePixels(mode: BackgroundMode, width: Int, height: Int): IntArray {
        val key = Triple(mode, width, height)
        val cached = cachedScenePixels
        if (cachedSceneKey == key && cached != null && cached.size == width * height) {
            return cached
        }

        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val w = width.toFloat()
        val h = height.toFloat()

        when (mode) {
            BackgroundMode.OFFICE -> {
                val bgPaint = Paint().apply {
                    shader = LinearGradient(
                        0f, 0f, w, h,
                        intArrayOf(0xFF1E293B.toInt(), 0xFF334155.toInt(), 0xFF0F172A.toInt()),
                        floatArrayOf(0f, 0.55f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, w, h, bgPaint)

                // Soft window light & architectural panels
                val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x18FFFFFF }
                canvas.drawRect(w * 0.08f, h * 0.08f, w * 0.36f, h * 0.68f, panelPaint)
                canvas.drawRect(w * 0.40f, h * 0.08f, w * 0.68f, h * 0.68f, panelPaint)

                val warmBokeh = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.82f, h * 0.28f, w * 0.25f,
                        0x66FBBF24, 0x00FBBF24, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawCircle(w * 0.82f, h * 0.28f, w * 0.25f, warmBokeh)

                val deskPaint = Paint().apply { color = 0xFF1F1710.toInt() }
                canvas.drawRect(0f, h * 0.78f, w, h, deskPaint)
            }
            BackgroundMode.STUDIO -> {
                val bgPaint = Paint().apply {
                    shader = RadialGradient(
                        w * 0.5f, h * 0.42f, w * 0.75f,
                        intArrayOf(0xFF1D4ED8.toInt(), 0xFF0F172A.toInt(), 0xFF020617.toInt()),
                        floatArrayOf(0f, 0.55f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, w, h, bgPaint)

                val cyanGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.20f, h * 0.25f, w * 0.30f,
                        0x5538BDF8, 0x0038BDF8, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawCircle(w * 0.20f, h * 0.25f, w * 0.30f, cyanGlow)

                val magentaGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.85f, h * 0.72f, w * 0.32f,
                        0x55EC4899, 0x00EC4899, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawCircle(w * 0.85f, h * 0.72f, w * 0.32f, magentaGlow)
            }
            BackgroundMode.SUNSET -> {
                val bgPaint = Paint().apply {
                    shader = LinearGradient(
                        0f, 0f, 0f, h,
                        intArrayOf(0xFF3B0764.toInt(), 0xFF9D174D.toInt(), 0xFFF97316.toInt(), 0xFFFACC15.toInt()),
                        floatArrayOf(0f, 0.42f, 0.78f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, w, h, bgPaint)

                val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.72f, h * 0.46f, w * 0.24f,
                        0xCCFEF08A.toInt(), 0x00F97316, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawCircle(w * 0.72f, h * 0.46f, w * 0.24f, sunPaint)
            }
            else -> {
                canvas.drawColor(0xFF0F172A.toInt())
            }
        }

        val pixels = IntArray(width * height)
        bmp.getPixels(pixels, 0, width, 0, 0, width, height)
        bmp.recycle()
        cachedSceneKey = key
        cachedScenePixels = pixels
        return pixels
    }

    private fun getOrLoadCustomPixels(width: Int, height: Int): IntArray? {
        val file = customBgFile
        if (!file.exists() || file.length() == 0L) return null
        val mtime = file.lastModified()
        val dims = width to height
        if (cachedCustomMtime == mtime && cachedCustomDims == dims && cachedCustomPixels != null) {
            return cachedCustomPixels
        }

        val decoded = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        val srcRatio = decoded.width.toFloat() / decoded.height.toFloat()
        val dstRatio = width.toFloat() / height.toFloat()

        val cropW: Int
        val cropH: Int
        if (srcRatio > dstRatio) {
            cropH = decoded.height
            cropW = (cropH * dstRatio).toInt().coerceIn(1, decoded.width)
        } else {
            cropW = decoded.width
            cropH = (cropW / dstRatio).toInt().coerceIn(1, decoded.height)
        }
        val startX = ((decoded.width - cropW) / 2).coerceAtLeast(0)
        val startY = ((decoded.height - cropH) / 2).coerceAtLeast(0)

        val cropped = Bitmap.createBitmap(decoded, startX, startY, cropW, cropH)
        if (cropped !== decoded) decoded.recycle()
        val scaled = Bitmap.createScaledBitmap(cropped, width, height, true)
        if (scaled !== cropped) cropped.recycle()

        val pixels = IntArray(width * height)
        scaled.getPixels(pixels, 0, width, 0, 0, width, height)
        scaled.recycle()

        cachedCustomMtime = mtime
        cachedCustomDims = dims
        cachedCustomPixels = pixels
        return pixels
    }

    fun close() {
        try {
            segmenter.close()
        } catch (_: Exception) {
        }
        outBitmap?.recycle()
        outBitmap = null
        segInputBitmap?.recycle()
        segInputBitmap = null
        lastMaskArray = null
        cachedScenePixels = null
        cachedCustomPixels = null
    }
}
