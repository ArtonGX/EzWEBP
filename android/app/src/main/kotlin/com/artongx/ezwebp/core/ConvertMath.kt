package com.artongx.ezwebp.core

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class OutputFormat(val ext: String, val label: String, val mimeType: String) {
    WEBP("webp", "WebP", "image/webp"),
    GIF("gif", "GIF", "image/gif"),
}

enum class EffortLevel(val label: String, val qualityBias: Int) {
    FAST("Fast", -2),
    BALANCED("Balanced", 0),
    MAX("Max", 2),
}

enum class DiscordTier(
    val key: String,
    val label: String,
    val shortLabel: String,
    val limitLabel: String,
    val targetKb: Int?,
    val description: String,
) {
    NONE("none", "No limit", "Off", "Off", null, "Don't cap output file size by default"),
    FREE("free", "Non-Nitro", "Free", "20 MB", 19_456, "Auto-optimizes to fit Discord's 20 MB free upload limit"),
    NITRO_BASIC("nitro_basic", "Nitro Basic", "Basic", "50 MB", 48_640, "Auto-optimizes to fit Nitro Basic's 50 MB upload limit"),
    NITRO("nitro", "Full Nitro", "Nitro", "1 GB", 972_800, "Up to 1 GB uploads — keeps full quality unless huge");

    companion object {
        fun fromKey(key: String?): DiscordTier =
            entries.firstOrNull { it.key == key?.lowercase()?.trim() } ?: NONE
    }
}

enum class OptimizePreset(
    val label: String,
    val quality: Int,
    val fps: Int?,
    val effort: EffortLevel,
    val maxWidth: Int?,
) {
    CRISP("Crisp", 88, null, EffortLevel.BALANCED, null),
    BALANCED("Balanced", 75, 15, EffortLevel.BALANCED, 720),
    SMALL("Small", 58, 12, EffortLevel.BALANCED, 480),
    TINY("Tiny", 40, 10, EffortLevel.MAX, 360),
}

enum class MediaKind {
    VIDEO,
    ANIMATED_WEBP,
    ANIMATED_GIF,
    STATIC_IMAGE,
    IMAGE_SEQUENCE,
}

data class CropRect(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)

data class MediaInfo(
    val path: String,
    val name: String,
    val kind: MediaKind,
    val width: Int,
    val height: Int,
    val fps: Double,
    val durationSec: Double,
    val frameCount: Int,
    val fileSizeBytes: Long,
    val isAnimated: Boolean,
)

data class ConvertOptions(
    val outputFormat: OutputFormat = OutputFormat.WEBP,
    val quality: Int = 75,
    val lossless: Boolean = false,
    val effort: EffortLevel = EffortLevel.BALANCED,
    val targetWidth: Int? = null,
    val targetHeight: Int? = null,
    val scalePercent: Int = 100,
    val keepAspect: Boolean = true,
    val fps: Int? = null,
    val dropEvery: Int = 0, // 0 = off, 2 = drop every 2nd frame, etc.
    val trimStartSec: Double = 0.0,
    val trimEndSec: Double? = null,
    val speed: Double = 1.0,
    val loopCount: Int = 0, // 0 = infinite
    val reverse: Boolean = false,
    val boomerang: Boolean = false,
    val discordTier: DiscordTier = DiscordTier.NONE,
    val targetSizeKb: Int? = null,
    val targetLabel: String = "",
    val crop: CropRect? = null,
    val gifColors: Int = 128,
) {
    val effectiveTargetKb: Int?
        get() = if (targetSizeKb != null) targetSizeKb.takeIf { it > 0 } else discordTier.targetKb

    val effectiveTargetLabel: String
        get() = when {
            targetLabel.isNotBlank() -> targetLabel
            targetSizeKb != null -> if (targetSizeKb > 0) ConvertMath.formatFileSize(targetSizeKb.toLong() * 1024L) else ""
            discordTier != DiscordTier.NONE -> "${discordTier.limitLabel} (${discordTier.label})"
            else -> ""
        }
}

data class ConvertProgress(
    val stage: String,
    val currentFrame: Int = 0,
    val totalFrames: Int = 0,
    val fraction: Float = 0f,
)

