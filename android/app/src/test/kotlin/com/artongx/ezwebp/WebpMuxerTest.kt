package com.artongx.ezwebp

import com.artongx.ezwebp.core.WebpInspector
import com.artongx.ezwebp.core.WebpMuxer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class WebpMuxerTest {

    /**
     * Builds a minimal synthetic RIFF WEBP single-frame container with a valid VP8L dimension header.
     */
    private fun fakeSingleFrameWebp(w: Int, h: Int): ByteArray {
        val vp8l = ByteArray(10)
        vp8l[0] = 0x2F // VP8L signature byte
        val dims = (w - 1) or ((h - 1) shl 14)
        vp8l[1] = (dims and 0xFF).toByte()
        vp8l[2] = ((dims ushr 8) and 0xFF).toByte()
        vp8l[3] = ((dims ushr 16) and 0xFF).toByte()
        vp8l[4] = ((dims ushr 24) and 0xFF).toByte()

        val body = ByteArrayOutputStream()
        body.write("VP8L".toByteArray(Charsets.US_ASCII))
        body.write(byteArrayOf(vp8l.size.toByte(), 0, 0, 0))
        body.write(vp8l)
        val bodyBytes = body.toByteArray()

        val riff = ByteArrayOutputStream()
        riff.write("RIFF".toByteArray(Charsets.US_ASCII))
        val sizeField = 4 + bodyBytes.size
        riff.write(
            byteArrayOf(
                (sizeField and 0xFF).toByte(),
                ((sizeField ushr 8) and 0xFF).toByte(),
                ((sizeField ushr 16) and 0xFF).toByte(),
                ((sizeField ushr 24) and 0xFF).toByte(),
            ),
        )
        riff.write("WEBP".toByteArray(Charsets.US_ASCII))
        riff.write(bodyBytes)
        return riff.toByteArray()
    }

    @Test
    fun muxAndExtractRoundTrip() {
        val f1 = WebpMuxer.FrameInput(fakeSingleFrameWebp(32, 24), durationMs = 100, width = 32, height = 24)
        val f2 = WebpMuxer.FrameInput(fakeSingleFrameWebp(32, 24), durationMs = 150, width = 32, height = 24)
        val f3 = WebpMuxer.FrameInput(fakeSingleFrameWebp(32, 24), durationMs = 200, width = 32, height = 24)

        val animated = WebpMuxer.muxAnimatedWebp(32, 24, listOf(f1, f2, f3), loopCount = 2)
        val info = WebpInspector.inspect(animated)

        assertTrue(info.isAnimated)
        assertEquals(32, info.width)
        assertEquals(24, info.height)
        assertEquals(3, info.frameCount)
        assertEquals(2, info.loopCount)
        assertEquals(listOf(100, 150, 200), info.durationsMs)

        val (_, extracted) = WebpInspector.extractFrames(animated)
        assertEquals(3, extracted.size)
        assertEquals(150, extracted[1].durationMs)
        // Full-canvas frames should round-trip with dispose-to-background and do-not-blend (flags = 0x03)
        assertTrue(extracted.all { it.disposeToBackground && !it.blendAlpha })
    }
}
