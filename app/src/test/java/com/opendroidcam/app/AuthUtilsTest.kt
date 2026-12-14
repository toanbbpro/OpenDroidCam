package com.opendroidcam.app

import com.opendroidcam.app.util.AuthUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthUtilsTest {

    @Test
    fun generatePinReturnsSixDigits() {
        val pin = AuthUtils.generatePin()
        assertEquals(6, pin.length)
        assertTrue(pin.all { it.isDigit() })
    }

    @Test
    fun constantTimeEqualsComparesStrings() {
        assertTrue(AuthUtils.constantTimeEquals("123456", "123456"))
        assertFalse(AuthUtils.constantTimeEquals("123456", "123457"))
        assertFalse(AuthUtils.constantTimeEquals("123456", "12345"))
    }

    @Test
    fun isAuthorizedSupportsHeadersQueryAndBasicAuth() {
        val pin = "482915"

        assertTrue(AuthUtils.isAuthorized("", null, null, null))
        assertTrue(AuthUtils.isAuthorized(pin, null, pin, null))
        assertTrue(AuthUtils.isAuthorized(pin, null, null, pin))
        assertTrue(AuthUtils.isAuthorized(pin, "Bearer $pin", null, null))

        // Base64("user:482915") = "dXNlcjo0ODI5MTU="
        assertTrue(AuthUtils.isAuthorized(pin, "Basic dXNlcjo0ODI5MTU=", null, null))
        // Base64(":482915") = "OjQ4MjkxNQ=="
        assertTrue(AuthUtils.isAuthorized(pin, "Basic OjQ4MjkxNQ==", null, null))

        assertFalse(AuthUtils.isAuthorized(pin, null, "000000", null))
        assertFalse(AuthUtils.isAuthorized(pin, "Basic dXNlcjowMDAwMDA=", null, null))
        assertFalse(AuthUtils.isAuthorized(pin, null, null, null))
    }
}
