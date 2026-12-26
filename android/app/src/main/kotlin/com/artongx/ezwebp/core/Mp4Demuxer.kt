package com.artongx.ezwebp.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * Pure-Kotlin MP4 (ISO BMFF) video demuxer supporting H.264 (`avc1`/`avc3`) and HEVC (`hvc1`/`hev1`).
 *
 * Bypasses Android's native `MPEG4Extractor` when it rejects X / Twitter `Twitter-vork` / `iso5`
 * containers, reading only the `moov` box into memory so large videos keep a small footprint.
 */
object Mp4Demuxer {

    private val ANNEX_B_START_CODE = byteArrayOf(0, 0, 0, 1)

    data class Mp4Sample(
        val offset: Long,
        val size: Int,
        val ptsUs: Long,
        val isSync: Boolean,
    )

    data class Mp4VideoTrack(
        val mime: String,
        val width: Int,
        val height: Int,
        val rotationDegrees: Int,
        val timescale: Long,
        val durationSec: Double,
        val fps: Double,
        val nalLengthSize: Int,
        val csd0: ByteArray,
        val csd1: ByteArray?,
        val samples: List<Mp4Sample>,
    )

    private data class BoxRef(
        val type: String,
        val start: Int,
        val dataStart: Int,
        val end: Int,
    )

    private data class StscEntry(
        val firstChunk: Int,
        val samplesPerChunk: Int,
    )

    private data class CodecConfig(
        val mime: String,
        val width: Int,
        val height: Int,
        val nalLengthSize: Int,
        val csd0: ByteArray,
        val csd1: ByteArray?,
    )

