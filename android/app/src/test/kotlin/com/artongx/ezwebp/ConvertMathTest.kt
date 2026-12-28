package com.artongx.ezwebp

import com.artongx.ezwebp.core.ConvertMath
import com.artongx.ezwebp.core.ConvertOptions
import com.artongx.ezwebp.core.CropRect
import com.artongx.ezwebp.core.DiscordTier
import com.artongx.ezwebp.data.LibraryRepository
import com.artongx.ezwebp.data.LibraryRepository.MediaExportBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun discordTier_budgetsAndEffectiveTargetPrecedence() {
        assertEquals(DiscordTier.NONE, DiscordTier.fromKey("unknown"))
        assertEquals(DiscordTier.FREE, DiscordTier.fromKey("free"))
        assertEquals(DiscordTier.NITRO_BASIC, DiscordTier.fromKey("nitro_basic"))
        assertEquals(DiscordTier.NITRO, DiscordTier.fromKey("NITRO"))

        assertNull(DiscordTier.NONE.targetKb)
        assertEquals(19_456, DiscordTier.FREE.targetKb)
        assertEquals(48_640, DiscordTier.NITRO_BASIC.targetKb)
        assertEquals(972_800, DiscordTier.NITRO.targetKb)

        assertTrue(DiscordTier.FREE.targetKb!!.toLong() * 1024L < 20_000_000L)
        assertTrue(DiscordTier.NITRO_BASIC.targetKb!!.toLong() * 1024L < 50_000_000L)
        assertTrue(DiscordTier.NITRO.targetKb!!.toLong() * 1024L < 1_000_000_000L)

        // Default NONE + null custom -> null
        assertNull(ConvertOptions().effectiveTargetKb)
        // Discord tier supplies effective target when custom target is unset
        val freeOpts = ConvertOptions(discordTier = DiscordTier.FREE)
        assertEquals(19_456, freeOpts.effectiveTargetKb)
        assertEquals("20 MB (Non-Nitro)", freeOpts.effectiveTargetLabel)
        // Custom target overrides Discord tier
        val customOpts = ConvertOptions(discordTier = DiscordTier.FREE, targetSizeKb = 2048)
        assertEquals(2048, customOpts.effectiveTargetKb)
        // Clearing custom KB input (0) stays disabled rather than silently reverting to Discord tier
        val clearingOpts = ConvertOptions(discordTier = DiscordTier.FREE, targetSizeKb = 0)
        assertNull(clearingOpts.effectiveTargetKb)
        assertEquals("", clearingOpts.effectiveTargetLabel)
    }

    @Test
    fun detectOriginalMimeAndBucket_mapsCommonExtensions() {
        assertEquals("video/mp4" to MediaExportBucket.VIDEO, LibraryRepository.detectOriginalMimeAndBucket("mp4"))
        assertEquals("video/webm" to MediaExportBucket.VIDEO, LibraryRepository.detectOriginalMimeAndBucket(".WEBM"))
        assertEquals("video/quicktime" to MediaExportBucket.VIDEO, LibraryRepository.detectOriginalMimeAndBucket("mov"))
        assertEquals("image/gif" to MediaExportBucket.IMAGE, LibraryRepository.detectOriginalMimeAndBucket("gif"))
        assertEquals("image/webp" to MediaExportBucket.IMAGE, LibraryRepository.detectOriginalMimeAndBucket("webp"))
        assertEquals("image/png" to MediaExportBucket.IMAGE, LibraryRepository.detectOriginalMimeAndBucket("png"))
        assertEquals("image/jpeg" to MediaExportBucket.IMAGE, LibraryRepository.detectOriginalMimeAndBucket("jpg"))
        assertEquals("application/octet-stream" to MediaExportBucket.DOWNLOAD, LibraryRepository.detectOriginalMimeAndBucket("bin"))
    }

    @Test
    fun timelineHelpers_formatTicksAndMarkBounds() {
        assertEquals("0:00", ConvertMath.formatTimelineTime(0.0, false))
        assertEquals("0:04.2", ConvertMath.formatTimelineTime(4.2, true))
        assertEquals("1:05", ConvertMath.formatTimelineTime(65.0, false))
        assertEquals("1:05.8", ConvertMath.formatTimelineTime(65.8, true))

        assertTrue(ConvertMath.timelineTickInterval(3.0) <= 1.0)
        assertTrue(ConvertMath.timelineTickInterval(16.0) in 2.0..5.0)
        assertTrue(ConvertMath.timelineTickInterval(90.0) in 15.0..30.0)

        // Normal mark start / end inside range
        assertEquals(3.5 to 10.0, ConvertMath.markTrimStart(3.5, 10.0, 12.0))
        assertEquals(2.0 to 8.25, ConvertMath.markTrimEnd(8.25, 2.0, 12.0))

        // Mark start past current end auto-expands end to duration
        assertEquals(9.0 to 12.0, ConvertMath.markTrimStart(9.0, 6.0, 12.0))
        // Mark end before current start auto-pulls start to 0
        assertEquals(0.0 to 2.5, ConvertMath.markTrimEnd(2.5, 5.0, 12.0))
        // Clamps safely at extremes
        assertEquals(11.9 to 12.0, ConvertMath.markTrimStart(12.0, 12.0, 12.0))
        assertEquals(0.0 to 0.1, ConvertMath.markTrimEnd(0.0, 0.0, 12.0))
    }
}
