package com.toanbb.opendroidcam

import com.toanbb.opendroidcam.camera.CameraController
import com.toanbb.opendroidcam.camera.CameraController.RawCameraCandidate
import com.toanbb.opendroidcam.model.LensRole
import org.junit.Assert.assertEquals
import org.junit.Test

class LensSelectionTest {

    @Test
    fun oneInchFlagshipKeepsMainAndWideAndSkipsTele() {
        // Simulates OPPO Find X9 Ultra style setup: 1-inch main (~8.7mm physical / ~23mm equiv),
        // ultrawide (~2.6mm / ~14mm equiv), 3x tele (~13mm / ~70mm equiv), 6x periscope (~25mm / ~135mm equiv)
        val candidates = listOf(
            RawCameraCandidate("0", isFront = false, focalLength = 8.7f, sensorWidthMm = 13.2f, sensorHeightMm = 9.9f),
            RawCameraCandidate("1", isFront = true, focalLength = 3.2f, sensorWidthMm = 5.0f, sensorHeightMm = 3.75f),
            RawCameraCandidate("2", isFront = false, focalLength = 2.6f, sensorWidthMm = 6.4f, sensorHeightMm = 4.8f),
            RawCameraCandidate("3", isFront = false, focalLength = 13.0f, sensorWidthMm = 6.4f, sensorHeightMm = 4.8f),
            RawCameraCandidate("4", isFront = false, focalLength = 25.0f, sensorWidthMm = 6.4f, sensorHeightMm = 4.8f)
        )
        val lenses = CameraController.classifyLenses(candidates)
        assertEquals(3, lenses.size)
        assertEquals(LensRole.MAIN, lenses[0].role)
        assertEquals("0", lenses[0].cameraId)
        assertEquals(LensRole.FRONT, lenses[1].role)
        assertEquals("1", lenses[1].cameraId)
        assertEquals(LensRole.WIDE, lenses[2].role)
        assertEquals("2", lenses[2].cameraId)
    }

    @Test
    fun flagshipWhereWideAppearsBeforeMainStillPicksMainFirst() {
        val candidates = listOf(
            RawCameraCandidate("2", isFront = false, focalLength = 2.4f, sensorWidthMm = 6.4f, sensorHeightMm = 4.8f),
            RawCameraCandidate("1", isFront = true, focalLength = 3.0f, sensorWidthMm = 4.8f, sensorHeightMm = 3.6f),
            RawCameraCandidate("0", isFront = false, focalLength = 6.9f, sensorWidthMm = 10.0f, sensorHeightMm = 7.5f),
            RawCameraCandidate("3", isFront = false, focalLength = 14.5f, sensorWidthMm = 6.4f, sensorHeightMm = 4.8f)
        )
        val lenses = CameraController.classifyLenses(candidates)
        assertEquals(3, lenses.size)
        assertEquals("0", lenses[0].cameraId)
        assertEquals(LensRole.MAIN, lenses[0].role)
        assertEquals("2", lenses[2].cameraId)
        assertEquals(LensRole.WIDE, lenses[2].role)
    }

    @Test
    fun standardMidrangePhoneStillClassifiesCorrectly() {
        val candidates = listOf(
            RawCameraCandidate("0", isFront = false, focalLength = 4.7f, sensorWidthMm = 6.4f, sensorHeightMm = 4.8f),
            RawCameraCandidate("1", isFront = true, focalLength = 3.5f, sensorWidthMm = 4.8f, sensorHeightMm = 3.6f),
            RawCameraCandidate("2", isFront = false, focalLength = 1.8f, sensorWidthMm = 4.8f, sensorHeightMm = 3.6f),
            RawCameraCandidate("3", isFront = false, focalLength = 9.0f, sensorWidthMm = 4.8f, sensorHeightMm = 3.6f)
        )
        val lenses = CameraController.classifyLenses(candidates)
        assertEquals(3, lenses.size)
        assertEquals("0", lenses[0].cameraId)
        assertEquals("1", lenses[1].cameraId)
        assertEquals("2", lenses[2].cameraId)
    }

    @Test
    fun missingSensorSizeKeepsCameraZeroAsMainAndDetectsWide() {
        val candidates = listOf(
            RawCameraCandidate("0", isFront = false, focalLength = 8.7f, sensorWidthMm = null, sensorHeightMm = null),
            RawCameraCandidate("1", isFront = true, focalLength = 3.2f, sensorWidthMm = null, sensorHeightMm = null),
            RawCameraCandidate("2", isFront = false, focalLength = 2.6f, sensorWidthMm = null, sensorHeightMm = null)
        )
        val lenses = CameraController.classifyLenses(candidates)
        assertEquals(3, lenses.size)
        assertEquals(LensRole.MAIN, lenses[0].role)
        assertEquals("0", lenses[0].cameraId)
        assertEquals(LensRole.FRONT, lenses[1].role)
        assertEquals(LensRole.WIDE, lenses[2].role)
        assertEquals("2", lenses[2].cameraId)
    }

    @Test
    fun singleRearAndFrontDefaultsToMainAndFront() {
        val candidates = listOf(
            RawCameraCandidate("0", isFront = false, focalLength = 8.7f, sensorWidthMm = 13.2f, sensorHeightMm = 9.9f),
            RawCameraCandidate("1", isFront = true, focalLength = 3.2f, sensorWidthMm = 5.0f, sensorHeightMm = 3.75f)
        )
        val lenses = CameraController.classifyLenses(candidates)
        assertEquals(2, lenses.size)
        assertEquals(LensRole.MAIN, lenses[0].role)
        assertEquals(LensRole.FRONT, lenses[1].role)
    }
}