data class ConvertResult(
    val outputPath: String,
    val outputFormat: OutputFormat,
    val width: Int,
    val height: Int,
    val frameCount: Int,
    val fps: Double,
    val durationSec: Double,
    val fileSizeBytes: Long,
    val originalSizeBytes: Long,
    val usedQuality: Int,
    val targetMet: Boolean,
) {
    val savingsPercent: Int
        get() {
            if (originalSizeBytes <= 0L) return 0
            return (((originalSizeBytes - fileSizeBytes).toDouble() / originalSizeBytes) * 100.0)
                .roundToInt()
        }
}

object ConvertMath {
    val SNAP_TARGETS = intArrayOf(25, 50, 75)

    fun normalizeCrop(
        cropX: Int?,
        cropY: Int?,
        cropW: Int?,
        cropH: Int?,
        srcW: Int,
        srcH: Int,
    ): CropRect? {
        if (srcW <= 0 || srcH <= 0) return null
        if (cropX == null || cropY == null || cropW == null || cropH == null) return null
        val x = cropX.coerceIn(0, srcW - 1)
        val y = cropY.coerceIn(0, srcH - 1)
        val w = cropW.coerceIn(1, srcW - x)
        val h = cropH.coerceIn(1, srcH - y)
        if (x == 0 && y == 0 && w == srcW && h == srcH) return null
        return CropRect(x, y, w, h)
    }

    fun computeTargetDimensions(
        srcW: Int,
        srcH: Int,
        reqW: Int? = null,
        reqH: Int? = null,
        keepAspect: Boolean = true,
        scalePercent: Int = 100,
    ): Pair<Int, Int> {
        val safeSrcW = max(1, srcW)
        val safeSrcH = max(1, srcH)

        if (reqW == null && reqH == null) {
            val pct = scalePercent.coerceIn(10, 200)
            val w = max(2, evenRound((safeSrcW * pct) / 100.0))
            val h = max(2, evenRound((safeSrcH * pct) / 100.0))
            return w to h
        }

        return if (keepAspect) {
            when {
                reqW != null && reqH == null -> {
                    val w = max(2, evenRound(reqW.toDouble()))
                    val h = max(2, evenRound(safeSrcH.toDouble() * w / safeSrcW))
                    w to h
                }
                reqW == null && reqH != null -> {
                    val h = max(2, evenRound(reqH.toDouble()))
                    val w = max(2, evenRound(safeSrcW.toDouble() * h / safeSrcH))
                    w to h
                }
                else -> {
                    val targetW = max(2, reqW!!)
                    val targetH = max(2, reqH!!)
                    val ratio = min(targetW.toDouble() / safeSrcW, targetH.toDouble() / safeSrcH)
                    max(2, evenRound(safeSrcW * ratio)) to max(2, evenRound(safeSrcH * ratio))
                }
            }
        } else {
            val w = max(2, evenRound((reqW ?: safeSrcW).toDouble()))
            val h = max(2, evenRound((reqH ?: safeSrcH).toDouble()))
            w to h
        }
    }

    fun snapScalePercent(
        rawPercent: Float,
        targets: IntArray = SNAP_TARGETS,
        threshold: Float = 3.5f,
    ): Int {
        val clamped = rawPercent.coerceIn(10f, 100f)
        for (target in targets) {
            if (kotlin.math.abs(clamped - target) <= threshold) {
                return target
            }
        }
        return clamped.roundToInt()
    }

    /**
     * Computes final frame index order after trim, frame-skip, reverse, and boomerang.
     * Guards short clips (< 3 frames) so boomerang never produces awkward duplicates.
     */
    fun buildFrameIndices(
        totalFrames: Int,
        trimStartIdx: Int = 0,
        trimEndIdx: Int = totalFrames - 1,
        dropEvery: Int = 0,
        reverse: Boolean = false,
        boomerang: Boolean = false,
    ): List<Int> {
        if (totalFrames <= 0) return emptyList()
        val start = trimStartIdx.coerceIn(0, totalFrames - 1)
        val end = trimEndIdx.coerceIn(start, totalFrames - 1)

        var indices = (start..end).toList()

        if (dropEvery >= 2) {
            indices = indices.filterIndexed { idx, _ -> (idx + 1) % dropEvery != 0 }
            if (indices.isEmpty()) indices = listOf(start)
        }

        if (reverse) {
            indices = indices.asReversed()
        }

        if (boomerang && indices.size >= 3) {
            val middleReversed = indices.subList(1, indices.size - 1).asReversed()
            indices = indices + middleReversed
        }

        return indices
    }

