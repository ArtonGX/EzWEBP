package com.artongx.ezwebp.core

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardware-accelerated streaming video frame decoder using [MediaExtractor] + [MediaCodec].
 *
 * Performs a single forward pass instead of seeking from keyframes per frame, skipping
 * un-sampled output buffers with zero CPU conversion cost.
 */
object HardwareVideoDecoder {

    /**
     * Pure-Kotlin BT.601 YUV420 (I420 / NV12 / NV21 / flexible strides) to ARGB_8888 converter
     * with crop and exact 0°/90°/180°/270° rotation applied in a single pass.
     */
    internal fun yuv420ToArgb(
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

                // BT.601 limited-range integer approximation
                val c = yVal - 16
                val d = uVal - 128
                val e = vVal - 128

                val r = ((298 * c + 409 * e + 128) shr 8).coerceIn(0, 255)
                val g = ((298 * c - 100 * d - 208 * e + 128) shr 8).coerceIn(0, 255)
                val b = ((298 * c + 516 * d + 128) shr 8).coerceIn(0, 255)
                val argb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

                val dstIdx = when (rot) {
                    90 -> {
                        val rx = cropHeight - 1 - dy
                        val ry = dx
                        ry * outW + rx
                    }
                    180 -> {
                        val rx = cropWidth - 1 - dx
                        val ry = cropHeight - 1 - dy
                        ry * outW + rx
                    }
                    270 -> {
                        val rx = dy
                        val ry = cropWidth - 1 - dx
                        ry * outW + rx
                    }
                    else -> dy * outW + dx
                }
                out[dstIdx] = argb
            }
        }
        return Triple(out, outW, outH)
    }

    suspend fun decodeFramesStreaming(
        file: File,
        startSec: Double,
        endSec: Double,
        desiredFps: Double,
        maxFrames: Int,
        onProgress: (ConvertProgress) -> Unit,
    ): List<Pair<Bitmap, Int>> {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val collected = mutableListOf<Pair<Bitmap, Int>>()

        try {
            extractor.setDataSource(file.absolutePath)
            var trackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    trackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (trackIndex < 0 || trackFormat == null) return emptyList()

            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return emptyList()
            val rotation = if (trackFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                trackFormat.getInteger(MediaFormat.KEY_ROTATION)
            } else 0

            val clipSec = max(0.1, endSec - startSec)
            val effectiveFps = min(desiredFps.coerceIn(1.0, 30.0), maxFrames / max(0.5, clipSec))
            val expectedCount = max(1, (clipSec * effectiveFps).roundToInt().coerceAtMost(maxFrames))
            val sampleStepUs = ((clipSec * 1_000_000.0) / expectedCount).toLong().coerceAtLeast(16_666L)
            val frameDurMs = max(20, (1000.0 / effectiveFps).roundToInt())
            val startUs = (startSec * 1_000_000.0).toLong().coerceAtLeast(0L)
            val endUs = (endSec * 1_000_000.0).toLong()

            extractor.selectTrack(trackIndex)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            trackFormat.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
            )

            codec = MediaCodec.createDecoderByType(mime).also {
                it.configure(trackFormat, null, null, 0)
                it.start()
            }

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var nextSampleUs = startUs
            val timeoutUs = 10_000L
            var yBuf: ByteArray? = null
            var uBuf: ByteArray? = null
            var vBuf: ByteArray? = null

            while (!outputDone && collected.size < expectedCount) {
                coroutineContext.ensureActive()

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(timeoutUs)
                    if (inIdx >= 0) {
                        val buffer = codec.getInputBuffer(inIdx)
                        if (buffer != null) {
                            val sampleSize = extractor.readSampleData(buffer, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime
                                codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                                // Queue EOS early once well past end timestamp to flush trailing frames
                                if (pts > endUs + 250_000L) {
                                    inputDone = true
                                }
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, timeoutUs)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                    outIdx >= 0 -> {
                        val pts = info.presentationTimeUs
                        val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val shouldSample = !isEos &&
                            info.size > 0 &&
                            pts >= startUs - 5_000L &&
                            pts <= endUs + 5_000L &&
                            pts >= nextSampleUs - 8_000L &&
                            collected.size < expectedCount

                        if (shouldSample) {
                            val image = codec.getOutputImage(outIdx)
                            if (image != null) {
                                try {
                                    if (image.format == ImageFormat.YUV_420_888 && image.planes.size >= 3) {
                                        val planes = image.planes
                                        yBuf = readPlaneBytes(planes[0].buffer, yBuf)
                                        uBuf = readPlaneBytes(planes[1].buffer, uBuf)
                                        vBuf = readPlaneBytes(planes[2].buffer, vBuf)

                                        val crop = image.cropRect
                                        val (pixels, outW, outH) = yuv420ToArgb(
                                            yBytes = yBuf,
                                            yRowStride = planes[0].rowStride,
                                            yPixelStride = planes[0].pixelStride,
                                            uBytes = uBuf,
                                            uRowStride = planes[1].rowStride,
                                            uPixelStride = planes[1].pixelStride,
                                            vBytes = vBuf,
                                            vRowStride = planes[2].rowStride,
                                            vPixelStride = planes[2].pixelStride,
                                            cropLeft = crop.left,
                                            cropTop = crop.top,
                                            cropWidth = crop.width(),
                                            cropHeight = crop.height(),
                                            rotationDegrees = rotation,
                                        )
                                        val bmp = Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
                                        collected += bmp to frameDurMs
                                        nextSampleUs = pts + sampleStepUs
                                        onProgress(
                                            ConvertProgress(
                                                "Extracting video frames (HW)…",
                                                collected.size,
                                                expectedCount,
                                                0.05f + 0.45f * collected.size / expectedCount,
                                            ),
                                        )
                                    }
                                } finally {
                                    image.close()
                                }
                            }
                        }

                        codec.releaseOutputBuffer(outIdx, false)
                        if (isEos || pts > endUs + 50_000L) {
                            outputDone = true
                        }
                    }
                }
            }
            return collected
        } catch (t: Throwable) {
            collected.forEach { (bmp, _) -> if (!bmp.isRecycled) bmp.recycle() }
            throw t
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun readPlaneBytes(buffer: ByteBuffer, reusable: ByteArray?): ByteArray {
        val dup = buffer.duplicate()
        dup.clear()
        val size = dup.remaining()
        val target = if (reusable != null && reusable.size >= size) reusable else ByteArray(size)
        dup.get(target, 0, size)
        return target
    }
}
