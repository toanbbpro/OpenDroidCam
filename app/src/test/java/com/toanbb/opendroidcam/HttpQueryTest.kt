package com.toanbb.opendroidcam

import com.toanbb.opendroidcam.util.HttpQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpQueryTest {

    @Test
    fun parseQueryDecodesUrlAndIgnoresMalformedPairs() {
        val result = HttpQuery.parseQuery("cmd=wb&value=Cloudy%20Day&noequals&=empty&zoom=1.5")
        assertEquals("wb", result["cmd"])
        assertEquals("Cloudy Day", result["value"])
        assertEquals("1.5", result["zoom"])
        assertEquals(3, result.size)
    }

    @Test
    fun parseToggleHandlesExplicitAndFlipValues() {
        assertTrue(HttpQuery.parseToggle("on", false))
        assertTrue(HttpQuery.parseToggle("1", false))
        assertTrue(HttpQuery.parseToggle("TRUE", false))

        assertFalse(HttpQuery.parseToggle("off", true))
        assertFalse(HttpQuery.parseToggle("0", true))
        assertFalse(HttpQuery.parseToggle("False", true))

        assertTrue(HttpQuery.parseToggle(null, false))
        assertFalse(HttpQuery.parseToggle(null, true))
        assertTrue(HttpQuery.parseToggle("toggle", false))
    }

    @Test
    fun parseQuerySkipsMalformedPercentEncoding() {
        val result = HttpQuery.parseQuery("bad=%ZZ&good=ok")
        assertEquals("ok", result["good"])
        assertEquals(1, result.size)
    }
}
