package com.toanbb.opendroidcam

import com.toanbb.opendroidcam.util.AuthRateLimiter
import com.toanbb.opendroidcam.util.AuthUtils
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

    @Test
    fun isCrossSiteRequestBlocksCrossSiteAndMismatchedOrigin() {
        assertTrue(AuthUtils.isCrossSiteRequest("cross-site", null, "127.0.0.1:4747"))
        assertTrue(AuthUtils.isCrossSiteRequest(null, "https://evil.example", "127.0.0.1:4747"))
        assertTrue(AuthUtils.isCrossSiteRequest(null, "null", "127.0.0.1:4747"))

        assertFalse(AuthUtils.isCrossSiteRequest("same-origin", "http://127.0.0.1:4747", "127.0.0.1:4747"))
        assertFalse(AuthUtils.isCrossSiteRequest(null, "http://192.168.1.50:4747", "192.168.1.50:4747"))
        assertFalse(AuthUtils.isCrossSiteRequest(null, null, "127.0.0.1:4747"))
    }

    @Test
    fun rateLimiterLocksAfterMaxFailuresAndExpiresOrClears() {
        var now = 1_000L
        val limiter = AuthRateLimiter(maxFailures = 5, lockDurationMs = 60_000L, maxTrackedIps = 3) { now }

        repeat(4) {
            assertEquals(0L, limiter.recordFailure("10.0.0.1"))
        }
        assertTrue(limiter.recordFailure("10.0.0.1") > 0L)
        assertTrue(limiter.retryAfterSeconds("10.0.0.1") > 0L)

        // Advance past lockout window
        now += 61_000L
        assertEquals(0L, limiter.retryAfterSeconds("10.0.0.1"))

        // Success clears failures
        limiter.recordFailure("10.0.0.2")
        limiter.recordSuccess("10.0.0.2")
        assertEquals(0L, limiter.retryAfterSeconds("10.0.0.2"))

        // Bounded map size
        limiter.recordFailure("10.0.0.10")
        limiter.recordFailure("10.0.0.11")
        limiter.recordFailure("10.0.0.12")
        limiter.recordFailure("10.0.0.13")
        assertTrue(limiter.trackedCount() <= 3)
    }
}
