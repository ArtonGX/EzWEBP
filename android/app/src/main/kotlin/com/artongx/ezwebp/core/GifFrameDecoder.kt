package com.artongx.ezwebp.core

import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin GIF87a/89a decoder returning composited ARGB frames and per-frame delays.
 * Supports global/local color tables, GCE transparency/disposal, interlacing, and LZW decoding.
 */
object GifFrameDecoder {

    data class DecodedFrame(
        val argb: IntArray,
        val delayMs: Int,
    )

    data class DecodedGif(
        val width: Int,
        val height: Int,
        val loopCount: Int,
        val frames: List<DecodedFrame>,
    ) {
        val totalDurationSec: Double get() = frames.sumOf { it.delayMs } / 1000.0
        val fps: Double
            get() {
                val totalMs = frames.sumOf { it.delayMs }
                return if (totalMs > 0) (frames.size * 1000.0) / totalMs else 0.0
            }
    }

    fun decode(bytes: ByteArray, maxFrames: Int = 600): DecodedGif {
        require(bytes.size >= 13) { "Invalid GIF data" }
        val sig = String(bytes, 0, 6, Charsets.US_ASCII)
        require(sig == "GIF87a" || sig == "GIF89a") { "Not a valid GIF file" }

        val width = readU16LE(bytes, 6)
        val height = readU16LE(bytes, 8)
        val packed = bytes[10].toInt() and 0xFF
        val hasGct = (packed and 0x80) != 0
        val gctSize = 1 shl ((packed and 0x07) + 1)
        val bgIndex = bytes[11].toInt() and 0xFF

        var pos = 13
        val gct = if (hasGct) {
            readColorTable(bytes, pos, gctSize).also { pos += gctSize * 3 }
        } else {
            IntArray(256)
        }

        val canvas = IntArray(width * height)
        var previousCanvas: IntArray? = null
        val frames = mutableListOf<DecodedFrame>()

        var loopCount = 0
        var delayMs = 100
        var disposal = 0
        var transparentFlag = false
        var transparentIndex = 0

        while (pos < bytes.size && frames.size < maxFrames) {
            val block = bytes[pos++].toInt() and 0xFF
            when (block) {
                0x3B -> break // Trailer
                0x21 -> { // Extension
                    if (pos >= bytes.size) break
                    val label = bytes[pos++].toInt() and 0xFF
                    when (label) {
                        0xF9 -> { // Graphic Control Extension
                            val size = bytes[pos++].toInt() and 0xFF
                            if (size >= 4 && pos + size <= bytes.size) {
                                val gcePacked = bytes[pos].toInt() and 0xFF
                                disposal = (gcePacked ushr 2) and 0x07
                                transparentFlag = (gcePacked and 0x01) != 0
                                val delayCs = readU16LE(bytes, pos + 1)
                                delayMs = if (delayCs <= 1) 100 else delayCs * 10
                                transparentIndex = bytes[pos + 3].toInt() and 0xFF
                            }
                            pos += size
                            if (pos < bytes.size && bytes[pos].toInt() == 0) pos++
                        }
                        0xFF -> { // Application Extension
                            val extData = readSubBlocks(bytes, pos)
                            pos = extData.second
                            if (extData.first.size >= 14) {
                                val id = String(extData.first, 0, 11, Charsets.US_ASCII)
                                if (id == "NETSCAPE2.0" || id == "ANIMEXTS1.0") {
                                    loopCount = readU16LE(extData.first, 12)
                                }
                            }
                        }
                        else -> {
                            pos = skipSubBlocks(bytes, pos)
                        }
                    }
                }
                0x2C -> { // Image Descriptor
                    if (pos + 9 > bytes.size) break
                    val ix = readU16LE(bytes, pos)
                    val iy = readU16LE(bytes, pos + 2)
                    val iw = readU16LE(bytes, pos + 4)
                    val ih = readU16LE(bytes, pos + 6)
                    val iPacked = bytes[pos + 8].toInt() and 0xFF
                    pos += 9

                    val hasLct = (iPacked and 0x80) != 0
                    val interlaced = (iPacked and 0x40) != 0
                    val lctSize = 1 shl ((iPacked and 0x07) + 1)
                    val colorTable = if (hasLct) {
                        readColorTable(bytes, pos, lctSize).also { pos += lctSize * 3 }
                    } else {
                        gct
                    }

                    if (pos >= bytes.size) break
                    val minCodeSize = bytes[pos++].toInt() and 0xFF
                    val sub = readSubBlocks(bytes, pos)
                    pos = sub.second

                    if (disposal == 3) {
                        previousCanvas = canvas.copyOf()
                    }

                    val pixelCount = iw * ih
                    val decoded = lzwDecode(sub.first, minCodeSize, pixelCount)

                    for (row in 0 until ih) {
                        val destRow = if (interlaced) mapInterlacedRow(row, ih) else row
                        val cy = iy + destRow
                        if (cy < 0 || cy >= height) continue
                        for (col in 0 until iw) {
                            val cx = ix + col
                            if (cx < 0 || cx >= width) continue
                            val cIdx = decoded[row * iw + col].toInt() and 0xFF
                            if (transparentFlag && cIdx == transparentIndex) continue
                            if (cIdx < colorTable.size) {
                                canvas[cy * width + cx] = colorTable[cIdx]
                            }
                        }
                    }

                    frames += DecodedFrame(argb = canvas.copyOf(), delayMs = max(20, delayMs))

                    when (disposal) {
                        2 -> {
                            val fill = if (transparentFlag || !hasGct) 0 else gct.getOrElse(bgIndex) { 0 }
                            for (row in iy until min(height, iy + ih)) {
                                for (col in ix until min(width, ix + iw)) {
                                    canvas[row * width + col] = fill
                                }
                            }
                        }
                        3 -> {
                            previousCanvas?.let { System.arraycopy(it, 0, canvas, 0, canvas.size) }
                        }
                    }

                    // Reset GCE state for next frame
                    delayMs = 100
                    disposal = 0
                    transparentFlag = false
                    transparentIndex = 0
                }
                else -> break
            }
        }

        return DecodedGif(width = width, height = height, loopCount = loopCount, frames = frames)
    }

