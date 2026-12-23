package com.toanbb.opendroidcam

import com.toanbb.opendroidcam.camera.FrameTransforms
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameTransformsTest {

    @Test
    fun mirrorsHorizontalAndVerticalOnNv21() {
        // 4x2 NV21: Y = 8 bytes, VU = 4 bytes (2 pairs)
        val nv21 = byteArrayOf(
            1, 2, 3, 4,
            5, 6, 7, 8,
            10, 20, 30, 40
        )
        FrameTransforms.applyNv21Transforms(
            nv21 = nv21,
            width = 4,
            height = 2,
            mirrorHorizontal = true,
            mirrorVertical = true,
            brightness = 0f,
            contrast = 1f
        )
        assertArrayEquals(
            byteArrayOf(
                8, 7, 6, 5,
                4, 3, 2, 1,
                30, 40, 10, 20
            ),
            nv21
        )
    }

    @Test
    fun buildsClampedBrightnessContrastLut() {
        val lut = FrameTransforms.buildLuminanceLut(brightness = 0.25f, contrast = 1.5f)
        assertEquals(0, lut[0].toInt() and 0xFF)
        assertEquals(192, lut[128].toInt() and 0xFF)
        assertEquals(255, lut[255].toInt() and 0xFF)
    }
}
