package com.artongx.ezwebp.core

import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin RIFF WebP animated muxer and inspector.
 *
 * Wraps single-frame WebP blobs (from Android's native libwebp Bitmap.compress) into valid
 * animated WebP (VP8X + ANIM + ANMF) with zero NDK setup, and extracts ANMF sub-frames back
 * into standalone single-frame WebP blobs for frame-by-frame editing & trimming.
 */
object WebpMuxer {

    data class FrameInput(
        val singleFrameWebp: ByteArray,
        val durationMs: Int,
        val width: Int,
        val height: Int,
        val x: Int = 0,
        val y: Int = 0,
    )

    data class EncodedFrameChunks(
        val alph: ByteArray?,
        val bitstreamFourCc: String,
        val bitstreamData: ByteArray,
        val hasAlpha: Boolean,
    )

    /**
     * Muxes one or more single-frame WebP byte arrays into a single animated WebP byte array.
     * If [frames] has size 1, returns the single-frame WebP directly (no animation container).
     */
    fun muxAnimatedWebp(
        canvasWidth: Int,
        canvasHeight: Int,
        frames: List<FrameInput>,
        loopCount: Int = 0,
    ): ByteArray {
        require(frames.isNotEmpty()) { "Cannot mux animated WebP with zero frames" }
        require(canvasWidth in 1..16777215 && canvasHeight in 1..16777215) {
            "Invalid canvas size ${canvasWidth}x$canvasHeight"
        }
        if (frames.size == 1) {
            return frames.first().singleFrameWebp
        }

        val parsed = frames.map { frame ->
            frame to extractBitstreamChunks(frame.singleFrameWebp)
        }
        val anyAlpha = parsed.any { it.second.hasAlpha }

        val body = ByteArrayOutputStream()

        // VP8X chunk (10 bytes payload)
        val vp8x = ByteArray(10)
        // Bit 1 (0x02) = Animation, Bit 4 (0x10) = Alpha
        vp8x[0] = (0x02 or (if (anyAlpha) 0x10 else 0x00)).toByte()
        writeU24LE(vp8x, 4, canvasWidth - 1)
        writeU24LE(vp8x, 7, canvasHeight - 1)
        writeChunk(body, "VP8X", vp8x)

        // ANIM chunk (6 bytes payload: bgColor BGRA + loopCount uint16 LE)
        val anim = ByteArray(6)
        writeU16LE(anim, 4, loopCount.coerceIn(0, 65535))
        writeChunk(body, "ANIM", anim)

        // ANMF chunks
        for ((frame, chunks) in parsed) {
            val payload = ByteArrayOutputStream()
            val header = ByteArray(16)
            writeU24LE(header, 0, frame.x.coerceAtLeast(0) / 2)
            writeU24LE(header, 3, frame.y.coerceAtLeast(0) / 2)
            writeU24LE(header, 6, frame.width.coerceIn(1, canvasWidth) - 1)
            writeU24LE(header, 9, frame.height.coerceIn(1, canvasHeight) - 1)
            writeU24LE(header, 12, max(10, frame.durationMs))
            // Flags: bit 0 (0x01) = dispose to background, bit 1 (0x02) = do not blend.
            // Using 0x03 guarantees full-canvas frames never ghost over prior frames.
            header[15] = 0x03
            payload.write(header)

            if (chunks.alph != null) {
                writeChunk(payload, "ALPH", chunks.alph)
            }
            writeChunk(payload, chunks.bitstreamFourCc, chunks.bitstreamData)

            writeChunk(body, "ANMF", payload.toByteArray())
        }

        val bodyBytes = body.toByteArray()
        val riff = ByteArrayOutputStream(12 + bodyBytes.size)
        riff.write("RIFF".toByteArray(Charsets.US_ASCII))
        val fileSizeField = 4 + bodyBytes.size
        riff.write(u32LE(fileSizeField))
        riff.write("WEBP".toByteArray(Charsets.US_ASCII))
        riff.write(bodyBytes)
        return riff.toByteArray()
    }

    /**
     * Parses a single-frame WebP byte array and extracts its ALPH (if present) and VP8 / VP8L payload.
     */
    fun extractBitstreamChunks(webpBytes: ByteArray): EncodedFrameChunks {
        require(webpBytes.size >= 12 && readFourCc(webpBytes, 0) == "RIFF" && readFourCc(webpBytes, 8) == "WEBP") {
            "Not a valid RIFF WebP file"
        }

        var alph: ByteArray? = null
        var bitstreamFourCc: String? = null
        var bitstreamData: ByteArray? = null
        var vp8xHasAlpha = false

        var offset = 12
        while (offset + 8 <= webpBytes.size) {
            val fourCc = readFourCc(webpBytes, offset)
            val chunkSize = readU32LE(webpBytes, offset + 4)
            val dataStart = offset + 8
            val dataEnd = min(webpBytes.size, dataStart + chunkSize)
            if (dataStart > webpBytes.size) break

            when (fourCc) {
                "VP8X" -> {
                    if (dataEnd - dataStart >= 1) {
                        vp8xHasAlpha = (webpBytes[dataStart].toInt() and 0x10) != 0
                    }
                }
                "ALPH" -> {
                    alph = webpBytes.copyOfRange(dataStart, dataEnd)
                }
                "VP8 ", "VP8L" -> {
                    bitstreamFourCc = fourCc
                    bitstreamData = webpBytes.copyOfRange(dataStart, dataEnd)
                }
            }

            offset = dataStart + chunkSize + (chunkSize and 1)
        }

        require(bitstreamFourCc != null && bitstreamData != null) {
            "WebP missing VP8/VP8L image bitstream"
        }
        val hasAlpha = alph != null || vp8xHasAlpha || (bitstreamFourCc == "VP8L" && vp8lHasAlpha(bitstreamData))
        return EncodedFrameChunks(
            alph = alph,
            bitstreamFourCc = bitstreamFourCc,
            bitstreamData = bitstreamData,
            hasAlpha = hasAlpha,
        )
    }

    /**
     * Wraps raw ALPH (optional) + VP8 / VP8L payload into a standalone decodable single-frame WebP.
     */
    fun wrapSingleFrame(
        width: Int,
        height: Int,
        alph: ByteArray?,
        bitstreamFourCc: String,
        bitstreamData: ByteArray,
    ): ByteArray {
        val body = ByteArrayOutputStream()
        if (alph != null) {
            val vp8x = ByteArray(10)
            vp8x[0] = 0x10 // Alpha flag
            writeU24LE(vp8x, 4, max(1, width) - 1)
            writeU24LE(vp8x, 7, max(1, height) - 1)
            writeChunk(body, "VP8X", vp8x)
            writeChunk(body, "ALPH", alph)
        }
        writeChunk(body, bitstreamFourCc, bitstreamData)
        val bodyBytes = body.toByteArray()

        val riff = ByteArrayOutputStream(12 + bodyBytes.size)
        riff.write("RIFF".toByteArray(Charsets.US_ASCII))
        riff.write(u32LE(4 + bodyBytes.size))
        riff.write("WEBP".toByteArray(Charsets.US_ASCII))
        riff.write(bodyBytes)
        return riff.toByteArray()
    }

    private fun vp8lHasAlpha(data: ByteArray): Boolean {
        if (data.size < 5) return false
        val b4 = data[4].toInt() and 0xFF
        return (b4 and 0x10) != 0
    }

    private fun writeChunk(out: ByteArrayOutputStream, fourCc: String, data: ByteArray) {
        out.write(fourCc.toByteArray(Charsets.US_ASCII), 0, 4)
        out.write(u32LE(data.size))
        out.write(data)
        if ((data.size and 1) == 1) {
            out.write(0)
        }
    }

    internal fun readFourCc(bytes: ByteArray, offset: Int): String =
        String(bytes, offset, 4, Charsets.US_ASCII)

    internal fun readU32LE(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }

    internal fun readU24LE(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16)
    }

    internal fun readU16LE(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun writeU24LE(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
    }

    private fun writeU16LE(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun u32LE(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte(),
    )
}

/**
 * Inspects static and animated WebP files and extracts individual ANMF sub-frames.
 */
object WebpInspector {

    data class Inspection(
        val width: Int,
        val height: Int,
        val isAnimated: Boolean,
        val loopCount: Int,
        val durationsMs: List<Int>,
    ) {
        val frameCount: Int get() = max(1, durationsMs.size)
        val totalDurationSec: Double get() = durationsMs.sum() / 1000.0
        val fps: Double
            get() {
                if (!isAnimated || durationsMs.isEmpty()) return 0.0
                val totalMs = durationsMs.sum()
                return if (totalMs > 0) (durationsMs.size * 1000.0) / totalMs else 0.0
            }
    }

    data class ExtractedFrame(
        val singleFrameWebp: ByteArray,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val durationMs: Int,
        val blendAlpha: Boolean,
        val disposeToBackground: Boolean,
    )

    fun inspect(webpBytes: ByteArray): Inspection {
        if (webpBytes.size < 12 ||
            WebpMuxer.readFourCc(webpBytes, 0) != "RIFF" ||
            WebpMuxer.readFourCc(webpBytes, 8) != "WEBP"
        ) {
            throw IllegalArgumentException("Not a valid WebP file")
        }

        var width = 0
        var height = 0
        var isAnimated = false
        var loopCount = 0
        val durations = mutableListOf<Int>()

        var offset = 12
        while (offset + 8 <= webpBytes.size) {
            val fourCc = WebpMuxer.readFourCc(webpBytes, offset)
            val chunkSize = WebpMuxer.readU32LE(webpBytes, offset + 4)
            val dataStart = offset + 8
            val dataEnd = min(webpBytes.size, dataStart + chunkSize)
            if (chunkSize < 0 || dataStart > webpBytes.size) break

            when (fourCc) {
                "VP8X" -> if (dataEnd - dataStart >= 10) {
                    val flags = webpBytes[dataStart].toInt() and 0xFF
                    if ((flags and 0x02) != 0) isAnimated = true
                    width = WebpMuxer.readU24LE(webpBytes, dataStart + 4) + 1
                    height = WebpMuxer.readU24LE(webpBytes, dataStart + 7) + 1
                }
                "ANIM" -> if (dataEnd - dataStart >= 6) {
                    isAnimated = true
                    loopCount = WebpMuxer.readU16LE(webpBytes, dataStart + 4)
                }
                "ANMF" -> if (dataEnd - dataStart >= 16) {
                    isAnimated = true
                    val dur = WebpMuxer.readU24LE(webpBytes, dataStart + 12)
                    durations += max(10, dur)
                }
                "VP8 " -> if (width == 0 && dataEnd - dataStart >= 10) {
                    val w = WebpMuxer.readU16LE(webpBytes, dataStart + 6) and 0x3FFF
                    val h = WebpMuxer.readU16LE(webpBytes, dataStart + 8) and 0x3FFF
                    width = w
                    height = h
                }
                "VP8L" -> if (width == 0 && dataEnd - dataStart >= 5) {
                    val b = WebpMuxer.readU32LE(webpBytes, dataStart + 1)
                    width = (b and 0x3FFF) + 1
                    height = ((b ushr 14) and 0x3FFF) + 1
                }
            }
            offset = dataStart + chunkSize + (chunkSize and 1)
        }

        if (!isAnimated) {
            durations.clear()
        }
        return Inspection(
            width = max(1, width),
            height = max(1, height),
            isAnimated = isAnimated && durations.size > 1,
            loopCount = loopCount,
            durationsMs = durations,
        )
    }

    fun extractFrames(webpBytes: ByteArray): Pair<Inspection, List<ExtractedFrame>> {
        val info = inspect(webpBytes)
        if (!info.isAnimated) {
            return info to listOf(
                ExtractedFrame(
                    singleFrameWebp = webpBytes,
                    x = 0,
                    y = 0,
                    width = info.width,
                    height = info.height,
                    durationMs = 100,
                    blendAlpha = false,
                    disposeToBackground = true,
                ),
            )
        }

        val frames = mutableListOf<ExtractedFrame>()
        var offset = 12
        while (offset + 8 <= webpBytes.size) {
            val fourCc = WebpMuxer.readFourCc(webpBytes, offset)
            val chunkSize = WebpMuxer.readU32LE(webpBytes, offset + 4)
            val dataStart = offset + 8
            val dataEnd = min(webpBytes.size, dataStart + chunkSize)
            if (chunkSize < 0 || dataStart > webpBytes.size) break

            if (fourCc == "ANMF" && dataEnd - dataStart >= 16) {
                val fx = WebpMuxer.readU24LE(webpBytes, dataStart) * 2
                val fy = WebpMuxer.readU24LE(webpBytes, dataStart + 3) * 2
                val fw = WebpMuxer.readU24LE(webpBytes, dataStart + 6) + 1
                val fh = WebpMuxer.readU24LE(webpBytes, dataStart + 9) + 1
                val dur = max(10, WebpMuxer.readU24LE(webpBytes, dataStart + 12))
                val flags = webpBytes[dataStart + 15].toInt() and 0xFF
                val dispose = (flags and 0x01) != 0
                val blendAlpha = (flags and 0x02) == 0

                var subOffset = dataStart + 16
                var alph: ByteArray? = null
                var bsFourCc: String? = null
                var bsData: ByteArray? = null

                while (subOffset + 8 <= dataEnd) {
                    val subCc = WebpMuxer.readFourCc(webpBytes, subOffset)
                    val subSize = WebpMuxer.readU32LE(webpBytes, subOffset + 4)
                    val subStart = subOffset + 8
                    val subEnd = min(dataEnd, subStart + subSize)
                    if (subSize < 0 || subStart > dataEnd) break
                    when (subCc) {
                        "ALPH" -> alph = webpBytes.copyOfRange(subStart, subEnd)
                        "VP8 ", "VP8L" -> {
                            bsFourCc = subCc
                            bsData = webpBytes.copyOfRange(subStart, subEnd)
                        }
                    }
                    subOffset = subStart + subSize + (subSize and 1)
                }

                if (bsFourCc != null && bsData != null) {
                    val single = WebpMuxer.wrapSingleFrame(fw, fh, alph, bsFourCc, bsData)
                    frames += ExtractedFrame(
                        singleFrameWebp = single,
                        x = fx,
                        y = fy,
                        width = fw,
                        height = fh,
                        durationMs = dur,
                        blendAlpha = blendAlpha,
                        disposeToBackground = dispose,
                    )
                }
            }
            offset = dataStart + chunkSize + (chunkSize and 1)
        }

        return info to frames
    }
}
