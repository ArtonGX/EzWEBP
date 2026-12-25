package com.artongx.ezwebp

import com.artongx.ezwebp.core.GifEncoder
import com.artongx.ezwebp.core.GifFrameDecoder
import org.junit.Assert.assertEquals
import org.junit.Test

class GifEncoderTest {
    @Test
    fun encodeAndDecodeAnimatedGifRoundTrip() {
        val w = 8
        val h = 8
        val red = 0xFFFF0000.toInt()
        val green = 0xFF00FF00.toInt()
        val blue = 0xFF0000FF.toInt()

        val f1 = IntArray(w * h) { red }
        val f2 = IntArray(w * h) { green }
        val f3 = IntArray(w * h) { blue }

        val bytes = GifEncoder.encode(
            width = w,
            height = h,
            frames = listOf(
                GifEncoder.Frame(f1, 100),
                GifEncoder.Frame(f2, 120),
                GifEncoder.Frame(f3, 80),
            ),
            loopCount = 0,
            maxColors = 64,
        )

        val decoded = GifFrameDecoder.decode(bytes)
        assertEquals(w, decoded.width)
        assertEquals(h, decoded.height)
        assertEquals(3, decoded.frames.size)
        assertEquals(0, decoded.loopCount)
        assertEquals(100, decoded.frames[0].delayMs)
        assertEquals(120, decoded.frames[1].delayMs)
        assertEquals(80, decoded.frames[2].delayMs)
        assertEquals(red, decoded.frames[0].argb[0])
        assertEquals(green, decoded.frames[1].argb[0])
        assertEquals(blue, decoded.frames[2].argb[0])
    }
}
