package com.artongx.ezwebp

import com.artongx.ezwebp.core.HardwareVideoDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class HardwareVideoDecoderTest {

    private fun approx(a: Int, b: Int, tol: Int = 6): Boolean = abs(a - b) <= tol

    @Test
    fun yuv420ToArgb_planarSolidColors() {
        val w = 4
        val h = 4
        // BT.601 limited-range values for pure white, black, and red
        fun convertSolid(y: Int, u: Int, v: Int): Int {
            val yArr = ByteArray(w * h) { y.toByte() }
            val uArr = ByteArray((w / 2) * (h / 2)) { u.toByte() }
            val vArr = ByteArray((w / 2) * (h / 2)) { v.toByte() }
            val (pixels, outW, outH) = HardwareVideoDecoder.yuv420ToArgb(
                yArr, w, 1,
                uArr, w / 2, 1,
                vArr, w / 2, 1,
                0, 0, w, h,
                rotationDegrees = 0,
            )
            assertEquals(w, outW)
            assertEquals(h, outH)
            return pixels[0]
        }

        val white = convertSolid(235, 128, 128)
        assertTrue(approx((white ushr 16) and 0xFF, 255))
        assertTrue(approx((white ushr 8) and 0xFF, 255))
        assertTrue(approx(white and 0xFF, 255))

        val black = convertSolid(16, 128, 128)
        assertTrue(approx((black ushr 16) and 0xFF, 0))
        assertTrue(approx((black ushr 8) and 0xFF, 0))
        assertTrue(approx(black and 0xFF, 0))

        val red = convertSolid(81, 90, 240)
        assertTrue(approx((red ushr 16) and 0xFF, 255, tol = 10))
        assertTrue(approx((red ushr 8) and 0xFF, 0, tol = 10))
        assertTrue(approx(red and 0xFF, 0, tol = 10))
    }

    @Test
    fun yuv420ToArgb_nv12SemiPlanarCropAndRotation() {
        // 4x2 frame with distinct left/right Y values, cropped to 2x2 from x=2
        val w = 4
        val h = 2
        val yArr = byteArrayOf(
            16, 16, 235.toByte(), 235.toByte(),
            16, 16, 16, 16,
        )
        // Interleaved UV with pixelStride=2 (NV12 neutral chroma = 128)
        val uArr = ByteArray(4) { 128.toByte() }
        val vArr = ByteArray(4) { 128.toByte() }

        val (pixels90, w90, h90) = HardwareVideoDecoder.yuv420ToArgb(
            yArr, w, 1,
            uArr, 4, 2,
            vArr, 4, 2,
            cropLeft = 2, cropTop = 0, cropWidth = 2, cropHeight = 2,
            rotationDegrees = 90,
        )
        assertEquals(2, w90)
        assertEquals(2, h90)
        // Original cropped top row was [white, white], bottom row was [black, black].
        // Rotated 90 deg CW: right column should be white, left column black.
        val topLeft = pixels90[0] and 0xFF
        val topRight = pixels90[1] and 0xFF
        assertTrue(topLeft < 20)
        assertTrue(topRight > 235)
    }

    @Test
    fun shouldAcceptVideoFrame_handlesElstShiftedTwitterGifTimestamps() {
        val startUs = 0L
        val endUs = 2_600_000L
        val sampleStepUs = 100_000L
        val maxCount = 26
        var nextSampleUs = startUs
        var collected = 0

        // Simulate HabIxUuXwAAygIe.mp4 (26 frames @ 10 fps with elst media_time=20 => 200ms PTS shift)
        for (i in 0 until 26) {
            val ptsUs = 200_000L + i * 100_000L
            if (HardwareVideoDecoder.shouldAcceptVideoFrame(ptsUs, startUs, endUs, nextSampleUs, collected, maxCount)) {
                collected++
                nextSampleUs = ptsUs + sampleStepUs
            }
        }
        assertEquals(26, collected)
    }
}
