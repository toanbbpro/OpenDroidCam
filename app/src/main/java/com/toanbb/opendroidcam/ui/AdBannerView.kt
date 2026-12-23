package com.toanbb.opendroidcam.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.toanbb.opendroidcam.BuildConfig

private const val ADMOB_TEST_PUBLISHER_PREFIX = "ca-app-pub-3940256099942544/"

internal fun isTestOrEmptyAdUnit(unitId: String): Boolean {
    val trimmed = unitId.trim()
    return trimmed.isEmpty() || trimmed.startsWith(ADMOB_TEST_PUBLISHER_PREFIX)
}

@Composable
fun FloatingAdBanner(modifier: Modifier = Modifier) {
    if (isTestOrEmptyAdUnit(BuildConfig.ADMOB_BANNER_UNIT_ID)) {
        return
    }

    val context = LocalContext.current
    val adView = remember(context) {
        runCatching {
            AdView(context).apply {
                setAdSize(AdSize.BANNER)
                adUnitId = BuildConfig.ADMOB_BANNER_UNIT_ID
                loadAd(AdRequest.Builder().build())
            }
        }.getOrNull()
    }

    DisposableEffect(adView) {
        onDispose {
            runCatching { adView?.destroy() }
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF0F172A).copy(alpha = 0.88f),
        border = BorderStroke(1.dp, Color(0xFF334155).copy(alpha = 0.7f)),
        shadowElevation = 6.dp,
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
        ) {
            Text(
                text = "AD",
                color = Color(0xFF64748B),
                fontSize = 10.sp
            )
            if (adView != null) {
                AndroidView(
                    factory = { adView }
                )
            }
        }
    }
}
