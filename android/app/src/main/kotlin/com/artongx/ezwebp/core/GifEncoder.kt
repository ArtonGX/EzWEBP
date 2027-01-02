package com.artongx.ezwebp.core

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin animated GIF89a encoder with median-cut color quantization,
 * optional transparency, NETSCAPE2.0 loop control, and LZW compression.
 */
object GifEncoder {

    private val sharedPool: java.util.concurrent.ExecutorService by lazy {
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
        Executors.newFixedThreadPool(workers) { r ->
            Thread(r, "ezwebp-gif-enc").apply { isDaemon = true }
        }
    }

    data class Frame(
        val argb: IntArray,
        val delayMs: Int,
    )

    fun encode(
        width: Int,
        height: Int,
        frames: List<Frame>,
        loopCount: Int = 0,
        maxColors: Int = 128,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        encodeTo(out, width, height, frames, loopCount, maxColors)
        return out.toByteArray()
    }

    fun encodeTo(
        out: OutputStream,
        width: Int,
        height: Int,
        frames: List<Frame>,
        loopCount: Int = 0,
        maxColors: Int = 128,
    ) {
        require(width in 1..65535 && height in 1..65535) { "Invalid GIF size ${width}x$height" }
        require(frames.isNotEmpty()) { "Cannot encode GIF with zero frames" }
        val colorBudget = maxColors.coerceIn(16, 255)

        // Header
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        writeShortLE(out, width)
        writeShortLE(out, height)
        // Logical Screen Descriptor (no global color table — each frame writes an optimized local table)
        out.write(0x70) // color resolution = 8 bits
        out.write(0)    // background color index
        out.write(0)    // pixel aspect ratio

        // NETSCAPE2.0 application extension for looping
        if (frames.size > 1) {
            out.write(0x21)
            out.write(0xFF)
            out.write(11)
            out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
            out.write(3)
            out.write(1)
            writeShortLE(out, loopCount.coerceIn(0, 65535))
            out.write(0)
        }

        val pixelCount = width * height

        fun encodeOneFrame(frame: Frame): ByteArray {
            require(frame.argb.size >= pixelCount) { "Frame pixel buffer smaller than ${width}x$height" }
            val buf = ByteArrayOutputStream()
            val hasTransparency = frame.argb.any { (it ushr 24) < 128 }
            val targetColors = if (hasTransparency) colorBudget else min(256, colorBudget + 1)
            val quantized = quantizeMedianCut(frame.argb, pixelCount, targetColors, hasTransparency)
            val tableBits = bitsForPaletteSize(quantized.palette.size)
            val paddedSize = 1 shl tableBits
            val transparentIdx = if (hasTransparency) paddedSize - 1 else -1

            // Graphics Control Extension
            val delayCs = max(2, (frame.delayMs + 5) / 10)
            buf.write(0x21)
            buf.write(0xF9)
            buf.write(4)
            val disposal = if (hasTransparency) 2 else 1
            val gceFlags = (disposal shl 2) or (if (hasTransparency) 1 else 0)
            buf.write(gceFlags)
            writeShortLE(buf, delayCs)
            buf.write(if (transparentIdx >= 0) transparentIdx else 0)
            buf.write(0)

            // Image Descriptor
            buf.write(0x2C)
            writeShortLE(buf, 0)
            writeShortLE(buf, 0)
            writeShortLE(buf, width)
            writeShortLE(buf, height)
            buf.write(0x80 or (tableBits - 1))

            for (i in 0 until paddedSize) {
                val rgb = if (i < quantized.palette.size) quantized.palette[i] else 0
                buf.write((rgb ushr 16) and 0xFF)
                buf.write((rgb ushr 8) and 0xFF)
                buf.write(rgb and 0xFF)
            }

            val indices = quantized.indices
            if (hasTransparency && transparentIdx >= 0) {
                for (i in 0 until pixelCount) {
                    if ((frame.argb[i] ushr 24) < 128) {
                        indices[i] = transparentIdx.toByte()
                    }
                }
            }

            val minCodeSize = max(2, tableBits)
            buf.write(minCodeSize)
            lzwEncode(buf, indices, minCodeSize)
            buf.write(0)
            return buf.toByteArray()
        }

        val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        if (frames.size >= 4 && workers > 1) {
            val futures = frames.map { frame ->
                sharedPool.submit(Callable { encodeOneFrame(frame) })
            }
            for (f in futures) {
                out.write(f.get())
            }
        } else {
            for (frame in frames) {
                out.write(encodeOneFrame(frame))
            }
        }

        // Trailer
        out.write(0x3B)
    }

