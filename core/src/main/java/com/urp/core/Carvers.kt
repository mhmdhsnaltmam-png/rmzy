package com.urp.core

import java.io.OutputStream

class CarveResult(
    val length: Long,
    val complete: Boolean,
    val expected: Long? = null,
    val payload: Boolean = false,
    val index: Boolean = false,
)

/**
 * محللات بنيوية للصيغ. تُستخدم لثلاثة أغراض بنفس الشيفرة:
 * 1) النحت من البيانات الخام (sink != null)  2) تحليل سلامة الملف (sink == null)  3) الإصلاح.
 */
object Carvers {
    fun supports(t: MediaType) = t != MediaType.TIFF && t != MediaType.DNG && t != MediaType.RAW

    fun maxSize(t: MediaType): Long = if (t.kind == MediaKind.PHOTO) 200L shl 20 else 8L shl 30

    fun minSize(t: MediaType): Long = when (t) {
        MediaType.JPEG, MediaType.BMP -> 4096
        MediaType.PNG -> 1024
        MediaType.GIF -> 512
        MediaType.WEBP -> 2048
        MediaType.HEIC -> 8192
        else -> 200L * 1024
    }

    fun carve(type: MediaType, src: ByteSource, sink: OutputStream?, max: Long = maxSize(type)): CarveResult {
        val c = Ctx(src, sink, max)
        return when (type) {
            MediaType.JPEG -> jpeg(c)
            MediaType.PNG -> png(c)
            MediaType.GIF -> gif(c)
            MediaType.BMP -> bmp(c)
            MediaType.WEBP, MediaType.AVI -> riff(c)
            MediaType.MP4, MediaType.MOV, MediaType.M4V, MediaType.GP3, MediaType.HEIC -> bmff(c)
            MediaType.MKV, MediaType.WEBM -> mkv(c)
            else -> CarveResult(0, false)
        }
    }

    private class Ctx(val src: ByteSource, val sink: OutputStream?, val max: Long) {
        var len = 0L
        var payload = false
        var index = false

        fun room(n: Long) = n <= max - len

        fun copy(n: Long): Long {
            val c = if (sink == null) src.discard(n) else src.copyTo(sink, n)
            len += c
            return c
        }

        fun byte(): Int {
            val b = src.read()
            if (b >= 0) {
                sink?.write(b)
                len++
            }
            return b
        }

        fun be32(i: Int): Long =
            (src.peek(i).toLong() shl 24) or (src.peek(i + 1).toLong() shl 16) or
                (src.peek(i + 2).toLong() shl 8) or src.peek(i + 3).toLong()

        fun be64(i: Int): Long = (be32(i) shl 32) or be32(i + 4)

        fun le32(i: Int): Long =
            src.peek(i).toLong() or (src.peek(i + 1).toLong() shl 8) or
                (src.peek(i + 2).toLong() shl 16) or (src.peek(i + 3).toLong() shl 24)

        fun res(done: Boolean, expected: Long? = null) = CarveResult(len, done, expected, payload, index)
    }

    // ---------- JPEG: المرور على المقاطع (segments) فلا تخدعنا الصور المصغرة داخل EXIF ----------
    private fun jpeg(c: Ctx): CarveResult {
        if (c.copy(2) < 2) return c.res(false)
        while (true) {
            if (c.len > c.max) return c.res(false)
            if (!c.src.ensure(2)) return c.res(false)
            if (c.src.peek(0) != 0xFF) return c.res(false)
            val m = c.src.peek(1)
            when {
                m == 0xFF -> c.copy(1)
                m == 0xD9 -> {
                    c.copy(2)
                    return c.res(true)
                }
                m == 0x00 -> return c.res(false)
                m == 0x01 || m in 0xD0..0xD8 -> c.copy(2)
                else -> {
                    if (!c.src.ensure(4)) return c.res(false)
                    val l = (c.src.peek(2) shl 8) or c.src.peek(3)
                    if (l < 2) return c.res(false)
                    val n = 2L + l
                    if (c.copy(n) < n) return c.res(false)
                    if (m == 0xDA) {
                        c.payload = true
                        // بيانات مشفرة بالإنتروبي حتى أول علامة حقيقية
                        while (true) {
                            if (c.len > c.max) return c.res(false)
                            if (!c.src.ensure(1)) return c.res(false)
                            val a = c.src.available()
                            var k = 0
                            while (k < a && c.src.peek(k) != 0xFF) k++
                            if (k > 0) {
                                c.copy(k.toLong())
                                continue
                            }
                            if (!c.src.ensure(2)) return c.res(false)
                            val b1 = c.src.peek(1)
                            if (b1 == 0x00 || b1 in 0xD0..0xD7) c.copy(2) else break
                        }
                    }
                }
            }
        }
    }

    // ---------- PNG ----------
    private fun png(c: Ctx): CarveResult {
        if (c.copy(8) < 8) return c.res(false)
        while (true) {
            if (!c.src.ensure(8)) return c.res(false)
            val l = c.be32(0)
            val t = String(CharArray(4) { c.src.peek(4 + it).toChar() })
            if (!t.all { it in 'A'..'Z' || it in 'a'..'z' }) return c.res(false)
            val total = 12L + l
            if (!c.room(total)) return c.res(false)
            if (c.copy(total) < total) {
                if (t == "IDAT") c.payload = true // مبتور داخل بيانات الصورة: قابل للإصلاح
                return c.res(false)
            }
            if (t == "IDAT") c.payload = true
            if (t == "IEND") return c.res(true)
        }
    }

