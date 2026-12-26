package com.artongx.ezwebp

import com.artongx.ezwebp.core.Mp4Demuxer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class Mp4DemuxerTest {

    private fun u32(v: Int): ByteArray = ByteBuffer.allocate(4).putInt(v).array()
    private fun u16(v: Int): ByteArray = ByteBuffer.allocate(2).putShort(v.toShort()).array()

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        for (p in parts) body.write(p)
        val payload = body.toByteArray()
        return ByteArrayOutputStream().apply {
            write(u32(payload.size + 8))
            write(type.toByteArray(Charsets.ISO_8859_1))
            write(payload)
        }.toByteArray()
    }

    private fun fullBox(type: String, version: Int, flags: Int, vararg parts: ByteArray): ByteArray {
        val vf = byteArrayOf(version.toByte(), ((flags ushr 16) and 0xFF).toByte(), ((flags ushr 8) and 0xFF).toByte(), (flags and 0xFF).toByte())
        return box(type, vf, *parts)
    }

    private fun buildSyntheticTwitterMp4(): ByteArray {
        val sps = byteArrayOf(0x67, 0x4D, 0x40, 0x0C, 0xEC.toByte(), 0xA0.toByte())
        val pps = byteArrayOf(0x68, 0xEB.toByte(), 0xE5.toByte(), 0x2C, 0x80.toByte())

        val avcC = box(
            "avcC",
            byteArrayOf(0x01, 0x4D, 0x40, 0x0C, 0xFF.toByte(), 0xE1.toByte()),
            u16(sps.size), sps,
            byteArrayOf(0x01),
            u16(pps.size), pps,
        )

        // VisualSampleEntry fixed body = 78 bytes before child boxes
        val avc1Body = ByteArray(78)
        avc1Body[24] = 0x01; avc1Body[25] = 0x40 // width = 320
        avc1Body[26] = 0x00; avc1Body[27] = 0xF4.toByte() // height = 244
        val avc1 = box("avc1", avc1Body, avcC)
        val stsd = fullBox("stsd", 0, 0, u32(1), avc1)

        val stts = fullBox("stts", 0, 0, u32(1), u32(3), u32(10)) // 3 samples, delta=10 @ timescale 100
        val ctts = fullBox("ctts", 0, 0, u32(3), u32(1), u32(20), u32(1), u32(50), u32(1), u32(0))
        val stss = fullBox("stss", 0, 0, u32(1), u32(1))
        val stsc = fullBox("stsc", 0, 0, u32(1), u32(1), u32(3), u32(1))

        val s0 = ByteArrayOutputStream().apply {
            write(u32(4)); write(byteArrayOf(0x65, 1, 2, 3))
        }.toByteArray()
        val s1 = ByteArrayOutputStream().apply {
            write(u32(3)); write(byteArrayOf(0x41, 4, 5))
        }.toByteArray()
        val s2 = ByteArrayOutputStream().apply {
            write(u32(3)); write(byteArrayOf(0x41, 6, 7))
        }.toByteArray()
        val stsz = fullBox("stsz", 0, 0, u32(0), u32(3), u32(s0.size), u32(s1.size), u32(s2.size))

        val ftyp = box("ftyp", "iso5".toByteArray(), u32(512), "iso6mp41".toByteArray())
        val mvhd = fullBox("mvhd", 0, 0, ByteArray(96))
        val tkhd = fullBox("tkhd", 0, 3, ByteArray(80)).also { arr ->
            // Identity matrix at payload offset 40 (box offset 8+4+40=52): a=1.0, d=1.0
            ByteBuffer.wrap(arr, 48, 4).putInt(0x00010000)
            ByteBuffer.wrap(arr, 64, 4).putInt(0x00010000)
            // width/height 16.16 fixed point at end
            ByteBuffer.wrap(arr, arr.size - 8, 4).putInt(320 shl 16)
            ByteBuffer.wrap(arr, arr.size - 4, 4).putInt(244 shl 16)
        }
        val elst = fullBox("elst", 0, 0, u32(1), u32(260), u32(20), u32(0x00010000))
        val edts = box("edts", elst)
        val mdhd = fullBox("mdhd", 0, 0, u32(0), u32(0), u32(100), u32(260), u32(0))
        val hdlr = fullBox("hdlr", 0, 0, u32(0), "vide".toByteArray(), ByteArray(12), "Twitter-vork muxer\u0000".toByteArray())

        // Build placeholder stco, then patch exact mdat payload offset
        val placeholderStco = fullBox("stco", 0, 0, u32(1), u32(0))
        val stbl = box("stbl", stsd, stts, stss, ctts, stsc, stsz, placeholderStco)
        val minf = box("minf", fullBox("vmhd", 0, 1, ByteArray(8)), stbl)
        val mdia = box("mdia", mdhd, hdlr, minf)
        val trak = box("trak", tkhd, edts, mdia)
        val moov = box("moov", mvhd, trak)
        val mdatOffset = ftyp.size + moov.size + 8

        val patchedStco = fullBox("stco", 0, 0, u32(1), u32(mdatOffset))
        val patchedStbl = box("stbl", stsd, stts, stss, ctts, stsc, stsz, patchedStco)
        val patchedMinf = box("minf", fullBox("vmhd", 0, 1, ByteArray(8)), patchedStbl)
        val patchedMdia = box("mdia", mdhd, hdlr, patchedMinf)
        val patchedTrak = box("trak", tkhd, edts, patchedMdia)
        val patchedMoov = box("moov", mvhd, patchedTrak)
        val mdat = box("mdat", s0, s1, s2)

        return ByteArrayOutputStream().apply {
            write(ftyp)
            write(patchedMoov)
            write(mdat)
        }.toByteArray()
    }

    @Test
    fun parse_readsTwitterIso5MetadataAndNormalizesElstPts() {
        val mp4 = buildSyntheticTwitterMp4()
        val track = Mp4Demuxer.parse(mp4)
        assertNotNull(track)
        track!!

        assertEquals("video/avc", track.mime)
        assertEquals(320, track.width)
        assertEquals(244, track.height)
        assertEquals(2.6, track.durationSec, 0.01)
        assertEquals(4, track.nalLengthSize)
        assertEquals(3, track.samples.size)

        // Annex-B SPS & PPS start codes
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x67), track.csd0.copyOfRange(0, 5))
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x68), track.csd1!!.copyOfRange(0, 5))

        // Sample 0: dts=0 + cto=20 - elst=20 => 0us; sample 1: dts=10 + cto=50 - elst=20 => 400_000us
        assertEquals(0L, track.samples[0].ptsUs)
        assertTrue(track.samples[0].isSync)
        assertEquals(400_000L, track.samples[1].ptsUs)
        assertEquals(0L, track.samples[2].ptsUs)

        // Sample bytes match s0 and convert cleanly to Annex-B
        val s0 = track.samples[0]
        val raw0 = mp4.copyOfRange(s0.offset.toInt(), s0.offset.toInt() + s0.size)
        val annexB = Mp4Demuxer.avccSampleToAnnexB(raw0, track.nalLengthSize)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x65, 1, 2, 3), annexB)
    }
}
