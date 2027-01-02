package com.artongx.ezwebp

import com.artongx.ezwebp.core.GifEncoder
import com.artongx.ezwebp.core.HardwareVideoDecoder
import com.artongx.ezwebp.core.WebpInspector
import com.artongx.ezwebp.core.WebpMuxer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerfAndParityTest {

    /** Original scalar reference formula for bit-exact parity verification. */
    private fun referenceYuv420ToArgb(
        yBytes: ByteArray,
        yRowStride: Int,
        yPixelStride: Int,
        uBytes: ByteArray,
        uRowStride: Int,
        uPixelStride: Int,
        vBytes: ByteArray,
        vRowStride: Int,
        vPixelStride: Int,
        cropLeft: Int,
        cropTop: Int,
        cropWidth: Int,
        cropHeight: Int,
        rotationDegrees: Int,
    ): Triple<IntArray, Int, Int> {
        val rot = ((rotationDegrees % 360) + 360) % 360
        val outW = if (rot == 90 || rot == 270) cropHeight else cropWidth
        val outH = if (rot == 90 || rot == 270) cropWidth else cropHeight
        val out = IntArray(outW * outH)
        for (dy in 0 until cropHeight) {
            val sy = cropTop + dy
            val yRowOff = sy * yRowStride
            val uvRow = sy ushr 1
            val uRowOff = uvRow * uRowStride
            val vRowOff = uvRow * vRowStride
            for (dx in 0 until cropWidth) {
                val sx = cropLeft + dx
                val uvCol = sx ushr 1
                val yIdx = yRowOff + sx * yPixelStride
                val uIdx = uRowOff + uvCol * uPixelStride
                val vIdx = vRowOff + uvCol * vPixelStride
                val yVal = if (yIdx in yBytes.indices) (yBytes[yIdx].toInt() and 0xFF) else 16
                val uVal = if (uIdx in uBytes.indices) (uBytes[uIdx].toInt() and 0xFF) else 128
                val vVal = if (vIdx in vBytes.indices) (vBytes[vIdx].toInt() and 0xFF) else 128
                val c = yVal - 16
                val d = uVal - 128
                val e = vVal - 128
                val r = ((298 * c + 409 * e + 128) shr 8).coerceIn(0, 255)
                val g = ((298 * c - 100 * d - 208 * e + 128) shr 8).coerceIn(0, 255)
                val b = ((298 * c + 516 * d + 128) shr 8).coerceIn(0, 255)
                val argb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                val dstIdx = when (rot) {
                    90 -> dx * outW + (cropHeight - 1 - dy)
                    180 -> (cropHeight - 1 - dy) * outW + (cropWidth - 1 - dx)
                    270 -> (cropWidth - 1 - dx) * outW + dy
                    else -> dy * outW + dx
                }
                out[dstIdx] = argb
            }
        }
        return Triple(out, outW, outH)
    }

    @Test
    fun yuv420ToArgbIsBitExactAcrossRotationsStridesAndOddCrops() {
        val w = 37
        val h = 29
        val yStride = 48
        val uvRowStride = 24
        val y = ByteArray(yStride * h) { ((it * 31 + 17) and 0xFF).toByte() }
        val u = ByteArray(uvRowStride * ((h + 1) / 2)) { ((it * 19 + 53) and 0xFF).toByte() }
        val v = ByteArray(uvRowStride * ((h + 1) / 2)) { ((it * 43 + 97) and 0xFF).toByte() }

        // Test both even and odd crop origins/dimensions across all 4 rotations
        val crops = listOf(
            intArrayOf(0, 0, w, h),
            intArrayOf(1, 1, 31, 23),
            intArrayOf(2, 3, 28, 22),
        )
        for (crop in crops) {
            for (rot in listOf(0, 90, 180, 270)) {
                val expected = referenceYuv420ToArgb(
                    y, yStride, 1, u, uvRowStride, 1, v, uvRowStride, 1,
                    crop[0], crop[1], crop[2], crop[3], rot,
                )
                val actual = HardwareVideoDecoder.yuv420ToArgb(
                    y, yStride, 1, u, uvRowStride, 1, v, uvRowStride, 1,
                    crop[0], crop[1], crop[2], crop[3], rot,
                )
                assertEquals("width mismatch rot=$rot", expected.second, actual.second)
                assertEquals("height mismatch rot=$rot", expected.third, actual.third)
                assertArrayEquals("pixel mismatch rot=$rot crop=${crop.toList()}", expected.first, actual.first)
            }
        }

        // Also test NV12 interleaved UV (pixelStride = 2)
        val nv12 = ByteArray(yStride * ((h + 1) / 2)) { ((it * 29 + 11) and 0xFF).toByte() }
        val vSlice = nv12.copyOfRange(1, nv12.size)
        val expNv = referenceYuv420ToArgb(y, yStride, 1, nv12, yStride, 2, vSlice, yStride, 2, 1, 1, 33, 25, 0)
        val actNv = HardwareVideoDecoder.yuv420ToArgb(y, yStride, 1, nv12, yStride, 2, vSlice, yStride, 2, 1, 1, 33, 25, 0)
        assertArrayEquals(expNv.first, actNv.first)
    }

    @Test
    fun zeroCopyWebpMuxerMatchesInspector() {
        // Minimal valid RIFF WebP with synthetic VP8 payload (odd byte length tests padding!)
        fun makeFakeSingle(payloadLen: Int, fill: Byte): ByteArray {
            val pad = payloadLen and 1
            val riffSize = 4 + 8 + payloadLen + pad
            val buf = ByteArray(8 + riffSize)
            "RIFF".toByteArray().copyInto(buf, 0)
            buf[4] = (riffSize and 0xFF).toByte()
            buf[5] = ((riffSize ushr 8) and 0xFF).toByte()
            buf[6] = ((riffSize ushr 16) and 0xFF).toByte()
            buf[7] = ((riffSize ushr 24) and 0xFF).toByte()
            "WEBP".toByteArray().copyInto(buf, 8)
            "VP8 ".toByteArray().copyInto(buf, 12)
            buf[16] = (payloadLen and 0xFF).toByte()
            buf[17] = ((payloadLen ushr 8) and 0xFF).toByte()
            buf[18] = ((payloadLen ushr 16) and 0xFF).toByte()
            buf[19] = ((payloadLen ushr 24) and 0xFF).toByte()
            for (i in 0 until payloadLen) buf[20 + i] = fill
            return buf
        }

        val frames = (0 until 50).map { i ->
            WebpMuxer.FrameInput(
                singleFrameWebp = makeFakeSingle(1024 + (i % 2), i.toByte()),
                durationMs = 40 + i,
                width = 640,
                height = 360,
            )
        }

        val t0 = System.nanoTime()
        val muxed = WebpMuxer.muxAnimatedWebp(640, 360, frames, loopCount = 3)
        val ms = (System.nanoTime() - t0) / 1e6
        val info = WebpInspector.inspect(muxed)
        assertTrue(info.isAnimated)
        assertEquals(640, info.width)
        assertEquals(360, info.height)
        assertEquals(50, info.frameCount)
        assertEquals(3, info.loopCount)
        assertEquals(40, info.durationsMs.first())
        assertEquals(89, info.durationsMs.last())
        println("[JVM] WebpMuxer.muxAnimatedWebp(50f): ${"%.3f".format(ms)} ms | ${muxed.size / 1024} KB")
    }

    @Test
    fun benchmarkYuv1080pAndGifEncoder() {
        val w = 1920
        val h = 1080
        val y = ByteArray(w * h) { (it and 0xFF).toByte() }
        val u = ByteArray((w / 2) * (h / 2)) { ((it * 3) and 0xFF).toByte() }
        val v = ByteArray((w / 2) * (h / 2)) { ((it * 5) and 0xFF).toByte() }

        // Warmup
        val buf = HardwareVideoDecoder.yuv420ToArgbInto(y, w, 1, u, w / 2, 1, v, w / 2, 1, 0, 0, w, h, 0, null).first
        var sumNs = 0L
        repeat(5) {
            val t0 = System.nanoTime()
            HardwareVideoDecoder.yuv420ToArgbInto(y, w, 1, u, w / 2, 1, v, w / 2, 1, 0, 0, w, h, 0, buf)
            sumNs += System.nanoTime() - t0
        }
        val avgMs = (sumNs / 5.0) / 1e6
        println("[JVM] HardwareVideoDecoder.yuv420ToArgbInto(1920x1080, 0deg): ${"%.2f".format(avgMs)} ms/frame")

        val gw = 240
        val gh = 160
        val gifFrames = (0 until 16).map { fi ->
            val px = IntArray(gw * gh) { idx ->
                val x = idx % gw
                val r = ((x + fi * 12) and 0xFF)
                val g = ((idx / gw) and 0xFF)
                val b = ((fi * 23) and 0xFF)
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            GifEncoder.Frame(px, 50)
        }
        val tg0 = System.nanoTime()
        val gifBytes = GifEncoder.encode(gw, gh, gifFrames, loopCount = 0, maxColors = 128)
        val gifMs = (System.nanoTime() - tg0) / 1e6
        assertTrue(gifBytes.size > 100 && String(gifBytes, 0, 6) == "GIF89a")
        println("[JVM] GifEncoder.encode(16f 240x160): ${"%.1f".format(gifMs)} ms | ${gifBytes.size / 1024} KB")
    }
}
