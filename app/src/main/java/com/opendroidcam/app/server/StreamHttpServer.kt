package com.opendroidcam.app.server

import android.util.Log
import com.opendroidcam.app.audio.AudioCaptureEngine
import com.opendroidcam.app.encoder.EncodedFrame
import com.opendroidcam.app.model.StreamState
import com.opendroidcam.app.model.VideoResolution
import com.opendroidcam.app.util.HttpQuery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
    }

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val videoClientCount = AtomicInteger(0)
    private val h264ClientCount = AtomicInteger(0)
    private val audioClientCount = AtomicInteger(0)

    @Volatile
    var isRunning: Boolean = false
        private set

    fun start(scope: CoroutineScope, port: Int) {
        if (isRunning) return

        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                val server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
                serverSocket = server
                isRunning = true
                Log.i(TAG, "HTTP Server listening on port $port")

                while (isActive && isRunning) {
                    val client = server.accept()
                    launch(Dispatchers.IO) {
                        handleClient(client, this)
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
        videoClientCount.set(0)
        h264ClientCount.set(0)
        audioClientCount.set(0)
        onClientCountChanged(0, 0)
        controlCallback.onH264ClientCountChanged(0)
    }

    private suspend fun handleClient(socket: Socket, scope: CoroutineScope) {
        socket.use { client ->
            client.tcpNoDelay = true
            val input = BufferedInputStream(client.getInputStream(), 16 * 1024)
            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return

            val method = parts[0].uppercase()
            val fullTarget = parts[1]
            var contentLength = 0
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colonIdx = line.indexOf(':')
                if (colonIdx > 0) {
                    val name = line.substring(0, colonIdx).trim()
                    if (name.equals("Content-Length", ignoreCase = true)) {
                        contentLength = line.substring(colonIdx + 1).trim().toIntOrNull() ?: 0
                    }
                }
            }

            val path = fullTarget.substringBefore("?")
            val query = fullTarget.substringAfter("?", "")
            val out = client.getOutputStream()

            when (path) {
                "/", "/index.html" -> sendTextResponse(out, 200, "text/html; charset=utf-8", controlCallback.dashboardHtml())
                "/video", "/mjpegfeed" -> {
                    handleResolutionQuery(query)
                    serveMjpegStream(out, scope)
                }
                "/h264" -> {
                    handleResolutionQuery(query)
                    serveH264Stream(out, scope)
                }
                "/shot.jpg", "/cam/1/frame.jpg" -> serveSnapshot(out)
                "/audio.wav" -> serveAudioStream(out)
                "/v1/status" -> serveJsonStatus(out)
                "/v1/ctl" -> handleControlCommand(out, query)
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
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) {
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
                append("Access-Control-Allow-Origin: *\r\n")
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
            while (waitedMs < 3000 && scope.isActive) {
                config = controlCallback.h264Config()
                if (config != null) break
                delay(50)
                waitedMs += 50
            }

            val framesFlow = controlCallback.h264Frames()
            if (config == null || framesFlow == null) {
                val msg = (controlCallback.getState().errorMessage ?: "H.264 stream unavailable").toByteArray()
                out.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: ${msg.size}\r\n\r\n".toByteArray())
                out.write(msg)
                out.flush()
                return
            }

            val header = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Connection: close\r\n")
                append("Cache-Control: no-cache\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Content-Type: video/h264\r\n\r\n")
            }
            out.write(header.toByteArray(Charsets.US_ASCII))
            out.write(config)
            out.flush()

            controlCallback.requestKeyFrame()
            var seenKeyFrame = false

            framesFlow.collect { frame ->
                if (!scope.isActive) return@collect
                if (!seenKeyFrame) {
                    if (!frame.isKeyFrame) return@collect
                    seenKeyFrame = true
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
            val body = "No frame available yet".toByteArray()
            val header = "HTTP/1.1 503 Service Unavailable\r\nContent-Length: ${body.size}\r\n\r\n"
            out.write(header.toByteArray(Charsets.US_ASCII))
            out.write(body)
            out.flush()
            return
        }
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: image/jpeg\r\n")
            append("Content-Length: ${frame.size}\r\n")
            append("Cache-Control: no-cache\r\n")
            append("Access-Control-Allow-Origin: *\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(frame)
        out.flush()
    }

    private suspend fun serveAudioStream(out: OutputStream) {
        val state = controlCallback.getState()
        if (!state.micEnabled || !audioEngine.isRunning) {
            val msg = "Microphone streaming is disabled".toByteArray()
            out.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: ${msg.size}\r\n\r\n".toByteArray())
            out.write(msg)
            out.flush()
            return
        }

        val count = audioClientCount.incrementAndGet()
        onClientCountChanged(videoClientCount.get(), count)
        try {
            val header = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: audio/wav\r\n")
                append("Cache-Control: no-cache\r\n")
                append("Access-Control-Allow-Origin: *\r\n\r\n")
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
            put("streaming", s.isStreaming)
            put("ip", s.ipAddress)
            put("port", s.port)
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
            put("videoClients", s.activeVideoClients)
            put("h264Clients", s.activeH264Clients)
            put("audioClients", s.activeAudioClients)
            put("battery", s.batteryPercent)
            put("presets", JSONArray(s.presetSlots))
            put("error", s.errorMessage ?: JSONObject.NULL)
        }
        sendTextResponse(out, 200, "application/json", json.toString(2))
    }

    private fun handleControlCommand(out: OutputStream, query: String) {
        val params = HttpQuery.parseQuery(query)
        val cmd = params["cmd"].orEmpty()
        if (cmd.isNotEmpty()) {
            controlCallback.onControlCommand(cmd, params)
        }
        serveJsonStatus(out)
    }

    private fun sendTextResponse(out: OutputStream, code: Int, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val statusText = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            else -> "Not Found"
        }
        val header = buildString {
            append("HTTP/1.1 $code $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }
}
