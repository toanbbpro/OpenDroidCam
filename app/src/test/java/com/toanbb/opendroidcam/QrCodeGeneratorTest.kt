package com.toanbb.opendroidcam

import com.toanbb.opendroidcam.util.QrCodeGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeGeneratorTest {
    @Test
    fun encodesValidStreamUrlMatrix() {
        val matrix = QrCodeGenerator.encodeMatrix("http://192.168.1.50:4747/", 64)
        assertNotNull(matrix)
        assertEquals(64, matrix!!.size)
        assertEquals(64, matrix[0].size)
        val hasDark = matrix.any { row -> row.any { it } }
        val hasLight = matrix.any { row -> row.any { !it } }
        assertTrue(hasDark && hasLight)
    }

    @Test
    fun rejectsBlankInput() {
        assertNull(QrCodeGenerator.encodeMatrix("   ", 64))
    }
}
