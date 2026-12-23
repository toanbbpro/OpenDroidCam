package com.toanbb.opendroidcam.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.roundToInt

/**
 * Pure-byte NV21 image transforms (horizontal/vertical mirror, brightness/contrast LUT)
 * and Privacy/BRB slate generator for Pro Webcam mode.
 */
object FrameTransforms {

    fun buildLuminanceLut(brightness: Float, contrast: Float): ByteArray {
        val bOffset = brightness.coerceIn(-0.5f, 0.5f) * 255f
        val cScale = contrast.coerceIn(0.5f, 1.8f)
        val lut = ByteArray(256)
        for (i in 0 until 256) {
            val v = ((i - 128f) * cScale + 128f + bOffset).roundToInt().coerceIn(0, 255)
            lut[i] = v.toByte()
        }
        return lut
    }

    fun applyNv21Transforms(
        nv21: ByteArray,
        width: Int,
        height: Int,
        mirrorHorizontal: Boolean,
        mirrorVertical: Boolean,
        brightness: Float,
        contrast: Float,
        scratch: ByteArray? = null
    ) {
        val ySize = width * height
        val expected = ySize + ySize / 2
        if (nv21.size < expected || width <= 0 || height <= 0) return

        val adjustTone = kotlin.math.abs(brightness) > 0.01f || kotlin.math.abs(contrast - 1.0f) > 0.01f
        val lut = if (adjustTone) buildLuminanceLut(brightness, contrast) else null

        if (!mirrorHorizontal && !mirrorVertical) {
            if (lut != null) {
                for (i in 0 until ySize) {
                    nv21[i] = lut[nv21[i].toInt() and 0xFF]
                }
            }
            return
        }

        val work = if (scratch != null && scratch.size >= expected) scratch else ByteArray(expected)

        // Transform Y plane
        for (row in 0 until height) {
            val dstRow = if (mirrorVertical) height - 1 - row else row
            val srcBase = row * width
            val dstBase = dstRow * width
            if (mirrorHorizontal) {
                for (col in 0 until width) {
                    val raw = nv21[srcBase + col]
                    work[dstBase + (width - 1 - col)] = if (lut != null) lut[raw.toInt() and 0xFF] else raw
                }
            } else {
                for (col in 0 until width) {
                    val raw = nv21[srcBase + col]
                    work[dstBase + col] = if (lut != null) lut[raw.toInt() and 0xFF] else raw
                }
            }
        }

        // Transform interleaved VU plane (half resolution)
        val uvH = height / 2
        val uvW = width / 2
        for (row in 0 until uvH) {
            val dstRow = if (mirrorVertical) uvH - 1 - row else row
            val srcBase = ySize + row * width
            val dstBase = ySize + dstRow * width
            if (mirrorHorizontal) {
                for (col in 0 until uvW) {
                    val sIdx = srcBase + col * 2
                    val dIdx = dstBase + (uvW - 1 - col) * 2
                    work[dIdx] = nv21[sIdx]
                    work[dIdx + 1] = nv21[sIdx + 1]
                }
            } else {
                System.arraycopy(nv21, srcBase, work, dstBase, width)
            }
        }

        System.arraycopy(work, 0, nv21, 0, expected)
    }

    fun renderPrivacySlate(width: Int, height: Int, title: String, subtitle: String): Bitmap {
        val w = width.coerceAtLeast(320)
        val h = height.coerceAtLeast(240)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(11, 17, 32))

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (h * 0.008f).coerceAtLeast(2f)
            color = Color.rgb(51, 65, 85)
        }
        val pad = h * 0.06f
        canvas.drawRoundRect(pad, pad, w - pad, h - pad, 24f, 24f, borderPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(248, 250, 252)
            textSize = (h * 0.075f).coerceIn(22f, 72f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(148, 163, 184)
            textSize = (h * 0.038f).coerceIn(14f, 36f)
            textAlign = Paint.Align.CENTER
        }
        val cx = w / 2f
        val cy = h / 2f
        canvas.drawText(title, cx, cy - h * 0.02f, titlePaint)
        canvas.drawText(subtitle, cx, cy + h * 0.055f, subPaint)
        return bmp
    }
}