    fun clampCropToAspect(
        current: CropRect,
        srcW: Int,
        srcH: Int,
        aspectRatio: Float?,
    ): CropRect {
        if (aspectRatio == null || aspectRatio <= 0f || srcW <= 0 || srcH <= 0) {
            return CropRect(
                x = current.x.coerceIn(0, max(0, srcW - 1)),
                y = current.y.coerceIn(0, max(0, srcH - 1)),
                width = current.width.coerceIn(1, srcW),
                height = current.height.coerceIn(1, srcH),
            )
        }
        var w = current.width.coerceIn(1, srcW).toFloat()
        var h = w / aspectRatio
        if (h > srcH) {
            h = srcH.toFloat()
            w = h * aspectRatio
        }
        if (w > srcW) {
            w = srcW.toFloat()
            h = w / aspectRatio
        }
        val finalW = w.roundToInt().coerceIn(1, srcW)
        val finalH = h.roundToInt().coerceIn(1, srcH)
        val cx = current.x + current.width / 2f
        val cy = current.y + current.height / 2f
        val x = (cx - finalW / 2f).roundToInt().coerceIn(0, srcW - finalW)
        val y = (cy - finalH / 2f).roundToInt().coerceIn(0, srcH - finalH)
        return CropRect(x, y, finalW, finalH)
    }

    private fun evenRound(value: Double): Int {
        val r = value.roundToInt()
        if (r <= 2) return 2
        return if (r % 2 == 1) r + 1 else r
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.2f MB", mb)
    }

    fun formatDuration(sec: Double): String {
        val clamped = max(0.0, sec)
        if (clamped < 60.0) return String.format(Locale.US, "%.1fs", clamped)
        val total = clamped.roundToInt()
        val m = total / 60
        val s = total % 60
        return String.format(Locale.US, "%d:%02d", m, s)
    }

    fun formatTimelineTime(sec: Double, showTenths: Boolean = false): String {
        val safe = max(0.0, sec)
        val totalTenths = (safe * 10.0).roundToInt()
        val wholeSec = if (showTenths) totalTenths / 10 else safe.roundToInt()
        val tenths = totalTenths % 10
        val mins = wholeSec / 60
        val rem = wholeSec % 60
        return if (showTenths) {
            String.format(Locale.US, "%d:%02d.%d", mins, rem, tenths)
        } else {
            String.format(Locale.US, "%d:%02d", mins, rem)
        }
    }

    fun timelineTickInterval(durationSec: Double): Double {
        val dur = max(0.5, durationSec)
        val steps = doubleArrayOf(0.5, 1.0, 2.0, 5.0, 10.0, 15.0, 30.0, 60.0, 120.0, 300.0)
        for (step in steps) {
            if (dur / step <= 6.0) return step
        }
        return 600.0
    }

    fun markTrimStart(
        playheadSec: Double,
        currentEndSec: Double,
        durationSec: Double,
    ): Pair<Double, Double> {
        val dur = max(0.1, durationSec)
        val s = ((playheadSec * 100.0).roundToInt() / 100.0).coerceIn(0.0, max(0.0, dur - 0.1))
        val e = if (s >= currentEndSec - 0.1) dur else currentEndSec.coerceIn(s + 0.1, dur)
        return s to e
    }

    fun markTrimEnd(
        playheadSec: Double,
        currentStartSec: Double,
        durationSec: Double,
    ): Pair<Double, Double> {
        val dur = max(0.1, durationSec)
        val e = ((playheadSec * 100.0).roundToInt() / 100.0).coerceIn(min(dur, 0.1), dur)
        val s = if (e <= currentStartSec + 0.1) 0.0 else currentStartSec.coerceIn(0.0, max(0.0, e - 0.1))
        return s to e
    }

    fun formatFps(fps: Double): String {
        if (fps <= 0.0) return "—"
        return if (kotlin.math.abs(fps - fps.roundToInt()) < 0.05) {
            fps.roundToInt().toString()
        } else {
            String.format(Locale.US, "%.1f", fps)
        }
    }
}