    private fun readColorTable(bytes: ByteArray, start: Int, count: Int): IntArray {
        val table = IntArray(count)
        for (i in 0 until count) {
            val o = start + i * 3
            if (o + 2 >= bytes.size) break
            val r = bytes[o].toInt() and 0xFF
            val g = bytes[o + 1].toInt() and 0xFF
            val b = bytes[o + 2].toInt() and 0xFF
            table[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return table
    }

    private fun readSubBlocks(bytes: ByteArray, start: Int): Pair<ByteArray, Int> {
        var pos = start
        var total = 0
        var scan = start
        while (scan < bytes.size) {
            val len = bytes[scan++].toInt() and 0xFF
            if (len == 0) break
            total += len
            scan += len
        }
        val out = ByteArray(total)
        var outPos = 0
        while (pos < bytes.size) {
            val len = bytes[pos++].toInt() and 0xFF
            if (len == 0) break
            val copyLen = min(len, bytes.size - pos)
            System.arraycopy(bytes, pos, out, outPos, copyLen)
            outPos += copyLen
            pos += len
        }
        return out to pos
    }

    private fun skipSubBlocks(bytes: ByteArray, start: Int): Int {
        var pos = start
        while (pos < bytes.size) {
            val len = bytes[pos++].toInt() and 0xFF
            if (len == 0) break
            pos += len
        }
        return pos
    }

    private fun lzwDecode(data: ByteArray, minCodeSize: Int, expectedPixels: Int): ByteArray {
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        var codeSize = minCodeSize + 1
        var codeMask = (1 shl codeSize) - 1
        var available = clearCode + 2

        val prefix = IntArray(4096)
        val suffix = IntArray(4096)
        val stack = ByteArray(4097)
        for (i in 0 until clearCode) {
            suffix[i] = i
        }

        val pixels = ByteArray(expectedPixels)
        var pi = 0
        var oldCode = -1
        var firstByte = 0

        var dataPos = 0
        var bitBuf = 0
        var bitCount = 0

        fun readCode(): Int {
            while (bitCount < codeSize) {
                if (dataPos >= data.size) return -1
                bitBuf = bitBuf or ((data[dataPos++].toInt() and 0xFF) shl bitCount)
                bitCount += 8
            }
            val code = bitBuf and codeMask
            bitBuf = bitBuf ushr codeSize
            bitCount -= codeSize
            return code
        }

        while (pi < expectedPixels) {
            val code = readCode()
            if (code < 0 || code == eoiCode) break
            if (code == clearCode) {
                codeSize = minCodeSize + 1
                codeMask = (1 shl codeSize) - 1
                available = clearCode + 2
                oldCode = -1
                continue
            }
            if (oldCode == -1) {
                if (code < clearCode) {
                    pixels[pi++] = suffix[code].toByte()
                    firstByte = suffix[code]
                    oldCode = code
                }
                continue
            }

            var inCode = code
            var top = 0
            if (code >= available) {
                stack[top++] = firstByte.toByte()
                inCode = oldCode
            }
            while (inCode >= clearCode && top < stack.size) {
                stack[top++] = suffix[inCode].toByte()
                inCode = prefix[inCode]
            }
            firstByte = suffix[inCode]
            if (top < stack.size) {
                stack[top++] = firstByte.toByte()
            }

            if (available < 4096) {
                prefix[available] = oldCode
                suffix[available] = firstByte
                available++
                if ((available and codeMask) == 0 && available < 4096 && codeSize < 12) {
                    codeSize++
                    codeMask = (1 shl codeSize) - 1
                }
            }
            oldCode = code

            while (top > 0 && pi < expectedPixels) {
                pixels[pi++] = stack[--top]
            }
        }
        return pixels
    }

    private fun mapInterlacedRow(row: Int, height: Int): Int {
        val pass1 = (height + 7) / 8
        val pass2 = pass1 + (height + 3) / 8
        val pass3 = pass2 + (height + 1) / 4
        return when {
            row < pass1 -> row * 8
            row < pass2 -> (row - pass1) * 8 + 4
            row < pass3 -> (row - pass2) * 4 + 2
            else -> (row - pass3) * 2 + 1
        }
    }

    private fun readU16LE(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }
}
