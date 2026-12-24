package com.toanbb.opendroidcam.util

import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

data class QrConnectTarget(
    val host: String,
    val port: Int
)

object QrCodeScanner {
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true
            )
        )
    }

    fun decodeNv21(nv21: ByteArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || nv21.size < width * height) return null
        return try {
            val source = PlanarYUVLuminanceSource(
                nv21,
                width,
                height,
                0,
                0,
                width,
                height,
                false
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            reader.decodeWithState(bitmap).text
        } catch (_: Exception) {
            null
        } finally {
            reader.reset()
        }
    }

    fun parseConnectUri(raw: String): QrConnectTarget? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("opendroidcam://", ignoreCase = true)) return null
        return try {
            val uri = Uri.parse(trimmed)
            val host = uri.getQueryParameter("host")?.trim().orEmpty()
            if (host.isBlank() || host.any { it.isWhitespace() || it in "@/?#\\" }) {
                return null
            }
            val port = (uri.getQueryParameter("port")?.toIntOrNull() ?: DiscoveryBroadcaster.BEACON_PORT)
                .coerceIn(1024, 65535)
            QrConnectTarget(host = host, port = port)
        } catch (_: Exception) {
            null
        }
    }
}
