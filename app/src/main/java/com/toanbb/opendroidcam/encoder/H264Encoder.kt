package com.toanbb.opendroidcam.encoder

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.camera.core.ImageProxy
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.nio.ByteBuffer

data class EncodedFrame(
    val data: ByteArray,
    val isKeyFrame: Boolean,
    val width: Int = 0,
    val height: Int = 0
)

class H264Encoder(
    private val initialFps: Int = 30,
    private val bitrateBps: Int = 8_000_000,
    private val onError: ((String) -> Unit)? = null
) {
    companion object {
        private const val TAG = "H264Encoder"
        private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    }

    private val lock = Any()
    private var codec: MediaCodec? = null
    private var configuredWidth = 0
    private var configuredHeight = 0
    private var configuredFps = initialFps
    private var failedForDims: Pair<Int, Int>? = null

    @Volatile
    var configData: ByteArray? = null
        private set

    private val _frames = MutableSharedFlow<EncodedFrame>(
        replay = 0,
        extraBufferCapacity = 60,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val frames: SharedFlow<EncodedFrame> = _frames.asSharedFlow()

    fun configure(width: Int, height: Int, fps: Int = configuredFps, bitrate: Int = bitrateBps) {
        val evenW = width and 1.inv()
        val evenH = height and 1.inv()
        if (evenW <= 0 || evenH <= 0) return

        synchronized(lock) {
            releaseInternal()
            configData = null
            configuredWidth = evenW
            configuredHeight = evenH
            configuredFps = fps.coerceIn(10, 60)

            try {
                val encoder = MediaCodec.createEncoderByType(MIME)
                val format = MediaFormat.createVideoFormat(MIME, evenW, evenH).apply {
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, configuredFps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setInteger(MediaFormat.KEY_LATENCY, 1)
                    }
                    try {
                        val caps = encoder.codecInfo.getCapabilitiesForType(MIME)
                        val hasBaseline = caps.profileLevels.any {
                            it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
                        }
                        if (hasBaseline) {
                            setInteger(
                                MediaFormat.KEY_PROFILE,
                                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
                            )
                            val level = caps.profileLevels
                                .filter { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline }
                                .maxOfOrNull { it.level }
                            if (level != null) {
                                setInteger(MediaFormat.KEY_LEVEL, level)
                            }
                        }
                    } catch (_: Exception) {
                    }
                }

                try {
                    encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                } catch (e: Exception) {
                    Log.w(TAG, "Primary H.264 profile configure failed, retrying baseline defaults", e)
                    val basicFormat = MediaFormat.createVideoFormat(MIME, evenW, evenH).apply {
                        setInteger(
                            MediaFormat.KEY_COLOR_FORMAT,
                            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                        )
                        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, configuredFps)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    }
                    encoder.configure(basicFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
                encoder.start()
                codec = encoder
                failedForDims = null
                Log.i(TAG, "Configured H.264 encoder: ${evenW}x${evenH} @ ${configuredFps}fps, ${bitrate / 1_000_000}Mbps")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to configure H.264 encoder for ${evenW}x${evenH}", e)
                failedForDims = evenW to evenH
                releaseInternal()
                onError?.invoke("H.264 unavailable for ${evenW}x${evenH}: ${e.message ?: "unsupported"}")
            }
        }
    }

    fun encode(image: ImageProxy) {
        val evenW = image.width and 1.inv()
        val evenH = image.height and 1.inv()
        if (evenW <= 0 || evenH <= 0) return

        synchronized(lock) {
            if (codec == null || configuredWidth != evenW || configuredHeight != evenH) {
                if (failedForDims == (evenW to evenH)) return
                configure(evenW, evenH, configuredFps, bitrateBps)
            }
            val encoder = codec ?: return

            try {
                val inputIdx = encoder.dequeueInputBuffer(0)
                if (inputIdx < 0) return

                val inputImage = try {
                    encoder.getInputImage(inputIdx)
                } catch (_: Exception) {
                    null
                }

                if (inputImage != null) {
                    copyYuvToInputImage(image, inputImage, evenW, evenH)
                } else {
                    val inputBuf = encoder.getInputBuffer(inputIdx) ?: return
                    copyYuvToI420Buffer(image, inputBuf, evenW, evenH)
                }

                val ptsUs = (image.imageInfo.timestamp / 1000L).let {
                    if (it > 0L) it else System.nanoTime() / 1000L
                }
                encoder.queueInputBuffer(inputIdx, 0, evenW * evenH * 3 / 2, ptsUs, 0)
                drainOutput(encoder)
            } catch (e: Exception) {
                Log.w(TAG, "H.264 encode frame error", e)
            }
        }
    }

    fun encodeNv21(nv21: ByteArray, width: Int, height: Int, timestampNs: Long) {
        val evenW = width and 1.inv()
        val evenH = height and 1.inv()
        if (evenW <= 0 || evenH <= 0) return

        synchronized(lock) {
            if (codec == null || configuredWidth != evenW || configuredHeight != evenH) {
                if (failedForDims == (evenW to evenH)) return
                configure(evenW, evenH, configuredFps, bitrateBps)
            }
            val encoder = codec ?: return

            try {
                val inputIdx = encoder.dequeueInputBuffer(0)
                if (inputIdx < 0) return

                val inputImage = try {
                    encoder.getInputImage(inputIdx)
                } catch (_: Exception) {
                    null
                }

                if (inputImage != null) {
                    copyNv21ToInputImage(nv21, width, evenW, evenH, inputImage)
                } else {
                    val inputBuf = encoder.getInputBuffer(inputIdx) ?: return
                    copyNv21ToI420Buffer(nv21, width, evenW, evenH, inputBuf)
                }

                val ptsUs = (timestampNs / 1000L).let {
                    if (it > 0L) it else System.nanoTime() / 1000L
                }
                encoder.queueInputBuffer(inputIdx, 0, evenW * evenH * 3 / 2, ptsUs, 0)
                drainOutput(encoder)
            } catch (e: Exception) {
                Log.w(TAG, "H.264 encodeNv21 error", e)
            }
        }
    }

    private fun copyNv21ToInputImage(
        nv21: ByteArray,
        srcStride: Int,
        width: Int,
        height: Int,
        dst: Image
    ) {
        val planes = dst.planes
        val yBuf = planes[0].buffer.duplicate()
        val yRowStride = planes[0].rowStride
        val yPixelStride = planes[0].pixelStride
        if (yPixelStride == 1) {
            for (row in 0 until height) {
                yBuf.position(row * yRowStride)
                yBuf.put(nv21, row * srcStride, width)
            }
        } else {
            for (row in 0 until height) {
                val srcRow = row * srcStride
                val dstRow = row * yRowStride
                for (col in 0 until width) {
                    yBuf.put(dstRow + col * yPixelStride, nv21[srcRow + col])
                }
            }
        }

        val chromaW = width / 2
        val chromaH = height / 2
        val uvOffset = srcStride * height
        val uBuf = planes[1].buffer.duplicate()
        val vBuf = planes[2].buffer.duplicate()
        val uRowStride = planes[1].rowStride
        val vRowStride = planes[2].rowStride
        val uPixelStride = planes[1].pixelStride
        val vPixelStride = planes[2].pixelStride

        for (row in 0 until chromaH) {
            val srcUvRow = uvOffset + row * srcStride
            val uDstRow = row * uRowStride
            val vDstRow = row * vRowStride
            for (col in 0 until chromaW) {
                val vuIdx = srcUvRow + col * 2
                vBuf.put(vDstRow + col * vPixelStride, nv21[vuIdx])
                uBuf.put(uDstRow + col * uPixelStride, nv21[vuIdx + 1])
            }
        }
    }

    private fun copyNv21ToI420Buffer(
        nv21: ByteArray,
        srcStride: Int,
        width: Int,
        height: Int,
        dst: ByteBuffer
    ) {
        dst.clear()
        for (row in 0 until height) {
            dst.put(nv21, row * srcStride, width)
        }
        val chromaW = width / 2
        val chromaH = height / 2
        val uvOffset = srcStride * height
        // U plane
        for (row in 0 until chromaH) {
            val srcUvRow = uvOffset + row * srcStride
            for (col in 0 until chromaW) {
                dst.put(nv21[srcUvRow + col * 2 + 1])
            }
        }
        // V plane
        for (row in 0 until chromaH) {
            val srcUvRow = uvOffset + row * srcStride
            for (col in 0 until chromaW) {
                dst.put(nv21[srcUvRow + col * 2])
            }
        }
    }

    private fun drainOutput(encoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outIdx = encoder.dequeueOutputBuffer(info, 0)
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val fmt = encoder.outputFormat
                    val sps = fmt.getByteBuffer("csd-0")
                    val pps = fmt.getByteBuffer("csd-1")
                    if (sps != null) {
                        val spsBytes = ByteArray(sps.remaining()).also { sps.duplicate().get(it) }
                        val ppsBytes = pps?.let { p -> ByteArray(p.remaining()).also { p.duplicate().get(it) } } ?: ByteArray(0)
                        configData = spsBytes + ppsBytes
                    }
                }
                outIdx >= 0 -> {
                    val outBuf = encoder.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size)
                        outBuf.get(bytes)

                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            configData = bytes
                        } else {
                            val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            val payload = if (isKey) {
                                val cfg = configData
                                if (cfg != null && cfg.isNotEmpty()) cfg + bytes else bytes
                            } else {
                                bytes
                            }
                            _frames.tryEmit(EncodedFrame(payload, isKey, configuredWidth, configuredHeight))
                        }
                    }
                    encoder.releaseOutputBuffer(outIdx, false)
                }
            }
        }
    }

    private fun copyYuvToInputImage(src: ImageProxy, dst: Image, width: Int, height: Int) {
        val srcPlanes = src.planes
        val dstPlanes = dst.planes

        copyPlane(
            srcBuf = srcPlanes[0].buffer,
            srcRowStride = srcPlanes[0].rowStride,
            srcPixelStride = srcPlanes[0].pixelStride,
            dstBuf = dstPlanes[0].buffer,
            dstRowStride = dstPlanes[0].rowStride,
            dstPixelStride = dstPlanes[0].pixelStride,
            width = width,
            height = height
        )

        val chromaW = width / 2
        val chromaH = height / 2
        for (p in 1..2) {
            copyPlane(
                srcBuf = srcPlanes[p].buffer,
                srcRowStride = srcPlanes[p].rowStride,
                srcPixelStride = srcPlanes[p].pixelStride,
                dstBuf = dstPlanes[p].buffer,
                dstRowStride = dstPlanes[p].rowStride,
                dstPixelStride = dstPlanes[p].pixelStride,
                width = chromaW,
                height = chromaH
            )
        }
    }

    private fun copyPlane(
        srcBuf: ByteBuffer,
        srcRowStride: Int,
        srcPixelStride: Int,
        dstBuf: ByteBuffer,
        dstRowStride: Int,
        dstPixelStride: Int,
        width: Int,
        height: Int
    ) {
        val srcDup = srcBuf.duplicate()
        val dstDup = dstBuf.duplicate()
        if (srcPixelStride == 1 && dstPixelStride == 1) {
            val rowBytes = ByteArray(width)
            for (row in 0 until height) {
                srcDup.position(row * srcRowStride)
                srcDup.get(rowBytes, 0, width)
                dstDup.position(row * dstRowStride)
                dstDup.put(rowBytes, 0, width)
            }
        } else {
            for (row in 0 until height) {
                val srcRowStart = row * srcRowStride
                val dstRowStart = row * dstRowStride
                for (col in 0 until width) {
                    dstDup.put(dstRowStart + col * dstPixelStride, srcDup.get(srcRowStart + col * srcPixelStride))
                }
            }
        }
    }

    private fun copyYuvToI420Buffer(src: ImageProxy, dst: ByteBuffer, width: Int, height: Int) {
        dst.clear()
        val yPlane = src.planes[0]
        val uPlane = src.planes[1]
        val vPlane = src.planes[2]

        val yBuf = yPlane.buffer.duplicate()
        val rowBuf = ByteArray(width)
        for (row in 0 until height) {
            yBuf.position(row * yPlane.rowStride)
            yBuf.get(rowBuf, 0, width)
            dst.put(rowBuf)
        }

        val chromaW = width / 2
        val chromaH = height / 2
        for (plane in listOf(uPlane, vPlane)) {
            val buf = plane.buffer.duplicate()
            val pStride = plane.pixelStride
            val rStride = plane.rowStride
            if (pStride == 1) {
                for (row in 0 until chromaH) {
                    buf.position(row * rStride)
                    buf.get(rowBuf, 0, chromaW)
                    dst.put(rowBuf, 0, chromaW)
                }
            } else {
                for (row in 0 until chromaH) {
                    val rowStart = row * rStride
                    for (col in 0 until chromaW) {
                        dst.put(buf.get(rowStart + col * pStride))
                    }
                }
            }
        }
    }

    fun requestKeyFrame() {
        synchronized(lock) {
            try {
                codec?.setParameters(Bundle().apply {
                    putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                })
            } catch (_: Exception) {
            }
        }
    }

    fun release() {
        synchronized(lock) {
            releaseInternal()
        }
    }

    private fun releaseInternal() {
        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        codec = null
    }
}
