package com.toanbb.opendroidcam

import com.toanbb.opendroidcam.camera.BackgroundCompositor
import com.toanbb.opendroidcam.model.BackgroundMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackgroundCompositorTest {

    @Test
    fun featherAlphaClampsAndRampsSmoothly() {
        assertEquals(0f, BackgroundCompositor.featherAlpha(0.0f), 0.0001f)
        assertEquals(0f, BackgroundCompositor.featherAlpha(0.35f), 0.0001f)
        assertEquals(0.5f, BackgroundCompositor.featherAlpha(0.525f), 0.001f)
        assertEquals(1f, BackgroundCompositor.featherAlpha(0.70f), 0.0001f)
        assertEquals(1f, BackgroundCompositor.featherAlpha(1.0f), 0.0001f)
    }

    @Test
    fun blendPixelMixesForegroundAndBackground() {
        val fg = 0xFFFFFFFF.toInt()
        val bg = 0xFF000000.toInt()
        assertEquals(fg, BackgroundCompositor.blendPixel(fg, bg, 1.0f))
        assertEquals(bg, BackgroundCompositor.blendPixel(fg, bg, 0.0f))

        val mid = BackgroundCompositor.blendPixel(fg, bg, 0.5f)
        val r = (mid ushr 16) and 0xFF
        val g = (mid ushr 8) and 0xFF
        val b = mid and 0xFF
        assertEquals(127, r)
        assertEquals(127, g)
        assertEquals(127, b)
    }

    @Test
    fun argbToNv21AndBackPreservesDimensionsAndLuma() {
        val w = 4
        val h = 4
        val argb = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        val nv21 = ByteArray(w * h * 3 / 2)
        BackgroundCompositor.argbToNv21(argb, w, h, nv21)

        val roundTrip = IntArray(w * h)
        BackgroundCompositor.nv21ToArgb(nv21, w, h, roundTrip)
        val px = roundTrip[0]
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        assert(r > 235 && g > 235 && b > 235)
    }

    @Test
    fun backgroundModeParsesKeysAndLabels() {
        assertEquals(BackgroundMode.OFF, BackgroundMode.fromKey("off"))
        assertEquals(BackgroundMode.BLUR, BackgroundMode.fromKey("Blur"))
        assertEquals(BackgroundMode.GREEN_SCREEN, BackgroundMode.fromKey("green"))
        assertEquals(BackgroundMode.OFFICE, BackgroundMode.fromKey("OFFICE"))
        assertEquals(BackgroundMode.STUDIO, BackgroundMode.fromKey("studio"))
        assertEquals(BackgroundMode.SUNSET, BackgroundMode.fromKey("sunset"))
        assertEquals(BackgroundMode.CUSTOM, BackgroundMode.fromKey("custom"))
        assertNull(BackgroundMode.fromKey("unknown"))
    }
}
