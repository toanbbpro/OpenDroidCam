package com.toanbb.opendroidcam.util

import android.os.Build
import com.toanbb.opendroidcam.model.StreamState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Periodically broadcasts a lightweight UDP JSON beacon on port 4748 so the
 * Windows / LAN client can discover this device immediately without scanning.
 */
class DiscoveryBroadcaster(
    private val stateProvider: () -> StreamState
) {
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket().apply {
                    broadcast = true
                }
                while (isActive) {
                    val state = stateProvider()
                    if (state.isStreaming && !state.usbOnlyMode && state.ipAddress != "0.0.0.0") {
                        val payload = buildBeaconPayload(state).toByteArray(Charsets.UTF_8)
                        for (addr in collectBroadcastAddresses()) {
                            try {
                                val packet = DatagramPacket(payload, payload.size, addr, BEACON_PORT)
                                socket.send(packet)
                            } catch (_: Exception) {
                            }
                        }
                    }
                    delay(INTERVAL_MS)
                }
            } catch (_: Exception) {
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    fun sendDirectBeacon(targetHost: String, targetPort: Int = BEACON_PORT) {
        try {
            val state = stateProvider()
            val payload = buildBeaconPayload(state).toByteArray(Charsets.UTF_8)
            val addr = InetAddress.getByName(targetHost)
            DatagramSocket().use { sock ->
                val packet = DatagramPacket(payload, payload.size, addr, targetPort)
                sock.send(packet)
            }
        } catch (_: Exception) {
        }
    }

    private fun collectBroadcastAddresses(): List<InetAddress> {
        val addrs = linkedSetOf<InetAddress>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ifAddr in iface.interfaceAddresses) {
                    val bcast = ifAddr.broadcast
                    if (bcast is Inet4Address) {
                        addrs.add(bcast)
                    }
                }
            }
        } catch (_: Exception) {
        }
        try {
            addrs.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {
        }
        return addrs.toList()
    }

    companion object {
        const val BEACON_PORT = 4748
        private const val INTERVAL_MS = 1500L

        fun deviceDisplayName(): String {
            val model = Build.MODEL?.trim().orEmpty()
            val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
            return when {
                model.isEmpty() -> "Android"
                manufacturer.isEmpty() || model.startsWith(manufacturer, ignoreCase = true) -> model
                else -> "$manufacturer $model"
            }
        }

        fun buildBeaconPayload(state: StreamState): String {
            return JSONObject().apply {
                put("app", "OpenDroidCam")
                put("name", deviceDisplayName())
                put("ip", state.ipAddress)
                put("port", state.port)
                put("authEnabled", state.authEnabled)
                put("resolution", state.resolution.label)
                put("fps", state.targetFps)
                put("battery", state.batteryPercent)
            }.toString()
        }
    }
}
