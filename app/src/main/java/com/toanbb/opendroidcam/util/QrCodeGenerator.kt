package com.toanbb.opendroidcam.util

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

object QrCodeGenerator {
    /**
     * Generates a pure black-on-white QR matrix (1-bit boolean array: true = dark module)
     * so both Android Bitmap rendering and JVM unit tests can verify it cleanly.
     */
    fun encodeMatrix(content: String, size: Int = 64): Array<BooleanArray>? {
        if (content.isBlank() || size <= 0) return null
        return try {
            val hints = mapOf(
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 1
            )
            val bitMatrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
            Array(bitMatrix.height) { y ->
                BooleanArray(bitMatrix.width) { x -> bitMatrix.get(x, y) }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun generateBitmap(content: String, sizePx: Int = 512): Bitmap? {
        val matrix = encodeMatrix(content, sizePx) ?: return null
        val h = matrix.size
        val w = matrix.firstOrNull()?.size ?: return null
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val row = matrix[y]
            val offset = y * w
            for (x in 0 until w) {
                pixels[offset + x] = if (row[x]) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }
}
