package com.toanbb.opendroidcam.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFEA580C),
    onPrimary = Color(0xFFFFFFFF),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF082F49),
    tertiary = Color(0xFF22C55E),
    background = Color(0xFF07090E),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF0E1118),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF151A24),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF263044),
    error = Color(0xFFEF4444)
)

@Composable
fun OpenDroidCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColorScheme,
        content = content
    )
}