    // ---------- GIF ----------
    private fun gif(c: Ctx): CarveResult {
        if (!c.src.ensure(13)) return c.res(false)
        val flags = c.src.peek(10)
        if (c.copy(13) < 13) return c.res(false)
        if (flags and 0x80 != 0) {
            val n = 3L shl ((flags and 7) + 1)
            if (c.copy(n) < n) return c.res(false)
        }
        fun subBlocks(): Boolean {
            while (true) {
                if (c.len > c.max) return false
                val s = c.byte()
                if (s < 0) return false
                if (s == 0) return true
                if (c.copy(s.toLong()) < s) return false
            }
        }
        while (true) {
            when (c.byte()) {
                0x3B -> return c.res(true)
                0x21 -> {
                    if (c.byte() < 0) return c.res(false)
                    if (!subBlocks()) return c.res(false)
                }
                0x2C -> {
                    if (!c.src.ensure(9)) return c.res(false)
                    val f = c.src.peek(8)
                    if (c.copy(9) < 9) return c.res(false)
                    if (f and 0x80 != 0) {
                        val n = 3L shl ((f and 7) + 1)
                        if (c.copy(n) < n) return c.res(false)
                    }
                    if (c.byte() < 0) return c.res(false)
                    if (!subBlocks()) return c.res(false)
                    c.payload = true
                }
                else -> return c.res(false)
            }
        }
    }

    // ---------- BMP ----------
    private fun bmp(c: Ctx): CarveResult {
        if (!c.src.ensure(14)) return c.res(false)
        val size = c.le32(2)
        if (size < 54 || size > c.max) return c.res(false)
        val got = c.copy(size)
        c.payload = got > 54
        return c.res(got == size, size)
    }

    // ---------- RIFF (WEBP / AVI) ----------
    private fun riff(c: Ctx): CarveResult {
        if (!c.src.ensure(12)) return c.res(false)
        val total = c.le32(4) + 8
        if (total < 12 || total > c.max) return c.res(false)
        val got = c.copy(total)
        c.payload = got > 12
        return c.res(got == total, total)
    }

    // ---------- ISO BMFF (MP4 / MOV / 3GP / M4V / HEIC): تحليل Atoms ----------
    private val KNOWN_ATOMS = setOf(
        "moov", "mdat", "free", "skip", "wide", "moof", "mfra", "uuid", "pnot",
        "meta", "sidx", "styp", "udta", "junk", "pdin", "ssix", "prft", "emsg",
    )

    private fun bmff(c: Ctx): CarveResult {
        var first = true
        var sawMdat = false
        while (true) {
            if (!c.src.ensure(8)) break
            var size = c.be32(0)
            val t = String(CharArray(4) { c.src.peek(4 + it).toChar() })
            if (!t.all { it.code in 0x20..0x7E || it.code == 0xA9 }) break
            if (first) {
                if (t != "ftyp") return c.res(false)
            } else if (t !in KNOWN_ATOMS) break
            var header = 8
            if (size == 1L) {
                if (!c.src.ensure(16)) return c.res(false)
                size = c.be64(8)
                header = 16
            }
            if (size == 0L) {
                // atom يمتد إلى نهاية الملف: ممكن فقط عند تحليل ملف موجود
                if (c.sink != null) return c.res(false)
                c.copy(Long.MAX_VALUE / 2)
                if (t == "mdat") sawMdat = true
                break
            }
            if (size < header) return c.res(false)
            val before = c.len
            if (!c.room(size)) return c.res(false)
            val got = c.copy(size)
            if (got < size) {
                c.payload = sawMdat || (t == "mdat" && got > header)
                return c.res(false, before + size)
            }
            when (t) {
                "moov", "moof", "meta" -> c.index = true
                "mdat" -> sawMdat = true
            }
            first = false
        }
        c.payload = sawMdat
        return c.res(c.index && sawMdat)
    }

    // ---------- Matroska / WebM (EBML) ----------
    private class Vint(val value: Long, val n: Int, val unknown: Boolean)

    private fun vint(c: Ctx): Vint? {
        if (!c.src.ensure(1)) return null
        val b = c.src.peek(0)
        if (b == 0) return null
        val n = Integer.numberOfLeadingZeros(b) - 23
        if (!c.src.ensure(n)) return null
        var v = (b and ((1 shl (8 - n)) - 1)).toLong()
        for (i in 1 until n) v = (v shl 8) or c.src.peek(i).toLong()
        return Vint(v, n, v == (1L shl (7 * n)) - 1)
    }

    private fun mkv(c: Ctx): CarveResult {
        if (!c.src.ensure(4)) return c.res(false)
        c.copy(4)
        val h = vint(c) ?: return c.res(false)
        if (c.copy(h.n.toLong()) < h.n) return c.res(false)
        if (h.value > (1L shl 20)) return c.res(false)
        if (c.copy(h.value) < h.value) return c.res(false)
        if (!c.src.ensure(4)) return c.res(false)
        if (c.src.peek(0) != 0x18 || c.src.peek(1) != 0x53 || c.src.peek(2) != 0x80 || c.src.peek(3) != 0x67)
            return c.res(false)
        c.copy(4)
        val s = vint(c) ?: return c.res(false)
        if (c.copy(s.n.toLong()) < s.n) return c.res(false)
        c.index = true
        if (s.unknown) {
            c.payload = true
            return c.res(false)
        }
        val before = c.len
        if (!c.room(s.value)) return c.res(false)
        val got = c.copy(s.value)
        c.payload = got > 0
        return c.res(got == s.value, before + s.value)
    }
}