    private class QuantizedFrame(
        val palette: IntArray,
        val indices: ByteArray,
    )

    private class ColorBox(val colors: IntArray, val start: Int, val end: Int) {
        var rMin = 255
        var rMax = 0
        var gMin = 255
        var gMax = 0
        var bMin = 255
        var bMax = 0

        init {
            for (i in start until end) {
                val c = colors[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                if (r < rMin) rMin = r
                if (r > rMax) rMax = r
                if (g < gMin) gMin = g
                if (g > gMax) gMax = g
                if (b < bMin) bMin = b
                if (b > bMax) bMax = b
            }
        }

        val count: Int get() = end - start
        val maxRange: Int get() = max(rMax - rMin, max(gMax - gMin, bMax - bMin))
        val longestChannel: Int
            get() {
                val rRange = rMax - rMin
                val gRange = gMax - gMin
                val bRange = bMax - bMin
                return when {
                    rRange >= gRange && rRange >= bRange -> 0
                    gRange >= bRange -> 1
                    else -> 2
                }
            }

        fun averageColor(): Int {
            if (count <= 0) return 0
            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            for (i in start until end) {
                val c = colors[i]
                rSum += (c ushr 16) and 0xFF
                gSum += (c ushr 8) and 0xFF
                bSum += c and 0xFF
            }
            val r = (rSum / count).toInt().coerceIn(0, 255)
            val g = (gSum / count).toInt().coerceIn(0, 255)
            val b = (bSum / count).toInt().coerceIn(0, 255)
            return (r shl 16) or (g shl 8) or b
        }
    }

    private fun quantizeMedianCut(
        argb: IntArray,
        pixelCount: Int,
        maxColors: Int,
        hasTransparency: Boolean,
    ): QuantizedFrame {
        // Sample opaque pixels (capped to keep encoding fast on mobile)
        val stride = max(1, pixelCount / 16384)
        val samples = IntArray((pixelCount + stride - 1) / stride)
        var sCount = 0
        var i = 0
        while (i < pixelCount && sCount < samples.size) {
            val px = argb[i]
            if (!hasTransparency || (px ushr 24) >= 128) {
                samples[sCount++] = px and 0xFFFFFF
            }
            i += stride
        }
        if (sCount == 0) {
            return QuantizedFrame(intArrayOf(0), ByteArray(pixelCount))
        }

        val boxes = mutableListOf(ColorBox(samples, 0, sCount))
        val sortCounts = IntArray(256)
        val sortOffsets = IntArray(256)
        val sortTmp = IntArray(sCount)
        while (boxes.size < maxColors) {
            // Find splittable box with largest channel range * log weight
            var bestIdx = -1
            var bestScore = -1
            for (bi in boxes.indices) {
                val box = boxes[bi]
                if (box.count < 2) continue
                val score = box.maxRange
                if (score > bestScore && score > 0) {
                    bestScore = score
                    bestIdx = bi
                }
            }
            if (bestIdx < 0) break

            val box = boxes.removeAt(bestIdx)
            val ch = box.longestChannel
            sortBoxByChannel(samples, box.start, box.end, ch, sortCounts, sortOffsets, sortTmp)
            val mid = (box.start + box.end) / 2
            boxes += ColorBox(samples, box.start, mid)
            boxes += ColorBox(samples, mid, box.end)
        }

        val palette = IntArray(boxes.size) { boxes[it].averageColor() }
        // Build 15-bit RGB cache for fast nearest-neighbor lookup
        val lut = IntArray(32768) { -1 }
        val indices = ByteArray(pixelCount)
        for (p in 0 until pixelCount) {
            val px = argb[p]
            if (hasTransparency && (px ushr 24) < 128) continue
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val key = ((r ushr 3) shl 10) or ((g ushr 3) shl 5) or (b ushr 3)
            var idx = lut[key]
            if (idx < 0) {
                idx = nearestColorIndex(r, g, b, palette)
                lut[key] = idx
            }
            indices[p] = idx.toByte()
        }
        return QuantizedFrame(palette, indices)
    }

