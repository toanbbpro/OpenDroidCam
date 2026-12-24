package com.toanbb.opendroidcam.server

import android.util.Log
import com.toanbb.opendroidcam.audio.AudioCaptureEngine
import com.toanbb.opendroidcam.encoder.EncodedFrame
import com.toanbb.opendroidcam.model.StreamState
import com.toanbb.opendroidcam.model.VideoResolution
import com.toanbb.opendroidcam.util.AuthRateLimiter
import com.toanbb.opendroidcam.util.AuthUtils
import com.toanbb.opendroidcam.util.HttpQuery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

interface ServerControlCallback {
    fun onControlCommand(cmd: String, params: Map<String, String>)
    fun onSetResolution(resolution: VideoResolution)
    fun onH264ClientCountChanged(count: Int)
    fun onUploadBackgroundImage(bytes: ByteArray): Boolean
    fun getState(): StreamState
    fun dashboardHtml(): String
    fun logoPngBytes(): ByteArray?
    fun h264Frames(): SharedFlow<EncodedFrame>?
    fun h264Config(): ByteArray?
    fun requestKeyFrame()
}

class StreamHttpServer(
    private val latestFrameFlow: StateFlow<ByteArray?>,
    private val audioEngine: AudioCaptureEngine,
    private val controlCallback: ServerControlCallback,
    private val onClientCountChanged: (videoClients: Int, audioClients: Int) -> Unit
) {

    companion object {
        private const val TAG = "StreamHttpServer"
        private const val BOUNDARY = "opendroidcamframe"
        private const val MAX_CONCURRENT_CLIENTS = 16
        private const val MAX_LINE_LENGTH = 4096
        private const val MAX_HEADERS = 32
        private const val HEADER_READ_TIMEOUT_MS = 10_000
    }

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val activeConnections = AtomicInteger(0)
    private val videoClientCount = AtomicInteger(0)
    private val h264ClientCount = AtomicInteger(0)
    private val audioClientCount = AtomicInteger(0)
    private val authRateLimiter = AuthRateLimiter()

    @Volatile
    var isRunning: Boolean = false
        private set

    fun start(scope: CoroutineScope, port: Int, bindLocalhostOnly: Boolean = false) {
        if (isRunning) return

        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                val bindAddr = if (bindLocalhostOnly) {
                    InetSocketAddress("127.0.0.1", port)
                } else {
                    InetSocketAddress(port)
                }
                val server = ServerSocket().apply {
                    reuseAddress = true
                    bind(bindAddr)
                }
                serverSocket = server
                isRunning = true
                Log.i(TAG, "HTTP Server listening on ${bindAddr.hostString}:$port")

                supervisorScope {
                    while (isActive && isRunning) {
                        val client = server.accept()
                        val currentCount = activeConnections.incrementAndGet()
                        if (currentCount > MAX_CONCURRENT_CLIENTS) {
                            activeConnections.decrementAndGet()
                            launch(Dispatchers.IO) {
                                runCatching {
                                    client.use { sock ->
                                        sendTextResponse(
                                            sock.getOutputStream(),
                                            503,
                                            "text/plain",
                                            "Too many concurrent connections"
                                        )
                                    }
                                }
                            }
                            continue
                        }
                        launch(Dispatchers.IO) {
                            try {
                                handleClient(client, this)
                            } catch (e: Exception) {
                                Log.w(TAG, "Client handler error", e)
                            } finally {
                                activeConnections.decrementAndGet()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (isRunning) {
                    Log.e(TAG, "Server error on port $port", e)
                }
            } finally {
                stop()
            }
        }
    }

    fun stop() {
        isRunning = false
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        activeConnections.set(0)
        videoClientCount.set(0)
        h264ClientCount.set(0)
        audioClientCount.set(0)
        authRateLimiter.clear()
        onClientCountChanged(0, 0)
        controlCallback.onH264ClientCountChanged(0)
    }

    private suspend fun handleClient(socket: Socket, scope: CoroutineScope) {
        socket.use { client ->
            client.tcpNoDelay = true
            client.soTimeout = HEADER_READ_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream(), 16 * 1024)
            val out = client.getOutputStream()

            val requestLine = try {
                readAsciiLine(input)
            } catch (_: IllegalArgumentException) {
                sendTextResponse(out, 400, "text/plain", "Malformed request line")
                return
            } ?: return

            val parts = requestLine.split(" ")
            if (parts.size < 2) return

            val method = parts[0].uppercase()
            val fullTarget = parts[1]
            var contentLength = 0
            var authHeader: String? = null
            var tokenHeader: String? = null
            var hostHeader: String? = null
            var originHeader: String? = null
            var secFetchSiteHeader: String? = null
            var headerCount = 0

            while (true) {
                val line = try {
                    readAsciiLine(input)
                } catch (_: IllegalArgumentException) {
                    sendTextResponse(out, 400, "text/plain", "Header too large")
                    return
                } ?: break
                if (line.isEmpty()) break
                headerCount++
                if (headerCount > MAX_HEADERS) {
                    sendTextResponse(out, 400, "text/plain", "Too many headers")
                    return
                }
                val colonIdx = line.indexOf(':')
                if (colonIdx > 0) {
                    val name = line.substring(0, colonIdx).trim()
                    val value = line.substring(colonIdx + 1).trim()
                    when {
                        name.equals("Content-Length", ignoreCase = true) -> {
                            contentLength = value.toIntOrNull() ?: 0
                        }
                        name.equals("Authorization", ignoreCase = true) -> {
                            authHeader = value
                        }
                        name.equals("X-Auth-Token", ignoreCase = true) -> {
                            tokenHeader = value
                        }
                        name.equals("Host", ignoreCase = true) -> {
                            hostHeader = value
                        }
                        name.equals("Origin", ignoreCase = true) -> {
                            originHeader = value
                        }
                        name.equals("Sec-Fetch-Site", ignoreCase = true) -> {
                            secFetchSiteHeader = value
                        }
                    }
                }
            }

            val path = fullTarget.substringBefore("?")
            val query = fullTarget.substringAfter("?", "")
            val queryParams = HttpQuery.parseQuery(query)

            if (path == "/logo.png" || path == "/favicon.ico") {
                serveLogoPng(out)
                return
            }

            if (AuthUtils.isCrossSiteRequest(secFetchSiteHeader, originHeader, hostHeader)) {
                sendTextResponse(out, 403, "text/plain", "Cross-site request blocked")
                return
            }

            val clientIp = client.inetAddress?.hostAddress ?: "unknown"
            val currentState = controlCallback.getState()
            if (currentState.authEnabled && currentState.authToken.isNotBlank()) {
                val retryAfter = authRateLimiter.retryAfterSeconds(clientIp)
                if (retryAfter > 0L) {
                    sendTextResponse(
                        out,
                        429,
                        "text/plain",
                        "Too many failed authentication attempts",
                        mapOf("Retry-After" to retryAfter.toString())
                    )
                    return
                }
                val ok = AuthUtils.isAuthorized(
                    expectedToken = currentState.authToken,
                    authHeader = authHeader,
                    tokenHeader = tokenHeader,
                    queryToken = queryParams["token"]
                )
                if (!ok) {
                    val lockedSeconds = authRateLimiter.recordFailure(clientIp)
                    if (lockedSeconds > 0L) {
                        sendTextResponse(
                            out,
                            429,
                            "text/plain",
                            "Too many failed authentication attempts",
                            mapOf("Retry-After" to lockedSeconds.toString())
                        )
                    } else {
                        sendUnauthorized(out)
                    }
                    return
                }
                authRateLimiter.recordSuccess(clientIp)
            }

            when (path) {
                "/", "/index.html" -> sendTextResponse(
                    out,
                    200,
                    "text/html; charset=utf-8",
                    controlCallback.dashboardHtml()
                )
                "/video", "/mjpegfeed" -> {
                    handleResolutionQuery(query)
                    client.soTimeout = 0
                    serveMjpegStream(out, scope)
                }
                "/h264" -> {
                    handleResolutionQuery(query)
                    client.soTimeout = 0
                    serveH264Stream(out, scope)
                }
                "/shot.jpg", "/cam/1/frame.jpg" -> serveSnapshot(out)
                "/audio.wav" -> {
                    client.soTimeout = 0
                    serveAudioStream(out)
                }
                "/v1/status" -> serveJsonStatus(out)
                "/v1/ctl" -> {
                    if (method == "GET" || method == "POST") {
                        handleControlCommand(out, queryParams)
                    } else {
                        sendTextResponse(out, 405, "text/plain", "Method Not Allowed")
                    }
                }
                "/v1/bg_image" -> {
                    if (method != "POST" || contentLength <= 0 || contentLength > 10 * 1024 * 1024) {
                        sendTextResponse(out, 400, "text/plain", "Invalid image upload")
                    } else {
                        val bytes = readExactBytes(input, contentLength)
                        if (bytes != null && controlCallback.onUploadBackgroundImage(bytes)) {
                            serveJsonStatus(out)
                        } else {
                            sendTextResponse(out, 400, "text/plain", "Failed to decode uploaded image")
                        }
                    }
                }
                else -> sendTextResponse(out, 404, "text/plain", "404 Not Found")
            }
        }
    }

    private fun readAsciiLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream(128)
        var b = input.read()
        if (b == -1) return null
        var len = 0
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                len++
                if (len > MAX_LINE_LENGTH) {
                    throw IllegalArgumentException("Line exceeds $MAX_LINE_LENGTH bytes")
                }
                buf.write(b)
            }
            b = input.read()
        }
        return buf.toString(Charsets.US_ASCII.name())
    }

    private fun readExactBytes(input: InputStream, len: Int): ByteArray? {
        val out = ByteArray(len)
        var offset = 0
        while (offset < len) {
            val read = input.read(out, offset, len - offset)
            if (read <= 0) return null
            offset += read
        }
        return out
    }

    private fun handleResolutionQuery(query: String) {
        if (query.isBlank()) return
        val match = Regex("""(\d{3,4})x(\d{3,4})""").find(query) ?: return
        val w = match.groupValues[1].toIntOrNull() ?: return
        val h = match.groupValues[2].toIntOrNull() ?: return
        VideoResolution.fromDimensions(w, h)?.let { res ->
            if (controlCallback.getState().resolution != res) {
                controlCallback.onSetResolution(res)
            }
        }
    }

    private fun serveLogoPng(out: OutputStream) {
        val png = controlCallback.logoPngBytes()
        if (png == null) {
            sendTextResponse(out, 404, "text/plain", "404 Not Found")
            return
        }
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: image/png\r\n")
            append("Content-Length: ${png.size}\r\n")
            append("Cache-Control: public, max-age=86400\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(png)
        out.flush()
    }

    private suspend fun serveMjpegStream(out: OutputStream, scope: CoroutineScope) {
        val count = videoClientCount.incrementAndGet()
        onClientCountChanged(count, audioClientCount.get())
        try {
            val header = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Connection: close\r\n")
                append("Cache-Control: no-store, no-cache, must-revalidate, pre-check=0, post-check=0, max-age=0\r\n")
                append("Pragma: no-cache\r\n")
                append("Expires: -1\r\n")
                append("X-Content-Type-Options: nosniff\r\n")
                append("Referrer-Policy: no-referrer\r\n")
                append("Content-Type: multipart/x-mixed-replace; boundary=$BOUNDARY\r\n\r\n")
            }
            out.write(header.toByteArray(Charsets.US_ASCII))
            out.flush()

            var lastSentRef: ByteArray? = null
            latestFrameFlow.collectLatest { frame ->
                if (!scope.isActive || frame == null || frame === lastSentRef) return@collectLatest
                lastSentRef = frame
                val partHeader = buildString {
                    append("--$BOUNDARY\r\n")
                    append("Content-Type: image/jpeg\r\n")
                    append("Content-Length: ${frame.size}\r\n\r\n")
                }
                out.write(partHeader.toByteArray(Charsets.US_ASCII))
                out.write(frame)
                out.write("\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
            }
        } catch (_: Exception) {
        } finally {
            val remaining = videoClientCount.decrementAndGet().coerceAtLeast(0)
            onClientCountChanged(remaining, audioClientCount.get())
        }
    }

    private suspend fun serveH264Stream(out: OutputStream, scope: CoroutineScope) {
        val count = h264ClientCount.incrementAndGet()
        controlCallback.onH264ClientCountChanged(count)
        try {
            var config: ByteArray? = null
            var waitedMs = 0
            while (waitedMs < 5000 && scope.isActive) {
                config = controlCallback.h264Config()
                if (config != null) break
                delay(50)
                waitedMs += 50
            }

            val framesFlow = controlCallback.h264Frames()
            if (config == null || framesFlow == null) {
                val msg = controlCallback.getState().errorMessage ?: "H.264 stream unavailable"
                sendTextResponse(out, 503, "text/plain", msg)
                return
            }

            val header = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Connection: close\r\n")
                append("Cache-Control: no-cache\r\n")
                append("X-Content-Type-Options: nosniff\r\n")
                append("Referrer-Policy: no-referrer\r\n")
                append("Content-Type: video/h264\r\n\r\n")
            }
            out.write(header.toByteArray(Charsets.US_ASCII))
            out.write(config)
            out.flush()

            controlCallback.requestKeyFrame()
            var seenKeyFrame = false
            var activeW = 0
            var activeH = 0

            framesFlow.collect { frame ->
                if (!scope.isActive) return@collect
                if (!seenKeyFrame) {
                    if (!frame.isKeyFrame) return@collect
                    seenKeyFrame = true
                    activeW = frame.width
                    activeH = frame.height
                } else if (frame.width > 0 && frame.height > 0 && (frame.width != activeW || frame.height != activeH)) {
                    // Dimensions changed (e.g. Orientation or Resolution switched) -> end stream cleanly so client reconnects at new size
                    throw java.io.EOFException("Stream dimensions changed to ${frame.width}x${frame.height}")
                }
                out.write(frame.data)
                out.flush()
            }
        } catch (_: Exception) {
        } finally {
            val remaining = h264ClientCount.decrementAndGet().coerceAtLeast(0)
            controlCallback.onH264ClientCountChanged(remaining)
        }
    }

    private fun serveSnapshot(out: OutputStream) {
        val frame = latestFrameFlow.value
        if (frame == null) {
            sendTextResponse(out, 503, "text/plain", "No frame available yet")
            return
        }
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: image/jpeg\r\n")
            append("Content-Length: ${frame.size}\r\n")
            append("Cache-Control: no-cache\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Referrer-Policy: no-referrer\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(frame)
        out.flush()
    }

    private suspend fun serveAudioStream(out: OutputStream) {
        val state = controlCallback.getState()
        if (!state.micEnabled || !audioEngine.isRunning) {
            sendTextResponse(out, 503, "text/plain", "Microphone streaming is disabled")
            return
        }

        val count = audioClientCount.incrementAndGet()
        onClientCountChanged(videoClientCount.get(), count)
        try {
            val header = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: audio/wav\r\n")
                append("Cache-Control: no-cache\r\n")
                append("X-Content-Type-Options: nosniff\r\n")
                append("Referrer-Policy: no-referrer\r\n\r\n")
            }
            out.write(header.toByteArray(Charsets.US_ASCII))
            out.write(audioEngine.buildWavHeader())
            out.flush()

            audioEngine.audioChunks.collect { chunk ->
                out.write(chunk)
                out.flush()
            }
        } catch (_: Exception) {
        } finally {
            val remaining = audioClientCount.decrementAndGet().coerceAtLeast(0)
            onClientCountChanged(videoClientCount.get(), remaining)
        }
    }

    private fun serveJsonStatus(out: OutputStream) {
        val s = controlCallback.getState()
        val json = JSONObject().apply {
            put("app", "OpenDroidCam")
            put("deviceName", com.toanbb.opendroidcam.util.DiscoveryBroadcaster.deviceDisplayName())
            put("streaming", s.isStreaming)
            put("ip", if (s.usbOnlyMode) "127.0.0.1" else s.ipAddress)
            put("port", s.port)
            put("usbOnly", s.usbOnlyMode)
            put("authEnabled", s.authEnabled)
            put("resolution", s.resolution.label)
            put("width", s.resolution.width)
            put("height", s.resolution.height)
            put("actualWidth", s.actualWidth)
            put("actualHeight", s.actualHeight)
            put("fps", s.actualFps)
            put("targetFps", s.targetFps)
            put("quality", s.jpegQuality)
            put("cameraId", s.selectedCameraId)
            put("torch", s.torchEnabled)
            put("hasFlash", s.hasFlash)
            put("mic", s.micEnabled)
            put("zoom", s.zoomRatio.toDouble())
            put("minZoom", s.minZoom.toDouble())
            put("maxZoom", s.maxZoom.toDouble())
            put("exposure", s.exposureIndex)
            put("minExposure", s.minExposure)
            put("maxExposure", s.maxExposure)
            put("wb", s.whiteBalance.label.lowercase())
            put("aeLock", s.aeLock)
            put("awbLock", s.awbLock)
            put("manualFocus", s.manualFocus)
            put("focusDistance", s.focusDistance.toDouble())
            put("supportsManualFocus", s.supportsManualFocus)
            put("stabilization", s.stabilization)
            put("supportsStabilization", s.supportsStabilization)
            put("orientation", s.orientation.label)
            put("bgMode", s.backgroundMode.key)
            put("hasCustomBg", s.hasCustomBackground)
            put("bitrate", s.h264BitrateMbps)
            put("blackout", s.blackoutMode)
            put("noiseSuppression", s.noiseSuppression)
            put("mirrorH", s.mirrorHorizontal)
            put("mirrorV", s.mirrorVertical)
            put("brightness", s.brightness.toDouble())
            put("contrast", s.contrast.toDouble())
            put("privacyPaused", s.privacyPaused)
            put("idlePowerSave", s.idlePowerSave)
            put("thermalWarning", s.thermalWarning)
            put("batteryTempC", s.batteryTempC.toDouble())
            put("videoClients", s.activeVideoClients)
            put("h264Clients", s.activeH264Clients)
            put("audioClients", s.activeAudioClients)
            put("battery", s.batteryPercent)
            put("presets", JSONArray(s.presetSlots))
            put("error", s.errorMessage ?: JSONObject.NULL)
        }
        sendTextResponse(out, 200, "application/json", json.toString(2))
    }

    private fun handleControlCommand(out: OutputStream, params: Map<String, String>) {
        val cmd = params["cmd"].orEmpty()
        if (cmd.isNotEmpty()) {
            controlCallback.onControlCommand(cmd, params)
        }
        serveJsonStatus(out)
    }

    private fun sendUnauthorized(out: OutputStream) {
        val body = "401 Unauthorized".toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 401 Unauthorized\r\n")
            append("WWW-Authenticate: Basic realm=\"OpenDroidCam\"\r\n")
            append("Content-Type: text/plain\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("X-Frame-Options: DENY\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private fun sendTextResponse(
        out: OutputStream,
        code: Int,
        contentType: String,
        body: String,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val statusText = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            405 -> "Method Not Allowed"
            429 -> "Too Many Requests"
            503 -> "Service Unavailable"
            else -> "Not Found"
        }
        val header = buildString {
            append("HTTP/1.1 $code $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            extraHeaders.forEach { (k, v) ->
                append("$k: $v\r\n")
            }
            append("X-Content-Type-Options: nosniff\r\n")
            append("X-Frame-Options: DENY\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }
}
