package com.urp.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32

/** بيانات اختبار اصطناعية لمنطق التحليل فقط؛ ليست ملفات محذوفة حقيقية. */
class CarverTest {
    private fun be32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val t = type.toByteArray(Charsets.ISO_8859_1)
        val crc = CRC32().apply { update(t); update(data) }.value.toInt()
        return be32(data.size) + t + data + be32(crc)
    }

    private fun png(): ByteArray =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
            pngChunk("IHDR", ByteArray(13)) + pngChunk("IDAT", ByteArray(2000) { 7 }) + pngChunk("IEND", ByteArray(0))

    private fun jpeg(withEoi: Boolean): ByteArray {
        val app0 = byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0, 16) + ByteArray(14)
        val sos = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 12) + ByteArray(10)
        val data = ByteArray(5000) { 0x11 }
        val head = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app0 + sos + data
        return if (withEoi) head + byteArrayOf(0xFF.toByte(), 0xD9.toByte()) else head
    }

    private fun analyze(t: MediaType, b: ByteArray) =
        MediaAnalyzer.analyze(t, b.size.toLong()) { ByteArrayInputStream(b) }

    @Test fun pngIntact() = assertEquals(IntegrityStatus.INTACT, analyze(MediaType.PNG, png()).status)

    @Test fun pngTruncatedNeedsRepair() {
        val b = png().copyOf(1500)
        assertEquals(IntegrityStatus.NEEDS_REPAIR, analyze(MediaType.PNG, b).status)
    }

    @Test fun jpegIntactAndTruncated() {
        assertEquals(IntegrityStatus.INTACT, analyze(MediaType.JPEG, jpeg(true)).status)
        assertEquals(IntegrityStatus.NEEDS_REPAIR, analyze(MediaType.JPEG, jpeg(false)).status)
    }

    @Test fun jpegRepairProducesIntactFile() {
        val b = jpeg(false)
        val out = File.createTempFile("urp", ".jpg")
        val r = Repair.repair(MediaType.JPEG, b.size.toLong(), { ByteArrayInputStream(b) }, out)
        assertTrue(r.success)
        assertEquals(IntegrityStatus.INTACT, analyze(MediaType.JPEG, out.readBytes()).status)
        out.delete()
    }

    @Test fun carveFromNoiseFindsPng() {
        val noise = ByteArray(3000) { 0x33 }
        val stream = noise + png() + noise
        val src = ByteSource(ByteArrayInputStream(stream))
        assertTrue(src.advanceToCandidate(Signatures.firstBytes))
        val head = ByteArray(16) { src.peek(it).toByte() }
        assertEquals(MediaType.PNG, Signatures.detect(head))
        val sink = ByteArrayOutputStream()
        val r = Carvers.carve(MediaType.PNG, src, sink)
        assertTrue(r.complete)
        assertEquals(png().size, sink.size())
    }

    @Test fun mp4WithoutMoovIsPartial() {
        val ftyp = be32(20) + "ftypisom".toByteArray() + ByteArray(8)
        val mdat = be32(100000) + "mdat".toByteArray() + ByteArray(5000)
        val rep = analyze(MediaType.MP4, ftyp + mdat)
        assertEquals(IntegrityStatus.PARTIAL, rep.status)
    }
}
