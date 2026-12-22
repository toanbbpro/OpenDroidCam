package com.toanbb.opendroidcam.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AudioCaptureEngine {

    companion object {
        private const val TAG = "AudioCaptureEngine"
        const val SAMPLE_RATE = 44100
        const val CHANNELS = 1
        const val BITS_PER_SAMPLE = 16
    }

    private var audioRecord: AudioRecord? = null
    private var captureJob: Job? = null

    private val _audioChunks = MutableSharedFlow<ByteArray>(extraBufferCapacity = 32)
    val audioChunks: SharedFlow<ByteArray> = _audioChunks.asSharedFlow()

    @Volatile
    var isRunning: Boolean = false
        private set

    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope) {
        if (isRunning) return

        val minBufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        try {
            val record = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBufferSize * 2
            )

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize")
                record.release()
                return
            }

            audioRecord = record
            record.startRecording()
            isRunning = true

            captureJob = scope.launch(Dispatchers.IO) {
                val buffer = ByteArray(minBufferSize)
                while (isActive && isRunning) {
                    val read = record.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        _audioChunks.tryEmit(buffer.copyOf(read))
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start audio capture", e)
            stop()
        }
    }

    fun stop() {
        isRunning = false
        captureJob?.cancel()
        captureJob = null
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        audioRecord?.release()
        audioRecord = null
    }

    fun buildWavHeader(): ByteArray =
        WavHeader.build(SAMPLE_RATE, CHANNELS, BITS_PER_SAMPLE)
}
