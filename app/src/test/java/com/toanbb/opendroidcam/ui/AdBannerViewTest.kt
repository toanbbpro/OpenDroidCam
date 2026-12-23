package com.toanbb.opendroidcam.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBannerViewTest {
    @Test
    fun hidesTestAndEmptyAdUnitIds() {
        assertTrue(isTestOrEmptyAdUnit(""))
        assertTrue(isTestOrEmptyAdUnit("   "))
        assertTrue(isTestOrEmptyAdUnit("ca-app-pub-3940256099942544/6300978111"))
        assertTrue(isTestOrEmptyAdUnit("ca-app-pub-3940256099942544/9214589741"))
        assertFalse(isTestOrEmptyAdUnit("ca-app-pub-1234567890123456/9876543210"))
    }
}
