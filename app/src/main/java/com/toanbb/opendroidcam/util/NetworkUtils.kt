package com.toanbb.opendroidcam.util

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {
    fun getLocalIpAddress(): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val candidates = interfaces
                .filter { it.isUp && !it.isLoopback }
                .flatMap { iface ->
                    iface.inetAddresses.toList()
                        .filterIsInstance<Inet4Address>()
                        .filter { !it.isLoopbackAddress && it.isSiteLocalAddress }
                        .map { iface.name to (it.hostAddress ?: "") }
                }

            val wlan = candidates.firstOrNull { it.first.startsWith("wlan", ignoreCase = true) }
            (wlan ?: candidates.firstOrNull())?.second?.ifBlank { "127.0.0.1" } ?: "127.0.0.1"
        } catch (_: Exception) {
            "127.0.0.1"
        }
    }

    fun getBatteryPercent(context: Context): Int {
        val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return 100
        val level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else 100
    }

    fun getBatteryTemperatureC(context: Context): Float {
        val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return 0f
        val tenths = status.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        return if (tenths > 0) tenths / 10f else 0f
    }

    fun isThermalWarning(context: Context, batteryTempC: Float): Boolean {
        if (batteryTempC >= 43.0f) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null && pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
                return true
            }
        }
        return false
    }
}