    private fun sortBoxByChannel(
        arr: IntArray,
        start: Int,
        end: Int,
        channel: Int,
        counts: IntArray,
        offsets: IntArray,
        tmp: IntArray,
    ) {
        val shift = when (channel) {
            0 -> 16
            1 -> 8
            else -> 0
        }
        counts.fill(0)
        for (i in start until end) {
            counts[(arr[i] ushr shift) and 0xFF]++
        }
        var acc = 0
        for (v in 0..255) {
            offsets[v] = acc
            acc += counts[v]
        }
        for (i in start until end) {
            val c = arr[i]
            val v = (c ushr shift) and 0xFF
            tmp[offsets[v]++] = c
        }
        System.arraycopy(tmp, 0, arr, start, end - start)
    }

    private fun nearestColorIndex(r: Int, g: Int, b: Int, palette: IntArray): Int {
        var bestIdx = 0
        var bestDist = Int.MAX_VALUE
        for (i in palette.indices) {
            val c = palette[i]
            val dr = r - ((c ushr 16) and 0xFF)
            val dg = g - ((c ushr 8) and 0xFF)
            val db = b - (c and 0xFF)
            val dist = dr * dr * 3 + dg * dg * 4 + db * db * 2
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = i
                if (dist == 0) break
            }
        }
        return bestIdx
    }

    private fun bitsForPaletteSize(size: Int): Int {
        var bits = 1
        while ((1 shl bits) < size && bits < 8) {
            bits++
        }
        return bits
    }

    private fun lzwEncode(out: OutputStream, pixels: ByteArray, minCodeSize: Int) {
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        var codeSize = minCodeSize + 1
        var nextCode = eoiCode + 1

        val hashSize = 5003
        val hTab = IntArray(hashSize) { -1 }
        val codeTab = IntArray(hashSize)

        val block = ByteArray(255)
        var blockLen = 0
        var bitBuf = 0
        var bitCount = 0

        fun flushBlock() {
            if (blockLen > 0) {
                out.write(blockLen)
                out.write(block, 0, blockLen)
                blockLen = 0
            }
        }

        fun emit(code: Int) {
            bitBuf = bitBuf or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= 8) {
                block[blockLen++] = (bitBuf and 0xFF).toByte()
                if (blockLen == 255) flushBlock()
                bitBuf = bitBuf ushr 8
                bitCount -= 8
            }
        }

        fun resetDict() {
            hTab.fill(-1)
            codeSize = minCodeSize + 1
            nextCode = eoiCode + 1
        }

        emit(clearCode)
        if (pixels.isNotEmpty()) {
            var prefix = pixels[0].toInt() and 0xFF
            for (i in 1 until pixels.size) {
                val c = pixels[i].toInt() and 0xFF
                val key = (prefix shl 8) or c
                var slot = ((c shl 4) xor prefix) % hashSize
                if (slot < 0) slot += hashSize

                var found = false
                while (hTab[slot] != -1) {
                    if (hTab[slot] == key) {
                        prefix = codeTab[slot]
                        found = true
                        break
                    }
                    slot = if (slot == 0) hashSize - 1 else slot - 1
                }

                if (!found) {
                    emit(prefix)
                    prefix = c
                    if (nextCode < 4096) {
                        hTab[slot] = key
                        codeTab[slot] = nextCode
                        if (nextCode == (1 shl codeSize) && codeSize < 12) {
                            codeSize++
                        }
                        nextCode++
                    } else {
                        emit(clearCode)
                        resetDict()
                    }
                }
            }
            emit(prefix)
        }

        emit(eoiCode)
        if (bitCount > 0) {
            block[blockLen++] = (bitBuf and 0xFF).toByte()
        }
        flushBlock()
    }

    private fun writeShortLE(out: OutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }
}
