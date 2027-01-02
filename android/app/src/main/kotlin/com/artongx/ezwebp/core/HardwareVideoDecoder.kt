package com.artongx.ezwebp.core

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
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

    private const val COLOR_FMT_YUV420_PLANAR = 19
    private const val COLOR_FMT_YUV420_SEMIPLANAR = 21

    /**
     * Pure-Kotlin BT.601 YUV420 (I420 / NV12 / NV21 / flexible strides) to ARGB_8888 converter
     * with crop and exact 0°/90°/180°/270° rotation applied in a single pass.
     *
     * Processes 2x2 pixel quads (computing U/V chroma terms once per 4 pixels instead of 4x),
     * clamps bounds once outside the loop, and specializes each rotation angle to eliminate
     * per-pixel branching. Produces bit-exact output matching the scalar formula.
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
    ): Triple<IntArray, Int, Int> = yuv420ToArgbInto(
        yBytes, yRowStride, yPixelStride,
        uBytes, uRowStride, uPixelStride,
        vBytes, vRowStride, vPixelStride,
        cropLeft, cropTop, cropWidth, cropHeight,
        rotationDegrees,
        reusableOut = null,
    )

    internal fun yuv420ToArgbInto(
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
        reusableOut: IntArray?,
    ): Triple<IntArray, Int, Int> {
        val rot = ((rotationDegrees % 360) + 360) % 360
        val outW = if (rot == 90 || rot == 270) cropHeight else cropWidth
        val outH = if (rot == 90 || rot == 270) cropWidth else cropHeight
        val needed = outW * outH
        val out = if (reusableOut != null && reusableOut.size >= needed) reusableOut else IntArray(needed)

        val yLen = yBytes.size
        val uLen = uBytes.size
        val vLen = vBytes.size

        fun clampByte(v: Int): Int = if (v < 0) 0 else if (v > 255) 255 else v

        fun packPixel(yVal: Int, rChroma: Int, gChroma: Int, bChroma: Int): Int {
            val luma = 298 * (yVal - 16) + 128
            val r = clampByte((luma + rChroma) shr 8)
            val g = clampByte((luma + gChroma) shr 8)
            val b = clampByte((luma + bChroma) shr 8)
            return -0x1000000 or (r shl 16) or (g shl 8) or b
        }

        val yStep = yPixelStride
        val fastPathContiguousY = yStep == 1

        // Helper writes one pixel at (dx, dy) using the pre-specialized rotation index.
        // Specialized inner loops avoid per-pixel `when (rot)` branching.
        when (rot) {
            0 -> {
                var dy = 0
                while (dy < cropHeight) {
                    val sy = cropTop + dy
                    val yRowOff = sy * yRowStride + cropLeft * yStep
                    val uvRow = sy ushr 1
                    val uRowOff = uvRow * uRowStride
                    val vRowOff = uvRow * vRowStride
                    val dstRow = dy * outW
                    var dx = 0
                    while (dx < cropWidth) {
                        val uvCol = (cropLeft + dx) ushr 1
                        val uIdx = uRowOff + uvCol * uPixelStride
                        val vIdx = vRowOff + uvCol * vPixelStride
                        val d = (if (uIdx in 0 until uLen) (uBytes[uIdx].toInt() and 0xFF) else 128) - 128
                        val e = (if (vIdx in 0 until vLen) (vBytes[vIdx].toInt() and 0xFF) else 128) - 128
                        val rChroma = 409 * e
                        val gChroma = -100 * d - 208 * e
                        val bChroma = 516 * d

                        val yIdx0 = yRowOff + dx * yStep
                        val y0 = if (yIdx0 in 0 until yLen) (yBytes[yIdx0].toInt() and 0xFF) else 16
                        out[dstRow + dx] = packPixel(y0, rChroma, gChroma, bChroma)

                        // Reuse chroma for the horizontally adjacent pixel if it shares the same chroma sample
                        val dx1 = dx + 1
                        if (dx1 < cropWidth && (((cropLeft + dx1) ushr 1) == uvCol)) {
                            val yIdx1 = if (fastPathContiguousY) yIdx0 + 1 else yIdx0 + yStep
                            val y1 = if (yIdx1 in 0 until yLen) (yBytes[yIdx1].toInt() and 0xFF) else 16
                            out[dstRow + dx1] = packPixel(y1, rChroma, gChroma, bChroma)
                            // Reuse chroma for the row directly below when both share uvRow
                            val dy1 = dy + 1
                            if (dy1 < cropHeight && (((cropTop + dy1) ushr 1) == uvRow)) {
                                val yRow1 = yRowOff + yRowStride
                                val dstRow1 = dstRow + outW
                                val y2Idx = yRow1 + dx * yStep
                                val y3Idx = if (fastPathContiguousY) y2Idx + 1 else y2Idx + yStep
                                val y2 = if (y2Idx in 0 until yLen) (yBytes[y2Idx].toInt() and 0xFF) else 16
                                val y3 = if (y3Idx in 0 until yLen) (yBytes[y3Idx].toInt() and 0xFF) else 16
                                out[dstRow1 + dx] = packPixel(y2, rChroma, gChroma, bChroma)
                                out[dstRow1 + dx1] = packPixel(y3, rChroma, gChroma, bChroma)
                            }
                            dx += 2
                        } else {
                            val dy1 = dy + 1
                            if (dy1 < cropHeight && (((cropTop + dy1) ushr 1) == uvRow)) {
                                val y2Idx = yIdx0 + yRowStride
                                val y2 = if (y2Idx in 0 until yLen) (yBytes[y2Idx].toInt() and 0xFF) else 16
                                out[dstRow + outW + dx] = packPixel(y2, rChroma, gChroma, bChroma)
                            }
                            dx += 1
                        }
                    }
                    // If we wrote the paired row (dy+1), skip it; otherwise advance by 1
                    val nextUvRow = if (dy + 1 < cropHeight) ((cropTop + dy + 1) ushr 1) else -1
                    dy += if (nextUvRow == uvRow) 2 else 1
                }
            }
            90 -> {
                for (dy in 0 until cropHeight) {
                    val sy = cropTop + dy
                    val yRowOff = sy * yRowStride + cropLeft * yStep
                    val uvRow = sy ushr 1
                    val uRowOff = uvRow * uRowStride
                    val vRowOff = uvRow * vRowStride
                    val rx = cropHeight - 1 - dy
                    for (dx in 0 until cropWidth) {
                        val uvCol = (cropLeft + dx) ushr 1
                        val uIdx = uRowOff + uvCol * uPixelStride
                        val vIdx = vRowOff + uvCol * vPixelStride
                        val d = (if (uIdx in 0 until uLen) (uBytes[uIdx].toInt() and 0xFF) else 128) - 128
                        val e = (if (vIdx in 0 until vLen) (vBytes[vIdx].toInt() and 0xFF) else 128) - 128
                        val yIdx = yRowOff + dx * yStep
                        val yVal = if (yIdx in 0 until yLen) (yBytes[yIdx].toInt() and 0xFF) else 16
                        out[dx * outW + rx] = packPixel(yVal, 409 * e, -100 * d - 208 * e, 516 * d)
                    }
                }
            }
            180 -> {
                for (dy in 0 until cropHeight) {
                    val sy = cropTop + dy
                    val yRowOff = sy * yRowStride + cropLeft * yStep
                    val uvRow = sy ushr 1
                    val uRowOff = uvRow * uRowStride
                    val vRowOff = uvRow * vRowStride
                    val dstRow = (cropHeight - 1 - dy) * outW
                    for (dx in 0 until cropWidth) {
                        val uvCol = (cropLeft + dx) ushr 1
                        val uIdx = uRowOff + uvCol * uPixelStride
                        val vIdx = vRowOff + uvCol * vPixelStride
                        val d = (if (uIdx in 0 until uLen) (uBytes[uIdx].toInt() and 0xFF) else 128) - 128
                        val e = (if (vIdx in 0 until vLen) (vBytes[vIdx].toInt() and 0xFF) else 128) - 128
                        val yIdx = yRowOff + dx * yStep
                        val yVal = if (yIdx in 0 until yLen) (yBytes[yIdx].toInt() and 0xFF) else 16
                        out[dstRow + (cropWidth - 1 - dx)] = packPixel(yVal, 409 * e, -100 * d - 208 * e, 516 * d)
                    }
                }
            }
            else -> { // 270
                for (dy in 0 until cropHeight) {
                    val sy = cropTop + dy
                    val yRowOff = sy * yRowStride + cropLeft * yStep
                    val uvRow = sy ushr 1
                    val uRowOff = uvRow * uRowStride
                    val vRowOff = uvRow * vRowStride
                    for (dx in 0 until cropWidth) {
                        val uvCol = (cropLeft + dx) ushr 1
                        val uIdx = uRowOff + uvCol * uPixelStride
                        val vIdx = vRowOff + uvCol * vPixelStride
                        val d = (if (uIdx in 0 until uLen) (uBytes[uIdx].toInt() and 0xFF) else 128) - 128
                        val e = (if (vIdx in 0 until vLen) (vBytes[vIdx].toInt() and 0xFF) else 128) - 128
                        val yIdx = yRowOff + dx * yStep
                        val yVal = if (yIdx in 0 until yLen) (yBytes[yIdx].toInt() and 0xFF) else 16
                        out[(cropWidth - 1 - dx) * outW + dy] = packPixel(yVal, 409 * e, -100 * d - 208 * e, 516 * d)
                    }
                }
            }
        }
        return Triple(out, outW, outH)
    }

    /**
     * Determines whether a decoded video frame should be sampled, tolerating MP4 edit-list (`elst`)
     * PTS shifts (e.g. X / Twitter GIF MP4s whose first frame starts at 200ms).
     */
    internal fun shouldAcceptVideoFrame(
        ptsUs: Long,
        startUs: Long,
        endUs: Long,
        nextSampleUs: Long,
        collectedCount: Int,
        maxCount: Int,
    ): Boolean {
        if (collectedCount >= maxCount) return false
        if (ptsUs < startUs - 250_000L || ptsUs > endUs + 400_000L) return false
        if (collectedCount == 0) return true
        return ptsUs >= nextSampleUs - 8_000L
    }

    private fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
        val name = info.name.lowercase()
        val isKnownSw = name.startsWith("c2.android.") || name.startsWith("omx.google.")
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isSoftwareOnly || isKnownSw
        } else {
            isKnownSw
        }
    }

    private fun createDecoder(mime: String, preferSoftware: Boolean): Pair<MediaCodec, Boolean>? {
        val flexColor = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        if (preferSoftware) {
            val infos = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }
                .getOrNull() ?: return null
            val swInfo = infos.firstOrNull { info ->
                !info.isEncoder &&
                    isSoftwareCodec(info) &&
                    info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            } ?: return null
            val supportsFlex = runCatching {
                swInfo.getCapabilitiesForType(mime).colorFormats.contains(flexColor)
            }.getOrDefault(false)
            val codec = MediaCodec.createByCodecName(swInfo.name)
            return codec to supportsFlex
        }

        val codec = runCatching { MediaCodec.createDecoderByType(mime) }.getOrNull() ?: return null
        val supportsFlex = runCatching {
            codec.codecInfo.getCapabilitiesForType(mime).colorFormats.contains(flexColor)
        }.getOrDefault(false)
        return codec to supportsFlex
    }

    suspend fun decodeFirstFrame(file: File): Bitmap? {
        for (preferSw in listOf(false, true)) {
            val result = runCatching {
                decodeFramesStreaming(
                    file = file,
                    startSec = 0.0,
                    endSec = 2.0,
                    desiredFps = 2.0,
                    maxFrames = 1,
                    onProgress = {},
                    preferSoftware = preferSw,
                )
            }.getOrNull()
            val first = result?.firstOrNull()?.first
            if (first != null && !first.isRecycled) return first
        }
        for (preferSw in listOf(true, false)) {
            val result = runCatching {
                decodeFramesViaMp4Demuxer(
                    file = file,
                    startSec = 0.0,
                    endSec = 2.0,
                    desiredFps = 2.0,
                    maxFrames = 1,
                    onProgress = {},
                    preferSoftware = preferSw,
                )
            }.getOrNull()
            val first = result?.firstOrNull()?.first
            if (first != null && !first.isRecycled) return first
        }
        return null
    }

    private class YuvScratch {
        var y: ByteArray? = null
        var u: ByteArray? = null
        var v: ByteArray? = null
        var argb: IntArray? = null
    }

    private fun decodeOutputToBitmap(
        codec: MediaCodec,
        outIdx: Int,
        info: MediaCodec.BufferInfo,
        rotation: Int,
        scratch: YuvScratch,
    ): Bitmap? {
        val image = runCatching { codec.getOutputImage(outIdx) }.getOrNull()
        if (image != null) {
            try {
                if (image.format == ImageFormat.YUV_420_888 && image.planes.size >= 3) {
                    val planes = image.planes
                    val yBuf = readPlaneBytes(planes[0].buffer, scratch.y).also { scratch.y = it }
                    val uBuf = readPlaneBytes(planes[1].buffer, scratch.u).also { scratch.u = it }
                    val vBuf = readPlaneBytes(planes[2].buffer, scratch.v).also { scratch.v = it }
                    val crop = image.cropRect
                    val (pixels, outW, outH) = yuv420ToArgbInto(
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
                        reusableOut = scratch.argb,
                    )
                    scratch.argb = pixels
                    return Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).apply {
                        setPixels(pixels, 0, outW, 0, 0, outW, outH)
                    }
                }
            } finally {
                image.close()
            }
        }

        // Fallback: raw ByteBuffer YUV420 (I420 planar or NV12 semi-planar)
        val outBuf = runCatching { codec.getOutputBuffer(outIdx) }.getOrNull() ?: return null
        val fmt = runCatching { codec.outputFormat }.getOrNull() ?: return null
        val width = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else return null
        val height = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else return null
        val stride = if (fmt.containsKey(MediaFormat.KEY_STRIDE)) fmt.getInteger(MediaFormat.KEY_STRIDE).coerceAtLeast(width) else width
        val sliceH = if (fmt.containsKey(MediaFormat.KEY_SLICE_HEIGHT)) fmt.getInteger(MediaFormat.KEY_SLICE_HEIGHT).coerceAtLeast(height) else height
        val cropL = if (fmt.containsKey("crop-left")) fmt.getInteger("crop-left") else 0
        val cropT = if (fmt.containsKey("crop-top")) fmt.getInteger("crop-top") else 0
        val cropR = if (fmt.containsKey("crop-right")) fmt.getInteger("crop-right") else (width - 1)
        val cropB = if (fmt.containsKey("crop-bottom")) fmt.getInteger("crop-bottom") else (height - 1)
        val cropW = (cropR - cropL + 1).coerceIn(1, width - cropL.coerceIn(0, width - 1))
        val cropH = (cropB - cropT + 1).coerceIn(1, height - cropT.coerceIn(0, height - 1))
        val colorFmt = if (fmt.containsKey(MediaFormat.KEY_COLOR_FORMAT)) fmt.getInteger(MediaFormat.KEY_COLOR_FORMAT) else COLOR_FMT_YUV420_SEMIPLANAR

        val dup = outBuf.duplicate()
        dup.position(info.offset)
        dup.limit((info.offset + info.size).coerceAtMost(dup.capacity()))
        val rawSize = dup.remaining()
        val yPlaneSize = stride * sliceH
        if (rawSize < yPlaneSize + (stride * sliceH) / 2) return null
        val full = ByteArray(rawSize)
        dup.get(full, 0, rawSize)

        val isPlanar = colorFmt == COLOR_FMT_YUV420_PLANAR
        val yBytes = full
        val uBytes: ByteArray
        val vBytes: ByteArray
        val uvRowStride: Int
        val uvPixelStride: Int
        if (isPlanar) {
            val uvSize = (stride / 2) * (sliceH / 2)
            if (yPlaneSize + uvSize * 2 > rawSize) return null
            uBytes = full.copyOfRange(yPlaneSize, yPlaneSize + uvSize)
            vBytes = full.copyOfRange(yPlaneSize + uvSize, yPlaneSize + uvSize * 2)
            uvRowStride = stride / 2
            uvPixelStride = 1
        } else {
            // NV12 semi-planar: interleaved U, V starting after Y plane
            val uvEnd = (yPlaneSize + (stride * sliceH) / 2).coerceAtMost(rawSize)
            uBytes = full.copyOfRange(yPlaneSize, uvEnd)
            vBytes = if (yPlaneSize + 1 < uvEnd) full.copyOfRange(yPlaneSize + 1, uvEnd) else uBytes
            uvRowStride = stride
            uvPixelStride = 2
        }

        val (pixels, outW, outH) = yuv420ToArgbInto(
            yBytes = yBytes,
            yRowStride = stride,
            yPixelStride = 1,
            uBytes = uBytes,
            uRowStride = uvRowStride,
            uPixelStride = uvPixelStride,
            vBytes = vBytes,
            vRowStride = uvRowStride,
            vPixelStride = uvPixelStride,
            cropLeft = cropL.coerceIn(0, width - 1),
            cropTop = cropT.coerceIn(0, height - 1),
            cropWidth = cropW,
            cropHeight = cropH,
            rotationDegrees = rotation,
            reusableOut = scratch.argb,
        )
        scratch.argb = pixels
        return Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, outW, 0, 0, outW, outH)
        }
    }

    /**
     * Pure-Kotlin MP4 demuxer + Annex-B MediaCodec decoder path that completely bypasses Android's
     * native `MPEG4Extractor` (fixes X / Twitter `Twitter-vork` / `iso5` MP4 clips).
     */
    suspend fun decodeFramesViaMp4Demuxer(
        file: File,
        startSec: Double,
        endSec: Double,
        desiredFps: Double,
        maxFrames: Int,
        onProgress: (ConvertProgress) -> Unit,
        preferSoftware: Boolean = true,
    ): List<Pair<Bitmap, Int>> {
        val track = Mp4Demuxer.parse(file) ?: return emptyList()
        val samples = track.samples
        if (samples.isEmpty()) return emptyList()

        val safeEndSec = max(startSec + 0.1, endSec.coerceAtMost(track.durationSec.coerceAtLeast(startSec + 0.1)))
        val clipSec = max(0.1, safeEndSec - startSec)
        val effectiveFps = min(desiredFps.coerceIn(1.0, 30.0), maxFrames / max(0.5, clipSec))
        val expectedCount = max(1, (clipSec * effectiveFps).roundToInt().coerceAtMost(maxFrames))
        val sampleStepUs = ((clipSec * 1_000_000.0) / expectedCount).toLong().coerceAtLeast(16_666L)
        val frameDurMs = max(20, (1000.0 / effectiveFps).roundToInt())
        val startUs = (startSec * 1_000_000.0).toLong().coerceAtLeast(0L)
        val endUs = (safeEndSec * 1_000_000.0).toLong()

        val format = MediaFormat.createVideoFormat(track.mime, track.width, track.height).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(track.csd0))
            if (track.csd1 != null) {
                setByteBuffer("csd-1", ByteBuffer.wrap(track.csd1))
            }
            val maxSample = samples.maxOfOrNull { it.size } ?: 65536
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxSample + 65536)
        }

        val decoderPair = createDecoder(track.mime, preferSoftware) ?: return emptyList()
        val (createdCodec, supportsFlex) = decoderPair
        if (supportsFlex) {
            format.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
            )
        }

        val collected = mutableListOf<Pair<Bitmap, Int>>()
        var codec: MediaCodec? = null
        var raf: RandomAccessFile? = null

        try {
            // Start at the last sync sample at or before startUs
            var sampleIdx = 0
            for (i in samples.indices) {
                if (samples[i].isSync && samples[i].ptsUs <= startUs) {
                    sampleIdx = i
                }
                if (samples[i].ptsUs > startUs) break
            }

            raf = RandomAccessFile(file, "r")
            codec = createdCodec.also {
                it.configure(format, null, null, 0)
                it.start()
            }

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var tryAgainAfterInputDone = 0
            var nextSampleUs = startUs
            val timeoutUs = 10_000L
            val scratch = YuvScratch()
            val label = if (preferSoftware) "Extracting video frames (MP4/SW)…" else "Extracting video frames (MP4/HW)…"

            while (!outputDone && collected.size < expectedCount) {
                coroutineContext.ensureActive()

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(timeoutUs)
                    if (inIdx >= 0) {
                        val buffer = codec.getInputBuffer(inIdx)
                        if (buffer != null) {
                            if (sampleIdx >= samples.size || samples[sampleIdx].ptsUs > endUs + 400_000L) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val s = samples[sampleIdx++]
                                val raw = ByteArray(s.size)
                                raf.seek(s.offset)
                                raf.readFully(raw)
                                val annexB = Mp4Demuxer.avccSampleToAnnexB(raw, track.nalLengthSize)
                                buffer.clear()
                                val toWrite = min(annexB.size, buffer.remaining())
                                buffer.put(annexB, 0, toWrite)
                                val flags = if (s.isSync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                                codec.queueInputBuffer(inIdx, 0, toWrite, s.ptsUs, flags)
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, timeoutUs)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (inputDone) {
                            tryAgainAfterInputDone++
                            if (tryAgainAfterInputDone > 200) outputDone = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                    outIdx >= 0 -> {
                        tryAgainAfterInputDone = 0
                        val pts = info.presentationTimeUs
                        val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val shouldSample = !isEos &&
                            info.size > 0 &&
                            shouldAcceptVideoFrame(
                                ptsUs = pts,
                                startUs = startUs,
                                endUs = endUs,
                                nextSampleUs = nextSampleUs,
                                collectedCount = collected.size,
                                maxCount = expectedCount,
                            )

                        if (shouldSample) {
                            val bmp = decodeOutputToBitmap(codec, outIdx, info, track.rotationDegrees, scratch)
                            if (bmp != null) {
                                collected += bmp to frameDurMs
                                nextSampleUs = pts + sampleStepUs
                                onProgress(
                                    ConvertProgress(
                                        label,
                                        collected.size,
                                        expectedCount,
                                        0.05f + 0.45f * collected.size / expectedCount,
                                    ),
                                )
                            }
                        }

                        codec.releaseOutputBuffer(outIdx, false)
                        if (isEos || pts > endUs + 400_000L) {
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
            runCatching { raf?.close() }
        }
    }

    suspend fun decodeFramesStreaming(
        file: File,
        startSec: Double,
        endSec: Double,
        desiredFps: Double,
        maxFrames: Int,
        onProgress: (ConvertProgress) -> Unit,
        preferSoftware: Boolean = false,
    ): List<Pair<Bitmap, Int>> {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val collected = mutableListOf<Pair<Bitmap, Int>>()

        try {
            val fdSet = runCatching {
                FileInputStream(file).use { extractor.setDataSource(it.fd) }
            }.isSuccess
            if (!fdSet) {
                extractor.setDataSource(file.absolutePath)
            }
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

            val decoderPair = createDecoder(mime, preferSoftware) ?: return emptyList()
            val (createdCodec, supportsFlexibleYuv) = decoderPair
            if (supportsFlexibleYuv) {
                trackFormat.setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                )
            }

            codec = createdCodec.also {
                it.configure(trackFormat, null, null, 0)
                it.start()
            }

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var needEos = false
            var outputDone = false
            var tryAgainAfterInputDone = 0
            var nextSampleUs = startUs
            val timeoutUs = 10_000L
            val label = if (preferSoftware) "Extracting video frames (SW)…" else "Extracting video frames (HW)…"
            val scratch = YuvScratch()

            while (!outputDone && collected.size < expectedCount) {
                coroutineContext.ensureActive()

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(timeoutUs)
                    if (inIdx >= 0) {
                        val buffer = codec.getInputBuffer(inIdx)
                        if (buffer != null) {
                            if (needEos) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val sampleSize = extractor.readSampleData(buffer, 0)
                                if (sampleSize < 0) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    val pts = extractor.sampleTime
                                    codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                    extractor.advance()
                                    if (pts > endUs + 400_000L) {
                                        needEos = true
                                    }
                                }
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, timeoutUs)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (inputDone) {
                            tryAgainAfterInputDone++
                            if (tryAgainAfterInputDone > 200) {
                                outputDone = true
                            }
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                    outIdx >= 0 -> {
                        tryAgainAfterInputDone = 0
                        val pts = info.presentationTimeUs
                        val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val shouldSample = !isEos &&
                            info.size > 0 &&
                            shouldAcceptVideoFrame(
                                ptsUs = pts,
                                startUs = startUs,
                                endUs = endUs,
                                nextSampleUs = nextSampleUs,
                                collectedCount = collected.size,
                                maxCount = expectedCount,
                            )

                        if (shouldSample) {
                            val bmp = decodeOutputToBitmap(codec, outIdx, info, rotation, scratch)
                            if (bmp != null) {
                                collected += bmp to frameDurMs
                                nextSampleUs = pts + sampleStepUs
                                onProgress(
                                    ConvertProgress(
                                        label,
                                        collected.size,
                                        expectedCount,
                                        0.05f + 0.45f * collected.size / expectedCount,
                                    ),
                                )
                            }
                        }

                        codec.releaseOutputBuffer(outIdx, false)
                        if (isEos || pts > endUs + 400_000L) {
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
