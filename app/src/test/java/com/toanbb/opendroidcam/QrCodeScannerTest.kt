package com.toanbb.opendroidcam

import com.toanbb.opendroidcam.util.QrCodeGenerator
import com.toanbb.opendroidcam.util.QrCodeScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class QrCodeScannerTest {
    @Test
    fun decodesGeneratedQrFromYPlane() {
        val payload = "opendroidcam://connect?host=192.168.1.10&port=4748"
        val size = 128
        val matrix = QrCodeGenerator.encodeMatrix(payload, size)!!
        val yPlane = ByteArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                yPlane[y * size + x] = if (matrix[y][x]) 0 else 255.toByte()
            }
        }
        val decoded = QrCodeScanner.decodeNv21(yPlane, size, size)
        assertEquals(payload, decoded)
    }

    @Test
    fun rejectsNonOpenDroidCamUri() {
        assertNull(QrCodeScanner.parseConnectUri("https://example.com"))
    }
}
