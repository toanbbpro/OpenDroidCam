package com.toanbb.opendroidcam

import com.toanbb.opendroidcam.audio.WavHeader
import com.toanbb.opendroidcam.model.VideoResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoAndAudioTest {

    @Test
    fun resolutionFromDimensionsMatchesBothOrientations() {
        assertEquals(VideoResolution.HD_720P, VideoResolution.fromDimensions(1280, 720))
        assertEquals(VideoResolution.HD_720P, VideoResolution.fromDimensions(720, 1280))
        assertEquals(VideoResolution.FHD_1080P, VideoResolution.fromDimensions(1920, 1080))
        assertEquals(VideoResolution.UHD_4K, VideoResolution.fromDimensions(2160, 3840))
        assertNull(VideoResolution.fromDimensions(100, 100))
    }

    @Test
    fun wavHeaderHas44BytesRiffWaveAndSampleRate() {
        val header = WavHeader.build(sampleRate = 44100, channels = 1, bitsPerSample = 16)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(header, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(header, 36, 4, Charsets.US_ASCII))

        val sampleRate = (header[24].toInt() and 0xFF) or
            ((header[25].toInt() and 0xFF) shl 8) or
            ((header[26].toInt() and 0xFF) shl 16) or
            ((header[27].toInt() and 0xFF) shl 24)
        assertEquals(44100, sampleRate)
    }
}