    fun parse(file: File): Mp4VideoTrack? {
        if (!file.isFile || file.length() < 16L) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                var pos = 0L
                val hdr = ByteArray(16)
                while (pos + 8L <= fileLen) {
                    raf.seek(pos)
                    val read = raf.read(hdr, 0, 8)
                    if (read < 8) break
                    var size = u32(hdr, 0)
                    val type = ascii4(hdr, 4)
                    var hdrSize = 8L
                    if (size == 1L) {
                        if (pos + 16L > fileLen) break
                        if (raf.read(hdr, 8, 8) < 8) break
                        size = i64(hdr, 8)
                        hdrSize = 16L
                    } else if (size == 0L) {
                        size = fileLen - pos
                    }
                    if (size < hdrSize || pos + size > fileLen) break
                    if (type == "moov") {
                        val payloadSize = (size - hdrSize).toInt()
                        if (payloadSize <= 0 || payloadSize > 64 * 1024 * 1024) return@use null
                        val moovBytes = ByteArray(payloadSize)
                        raf.seek(pos + hdrSize)
                        raf.readFully(moovBytes)
                        return@use parseMoov(moovBytes, 0, payloadSize)
                    }
                    pos += size
                }
                null
            }
        }.getOrNull()
    }

    fun parse(bytes: ByteArray): Mp4VideoTrack? {
        if (bytes.size < 16) return null
        return runCatching {
            val moov = findBox(bytes, 0, bytes.size, "moov") ?: return@runCatching null
            parseMoov(bytes, moov.dataStart, moov.end)
        }.getOrNull()
    }

    /**
     * Converts MP4 length-prefixed H.264/HEVC NAL units into Annex-B (`00 00 00 01` start codes).
     */
    fun avccSampleToAnnexB(raw: ByteArray, nalLengthSize: Int): ByteArray {
        if (raw.isEmpty() || nalLengthSize !in 1..4) return raw
        val out = ByteArrayOutputStream(raw.size + 16)
        var pos = 0
        while (pos + nalLengthSize <= raw.size) {
            var nalLen = 0
            for (i in 0 until nalLengthSize) {
                nalLen = (nalLen shl 8) or (raw[pos + i].toInt() and 0xFF)
            }
            pos += nalLengthSize
            if (nalLen <= 0 || pos + nalLen > raw.size) break
            out.write(ANNEX_B_START_CODE)
            out.write(raw, pos, nalLen)
            pos += nalLen
        }
        return if (out.size() > 0) out.toByteArray() else raw
    }

    private fun parseMoov(buf: ByteArray, start: Int, end: Int): Mp4VideoTrack? {
        for (trak in listBoxes(buf, start, end)) {
            if (trak.type != "trak") continue
            val track = parseVideoTrak(buf, trak.dataStart, trak.end)
            if (track != null) return track
        }
        return null
    }

    private fun parseVideoTrak(buf: ByteArray, start: Int, end: Int): Mp4VideoTrack? {
        val mdia = findBox(buf, start, end, "mdia") ?: return null
        val hdlr = findBox(buf, mdia.dataStart, mdia.end, "hdlr") ?: return null
        if (hdlr.dataStart + 12 > hdlr.end) return null
        val handlerType = ascii4(buf, hdlr.dataStart + 8)
        if (handlerType != "vide") return null

        val mdhd = findBox(buf, mdia.dataStart, mdia.end, "mdhd") ?: return null
        val (timescale, mdhdDuration) = parseMdhd(buf, mdhd.dataStart, mdhd.end)
        if (timescale <= 0L) return null

        val tkhd = findBox(buf, start, end, "tkhd")
        var tkhdW = 0
        var tkhdH = 0
        var rotation = 0
        if (tkhd != null) {
            val info = parseTkhd(buf, tkhd.dataStart, tkhd.end)
            tkhdW = info.first
            tkhdH = info.second
            rotation = info.third
        }

        val edts = findBox(buf, start, end, "edts")
        val elstMediaTime = if (edts != null) {
            val elst = findBox(buf, edts.dataStart, edts.end, "elst")
            if (elst != null) parseElstMediaTime(buf, elst.dataStart, elst.end) else 0L
        } else 0L

        val minf = findBox(buf, mdia.dataStart, mdia.end, "minf") ?: return null
        val stbl = findBox(buf, minf.dataStart, minf.end, "stbl") ?: return null
        val stsd = findBox(buf, stbl.dataStart, stbl.end, "stsd") ?: return null
        val codecCfg = parseStsd(buf, stsd.dataStart, stsd.end) ?: return null

        val width = if (codecCfg.width > 0) codecCfg.width else tkhdW
        val height = if (codecCfg.height > 0) codecCfg.height else tkhdH
        if (width <= 0 || height <= 0) return null

        val stsz = findBox(buf, stbl.dataStart, stbl.end, "stsz") ?: return null
        val sampleSizes = parseStsz(buf, stsz.dataStart, stsz.end)
        if (sampleSizes.isEmpty()) return null
        val sampleCount = sampleSizes.size

        val stsc = findBox(buf, stbl.dataStart, stbl.end, "stsc") ?: return null
        val stscEntries = parseStsc(buf, stsc.dataStart, stsc.end)
        if (stscEntries.isEmpty()) return null

        val chunkOffsets = findBox(buf, stbl.dataStart, stbl.end, "stco")?.let {
            parseStco(buf, it.dataStart, it.end)
        } ?: findBox(buf, stbl.dataStart, stbl.end, "co64")?.let {
            parseCo64(buf, it.dataStart, it.end)
        } ?: return null
        if (chunkOffsets.isEmpty()) return null

        val stts = findBox(buf, stbl.dataStart, stbl.end, "stts") ?: return null
        val (dtsList, totalSttsTicks) = parseStts(buf, stts.dataStart, stts.end, sampleCount)

        val cttsBox = findBox(buf, stbl.dataStart, stbl.end, "ctts")
        val cttsOffsets = if (cttsBox != null) {
            parseCtts(buf, cttsBox.dataStart, cttsBox.end, sampleCount)
        } else LongArray(sampleCount)

        val stssBox = findBox(buf, stbl.dataStart, stbl.end, "stss")
        val syncSet = if (stssBox != null) parseStss(buf, stssBox.dataStart, stssBox.end) else null

        // Map sample indices to exact byte offsets in the file
        val samples = ArrayList<Mp4Sample>(sampleCount)
        var sampleIdx = 0
        for (chunkIdx in chunkOffsets.indices) {
            if (sampleIdx >= sampleCount) break
            val oneBasedChunk = chunkIdx + 1
            var samplesPerChunk = stscEntries[0].samplesPerChunk
            for (e in stscEntries) {
                if (e.firstChunk <= oneBasedChunk) {
                    samplesPerChunk = e.samplesPerChunk
                } else {
                    break
                }
            }
            var offset = chunkOffsets[chunkIdx]
            for (s in 0 until samplesPerChunk) {
                if (sampleIdx >= sampleCount) break
                val sz = sampleSizes[sampleIdx]
                val dts = if (sampleIdx < dtsList.size) dtsList[sampleIdx] else 0L
                val cto = if (sampleIdx < cttsOffsets.size) cttsOffsets[sampleIdx] else 0L
                val ptsTicks = (dts + cto - elstMediaTime).coerceAtLeast(0L)
                val ptsUs = (ptsTicks * 1_000_000L) / timescale
                val isSync = syncSet == null || syncSet.contains(sampleIdx + 1)
                samples += Mp4Sample(offset = offset, size = sz, ptsUs = ptsUs, isSync = isSync)
                offset += sz.toLong()
                sampleIdx++
            }
        }
        if (samples.isEmpty()) return null

        val durationTicks = if (mdhdDuration > 0L) mdhdDuration else max(1L, totalSttsTicks)
        val durationSec = max(0.1, durationTicks.toDouble() / timescale.toDouble())
        val fps = (samples.size.toDouble() / durationSec).coerceIn(1.0, 120.0)

        return Mp4VideoTrack(
            mime = codecCfg.mime,
            width = width,
            height = height,
            rotationDegrees = rotation,
            timescale = timescale,
            durationSec = durationSec,
            fps = fps,
            nalLengthSize = codecCfg.nalLengthSize,
            csd0 = codecCfg.csd0,
            csd1 = codecCfg.csd1,
            samples = samples,
        )
    }

    private fun parseMdhd(buf: ByteArray, start: Int, end: Int): Pair<Long, Long> {
        if (start + 20 > end) return 0L to 0L
        val ver = buf[start].toInt() and 0xFF
        return if (ver == 1) {
            if (start + 32 > end) return 0L to 0L
            val ts = u32(buf, start + 20)
            val dur = i64(buf, start + 24)
            ts to dur
        } else {
            val ts = u32(buf, start + 12)
            val dur = u32(buf, start + 16)
            ts to dur
        }
    }

    private fun parseTkhd(buf: ByteArray, start: Int, end: Int): Triple<Int, Int, Int> {
        if (start + 84 > end) return Triple(0, 0, 0)
        val ver = buf[start].toInt() and 0xFF
        val matrixOff = if (ver == 1) start + 52 else start + 40
        val sizeOff = if (ver == 1) start + 88 else start + 76
        if (sizeOff + 8 > end) return Triple(0, 0, 0)

        val a = i32(buf, matrixOff)
        val b = i32(buf, matrixOff + 4)
        val c = i32(buf, matrixOff + 12)
        val d = i32(buf, matrixOff + 16)
        val rot = when {
            a == 0 && b > 0 && c < 0 && d == 0 -> 90
            a < 0 && b == 0 && c == 0 && d < 0 -> 180
            a == 0 && b < 0 && c > 0 && d == 0 -> 270
            else -> 0
        }
        val w = (u32(buf, sizeOff) ushr 16).toInt()
        val h = (u32(buf, sizeOff + 4) ushr 16).toInt()
        return Triple(w, h, rot)
    }

    private fun parseElstMediaTime(buf: ByteArray, start: Int, end: Int): Long {
        if (start + 8 > end) return 0L
        val ver = buf[start].toInt() and 0xFF
        val count = u32(buf, start + 4).toInt()
        var p = start + 8
        for (i in 0 until count) {
            if (ver == 1) {
                if (p + 20 > end) break
                val mediaTime = i64(buf, p + 8)
                if (mediaTime >= 0L) return mediaTime
                p += 20
            } else {
                if (p + 12 > end) break
                val mediaTime = i32(buf, p + 4).toLong()
                if (mediaTime >= 0L) return mediaTime
                p += 12
            }
        }
        return 0L
    }

    private fun parseStsd(buf: ByteArray, start: Int, end: Int): CodecConfig? {
        if (start + 8 > end) return null
        val entryCount = u32(buf, start + 4).toInt()
        if (entryCount <= 0) return null
        for (entry in listBoxes(buf, start + 8, end)) {
            if (entry.type != "avc1" && entry.type != "avc3" && entry.type != "hvc1" && entry.type != "hev1") {
                continue
            }
            // VisualSampleEntry fixed header = 78 bytes before child boxes
            val childStart = entry.dataStart + 78
            if (childStart > entry.end) continue
            val w = u16(buf, entry.dataStart + 24)
            val h = u16(buf, entry.dataStart + 26)
            if (entry.type == "avc1" || entry.type == "avc3") {
                val avcc = findBox(buf, childStart, entry.end, "avcC") ?: continue
                return parseAvcC(buf, avcc.dataStart, avcc.end, w, h)
            } else {
                val hvcc = findBox(buf, childStart, entry.end, "hvcC") ?: continue
                return parseHvcC(buf, hvcc.dataStart, hvcc.end, w, h)
            }
        }
        return null
    }

    private fun parseAvcC(buf: ByteArray, start: Int, end: Int, w: Int, h: Int): CodecConfig? {
        if (start + 7 > end) return null
        val nalLenSize = (buf[start + 4].toInt() and 0x03) + 1
        val numSps = buf[start + 5].toInt() and 0x1F
        var p = start + 6
        val csd0 = ByteArrayOutputStream()
        for (i in 0 until numSps) {
            if (p + 2 > end) return null
            val len = u16(buf, p)
            p += 2
            if (p + len > end) return null
            csd0.write(ANNEX_B_START_CODE)
            csd0.write(buf, p, len)
            p += len
        }
        if (p + 1 > end) return null
        val numPps = buf[p].toInt() and 0xFF
        p += 1
        val csd1 = ByteArrayOutputStream()
        for (i in 0 until numPps) {
            if (p + 2 > end) return null
            val len = u16(buf, p)
            p += 2
            if (p + len > end) return null
            csd1.write(ANNEX_B_START_CODE)
            csd1.write(buf, p, len)
            p += len
        }
        if (csd0.size() == 0) return null
        return CodecConfig(
            mime = "video/avc",
            width = w,
            height = h,
            nalLengthSize = nalLenSize,
            csd0 = csd0.toByteArray(),
            csd1 = if (csd1.size() > 0) csd1.toByteArray() else null,
        )
    }

    private fun parseHvcC(buf: ByteArray, start: Int, end: Int, w: Int, h: Int): CodecConfig? {
        if (start + 23 > end) return null
        val nalLenSize = (buf[start + 21].toInt() and 0x03) + 1
        val numArrays = buf[start + 22].toInt() and 0xFF
        var p = start + 23
        val csd0 = ByteArrayOutputStream()
        for (i in 0 until numArrays) {
            if (p + 3 > end) return null
            val count = u16(buf, p + 1)
            p += 3
            for (j in 0 until count) {
                if (p + 2 > end) return null
                val len = u16(buf, p)
                p += 2
                if (p + len > end) return null
                csd0.write(ANNEX_B_START_CODE)
                csd0.write(buf, p, len)
                p += len
            }
        }
        if (csd0.size() == 0) return null
        return CodecConfig(
            mime = "video/hevc",
            width = w,
            height = h,
            nalLengthSize = nalLenSize,
            csd0 = csd0.toByteArray(),
            csd1 = null,
        )
    }

    private fun parseStsz(buf: ByteArray, start: Int, end: Int): IntArray {
        if (start + 12 > end) return IntArray(0)
        val uniformSize = u32(buf, start + 4).toInt()
        val count = u32(buf, start + 8).toInt()
        if (count <= 0 || count > 2_000_000) return IntArray(0)
        if (uniformSize > 0) return IntArray(count) { uniformSize }
        if (start + 12 + count * 4 > end) return IntArray(0)
        return IntArray(count) { i -> u32(buf, start + 12 + i * 4).toInt() }
    }

    private fun parseStsc(buf: ByteArray, start: Int, end: Int): List<StscEntry> {
        if (start + 8 > end) return emptyList()
        val count = u32(buf, start + 4).toInt()
        if (count <= 0 || start + 8 + count * 12 > end) return emptyList()
        val list = ArrayList<StscEntry>(count)
        for (i in 0 until count) {
            val p = start + 8 + i * 12
            val firstChunk = u32(buf, p).toInt()
            val spc = u32(buf, p + 4).toInt()
            if (firstChunk > 0 && spc > 0) {
                list += StscEntry(firstChunk, spc)
            }
        }
        return list
    }

    private fun parseStco(buf: ByteArray, start: Int, end: Int): LongArray {
        if (start + 8 > end) return LongArray(0)
        val count = u32(buf, start + 4).toInt()
        if (count <= 0 || start + 8 + count * 4 > end) return LongArray(0)
        return LongArray(count) { i -> u32(buf, start + 8 + i * 4) }
    }

    private fun parseCo64(buf: ByteArray, start: Int, end: Int): LongArray {
        if (start + 8 > end) return LongArray(0)
        val count = u32(buf, start + 4).toInt()
        if (count <= 0 || start + 8 + count * 8 > end) return LongArray(0)
        return LongArray(count) { i -> i64(buf, start + 8 + i * 8) }
    }

    private fun parseStts(buf: ByteArray, start: Int, end: Int, sampleCount: Int): Pair<LongArray, Long> {
        val dts = LongArray(sampleCount)
        if (start + 8 > end) return dts to 0L
        val entryCount = u32(buf, start + 4).toInt()
        var idx = 0
        var curDts = 0L
        for (i in 0 until entryCount) {
            val p = start + 8 + i * 8
            if (p + 8 > end) break
            val cnt = u32(buf, p).toInt()
            val delta = u32(buf, p + 4)
            for (j in 0 until cnt) {
                if (idx < sampleCount) dts[idx++] = curDts
                curDts += delta
            }
        }
        return dts to curDts
    }

    private fun parseCtts(buf: ByteArray, start: Int, end: Int, sampleCount: Int): LongArray {
        val out = LongArray(sampleCount)
        if (start + 8 > end) return out
        val ver = buf[start].toInt() and 0xFF
        val entryCount = u32(buf, start + 4).toInt()
        var idx = 0
        for (i in 0 until entryCount) {
            val p = start + 8 + i * 8
            if (p + 8 > end || idx >= sampleCount) break
            val cnt = u32(buf, p).toInt()
            val offset = if (ver == 1) i32(buf, p + 4).toLong() else u32(buf, p + 4)
            for (j in 0 until cnt) {
                if (idx >= sampleCount) break
                out[idx++] = offset
            }
        }
        return out
    }

    private fun parseStss(buf: ByteArray, start: Int, end: Int): Set<Int> {
        if (start + 8 > end) return emptySet()
        val count = u32(buf, start + 4).toInt()
        if (count <= 0 || start + 8 + count * 4 > end) return emptySet()
        val set = HashSet<Int>(count)
        for (i in 0 until count) {
            set.add(u32(buf, start + 8 + i * 4).toInt())
        }
        return set
    }

    private fun findBox(buf: ByteArray, start: Int, end: Int, target: String): BoxRef? {
        for (b in listBoxes(buf, start, end)) {
            if (b.type == target) return b
        }
        return null
    }

    private fun listBoxes(buf: ByteArray, start: Int, end: Int): List<BoxRef> {
        val out = ArrayList<BoxRef>()
        var pos = start
        while (pos + 8 <= end) {
            var size = u32(buf, pos)
            val type = ascii4(buf, pos + 4)
            var hdr = 8
            if (size == 1L) {
                if (pos + 16 > end) break
                size = i64(buf, pos + 8)
                hdr = 16
            } else if (size == 0L) {
                size = (end - pos).toLong()
            }
            if (size < hdr || pos + size > end.toLong()) break
            val boxEnd = pos + size.toInt()
            out += BoxRef(type, pos, pos + hdr, boxEnd)
            pos = boxEnd
        }
        return out
    }

    private fun u16(buf: ByteArray, off: Int): Int =
        ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)

    private fun i32(buf: ByteArray, off: Int): Int =
        ByteBuffer.wrap(buf, off, 4).int

    private fun u32(buf: ByteArray, off: Int): Long =
        i32(buf, off).toLong() and 0xFFFFFFFFL

    private fun i64(buf: ByteArray, off: Int): Long =
        ByteBuffer.wrap(buf, off, 8).long

    private fun ascii4(buf: ByteArray, off: Int): String =
        String(buf, off, 4, Charsets.ISO_8859_1)
}
