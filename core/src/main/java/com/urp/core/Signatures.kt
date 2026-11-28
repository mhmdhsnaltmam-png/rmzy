package com.urp.core

/** كشف نوع الملف عبر Magic Bytes. */
object Signatures {
    /** البايت الأول المحتمل لكل توقيع (ftyp يُفحص عبر الإزاحة 4). */
    val firstBytes = BooleanArray(256).also {
        for (b in intArrayOf(0xFF, 0x89, 'G'.code, 'B'.code, 'R'.code, 0x1A)) it[b] = true
    }

    private fun s(h: ByteArray, off: Int, str: String): Boolean {
        for (i in str.indices) if (h[off + i] != str[i].code.toByte()) return false
        return true
    }

    private fun le32(h: ByteArray, o: Int): Long =
        (h[o].toLong() and 0xFF) or ((h[o + 1].toLong() and 0xFF) shl 8) or
            ((h[o + 2].toLong() and 0xFF) shl 16) or ((h[o + 3].toLong() and 0xFF) shl 24)

    fun detect(h: ByteArray): MediaType? {
        if (h.size < 16) return null
        val b0 = h[0].toInt() and 0xFF
        val b1 = h[1].toInt() and 0xFF
        val b2 = h[2].toInt() and 0xFF
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return MediaType.JPEG
        if (b0 == 0x89 && s(h, 1, "PNG") && h[4].toInt() == 0x0D && h[5].toInt() == 0x0A &&
            h[6].toInt() == 0x1A && h[7].toInt() == 0x0A
        ) return MediaType.PNG
        if (s(h, 0, "GIF8") && (h[4] == '7'.code.toByte() || h[4] == '9'.code.toByte()) && h[5] == 'a'.code.toByte())
            return MediaType.GIF
        if (b0 == 'B'.code && b1 == 'M'.code && le32(h, 6) == 0L && le32(h, 14) in setOf(12L, 40L, 52L, 56L, 64L, 108L, 124L))
            return MediaType.BMP
        if (s(h, 0, "RIFF")) {
            if (s(h, 8, "WEBP")) return MediaType.WEBP
            if (s(h, 8, "AVI ")) return MediaType.AVI
        }
        if (s(h, 4, "ftyp")) {
            val brand = String(h, 8, 4, Charsets.ISO_8859_1)
            return when {
                brand in setOf("heic", "heix", "hevc", "heim", "heis", "hevm", "hevs", "mif1", "msf1") -> MediaType.HEIC
                brand == "qt  " -> MediaType.MOV
                brand.startsWith("3g") -> MediaType.GP3
                brand.startsWith("M4V") -> MediaType.M4V
                brand.startsWith("M4A") || brand.startsWith("M4B") || brand == "F4A " -> null
                brand == "avif" || brand == "avis" -> null
                else -> MediaType.MP4
            }
        }
        if (b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && (h[3].toInt() and 0xFF) == 0xA3) return MediaType.MKV
        if (s(h, 0, "II") && h[2].toInt() == 0x2A && h[3].toInt() == 0) return MediaType.TIFF
        if (s(h, 0, "MM") && h[2].toInt() == 0 && h[3].toInt() == 0x2A) return MediaType.TIFF
        return null
    }
}
