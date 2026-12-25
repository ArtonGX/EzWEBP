package com.artongx.ezwebp

import com.artongx.ezwebp.core.ConvertMath
import com.artongx.ezwebp.core.CropRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConvertMathTest {
    @Test
    fun normalizeCrop_clampsAndReturnsNullForFullFrame() {
        assertNull(ConvertMath.normalizeCrop(0, 0, 100, 100, 100, 100))
        val c = ConvertMath.normalizeCrop(-5, 10, 500, 40, 100, 100)
        assertEquals(CropRect(0, 10, 100, 40), c)
    }

    @Test
    fun computeTargetDimensions_preservesAspectAndRoundsEven() {
        val (w, h) = ConvertMath.computeTargetDimensions(1000, 500, reqW = 300)
        assertEquals(300, w)
        assertEquals(150, h)

        val (sw, sh) = ConvertMath.computeTargetDimensions(400, 200, scalePercent = 50)
        assertEquals(200, sw)
        assertEquals(100, sh)
    }

    @Test
    fun snapScalePercent_snapsToQuarterMarks() {
        assertEquals(25, ConvertMath.snapScalePercent(26.8f))
        assertEquals(50, ConvertMath.snapScalePercent(48.2f))
        assertEquals(75, ConvertMath.snapScalePercent(77.0f))
        assertEquals(62, ConvertMath.snapScalePercent(62.1f))
    }

    @Test
    fun buildFrameIndices_boomerangGuardsShortClips() {
        // 2 frames -> boomerang does not duplicate
        assertEquals(listOf(0, 1), ConvertMath.buildFrameIndices(2, boomerang = true))
        // 4 frames -> [0, 1, 2, 3, 2, 1]
        assertEquals(listOf(0, 1, 2, 3, 2, 1), ConvertMath.buildFrameIndices(4, boomerang = true))
        // reverse + dropEvery
        assertEquals(listOf(4, 2, 0), ConvertMath.buildFrameIndices(5, dropEvery = 2, reverse = true))
    }
}
