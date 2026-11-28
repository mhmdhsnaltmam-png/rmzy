package com.urp.core

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32

data class RepairResult(val success: Boolean, val note: String)

/** محرك إصلاح مستقل. يكتب دائماً إلى ملف جديد ولا يلمس الأصل. */
object Repair {
    fun repair(type: MediaType, size: Long, open: () -> InputStream, out: File): RepairResult = try {
        when (type) {
            MediaType.JPEG -> repairJpeg(size, open, out)
            MediaType.PNG -> repairPng(size, open, out)
            MediaType.MP4, MediaType.MOV, MediaType.M4V, MediaType.GP3 -> repairMp4(size, open, out)
            else -> RepairResult(false, "الإصلاح غير مدعوم لصيغة ${type.label}")
        }
    } catch (e: Exception) {
        out.delete()
        RepairResult(false, "فشل الإصلاح: ${e.message ?: e.javaClass.simpleName}")
    }

    private fun repairJpeg(size: Long, open: () -> InputStream, out: File): RepairResult =
        open().use { ins ->
            val src = ByteSource(ins, total = size, capacity = 1 shl 16)
            FileOutputStream(out).buffered().use { o ->
                val r = Carvers.carve(MediaType.JPEG, src, o, Long.MAX_VALUE)
                if (r.complete) return@use RepairResult(true, "الملف سليم بنيوياً (تم قص أي بيانات زائدة)")
                if (!r.payload) {
                    return@use RepairResult(false, "لا يمكن الإصلاح: التلف قبل بيانات الصورة")
                }
                o.write(0xFF)
                o.write(0xD9)
                RepairResult(true, "تم إلحاق علامة النهاية EOI؛ قد تفقد الأجزاء السفلية من الصورة")
            }
        }.also { if (!it.success) out.delete() }

    private fun writeChunk(o: OutputStream, type: ByteArray, data: ByteArray) {
        fun be(v: Long) {
            o.write((v shr 24).toInt() and 0xFF); o.write((v shr 16).toInt() and 0xFF)
            o.write((v shr 8).toInt() and 0xFF); o.write(v.toInt() and 0xFF)
        }
        val crc = CRC32().apply { update(type); update(data) }
        be(data.size.toLong()); o.write(type); o.write(data); be(crc.value)
    }

    private fun repairPng(size: Long, open: () -> InputStream, out: File): RepairResult =
        open().use { ins ->
            val src = ByteSource(ins, total = size, capacity = 1 shl 16)
            FileOutputStream(out).buffered().use { o ->
                val sig = src.readBytes(8)
                if (sig.size < 8 || sig[0] != 0x89.toByte() || sig[1] != 'P'.code.toByte())
                    return@use RepairResult(false, "توقيع PNG غير صالح")
                o.write(sig)
                var ihdr = false
                var idat = false
                var iend = false
                var repairedCrc = 0
                while (src.ensure(8)) {
                    val hdr = src.readBytes(8)
                    val len = ((hdr[0].toLong() and 0xFF) shl 24) or ((hdr[1].toLong() and 0xFF) shl 16) or
                        ((hdr[2].toLong() and 0xFF) shl 8) or (hdr[3].toLong() and 0xFF)
                    val type = hdr.copyOfRange(4, 8)
                    val tname = String(type, Charsets.ISO_8859_1)
                    if (!tname.all { it in 'A'..'Z' || it in 'a'..'z' } || len > (64L shl 20)) break
                    if (!ihdr && tname != "IHDR") return@use RepairResult(false, "IHDR مفقود")
                    val data = src.readBytes(len.toInt())
                    val crcBytes = if (data.size.toLong() == len) src.readBytes(4) else ByteArray(0)
                    val truncated = data.size.toLong() < len || crcBytes.size < 4
                    if (truncated) {
                        if (tname == "IDAT" && data.isNotEmpty()) {
                            writeChunk(o, type, data); idat = true; repairedCrc++
                        }
                        break
                    }
                    val expect = ((crcBytes[0].toLong() and 0xFF) shl 24) or ((crcBytes[1].toLong() and 0xFF) shl 16) or
                        ((crcBytes[2].toLong() and 0xFF) shl 8) or (crcBytes[3].toLong() and 0xFF)
                    val actual = CRC32().apply { update(type); update(data) }.value
                    if (actual == expect) {
                        writeChunk(o, type, data)
                    } else if (tname == "IDAT") {
                        writeChunk(o, type, data); repairedCrc++
                    } else if (tname[0].isUpperCase()) {
                        if (tname == "IHDR" || tname == "PLTE") return@use RepairResult(false, "جزء حرج ($tname) تالف")
                        writeChunk(o, type, data); repairedCrc++
                    } // الأجزاء الاختيارية التالفة تُحذف
                    if (tname == "IHDR") ihdr = true
                    if (tname == "IDAT") idat = true
                    if (tname == "IEND") { iend = true; break }
                }
                if (!ihdr || !idat) return@use RepairResult(false, "لا توجد بيانات صورة (IDAT) قابلة للإنقاذ")
                if (!iend) writeChunk(o, "IEND".toByteArray(Charsets.ISO_8859_1), ByteArray(0))
                RepairResult(true, "أُعيد بناء ملف PNG (إضافة IEND وإصلاح $repairedCrc جزء)")
            }
        }.also { if (!it.success) out.delete() }

    /** يصلح الفيديو المبتور عندما يكون moov موجوداً: يعدّل حجم mdat المبتور ليطابق الموجود فعلاً. */
    private fun repairMp4(size: Long, open: () -> InputStream, out: File): RepairResult =
        open().use { ins ->
            val src = ByteSource(ins, total = size, capacity = 1 shl 16)
            FileOutputStream(out).buffered().use { o ->
                var sawMoov = false
                var sawMdat = false
                var patched = false
                while (src.ensure(8)) {
                    val h = ByteArray(8) { src.peek(it).toByte() }
                    var sz = ((h[0].toLong() and 0xFF) shl 24) or ((h[1].toLong() and 0xFF) shl 16) or
                        ((h[2].toLong() and 0xFF) shl 8) or (h[3].toLong() and 0xFF)
                    val t = String(h, 4, 4, Charsets.ISO_8859_1)
                    if (!t.all { it.code in 0x20..0x7E || it.code == 0xA9 }) break
                    if (sz == 1L || sz == 0L) {
                        if (t == "mdat" && sz == 0L) { sawMdat = true; o.write(h); src.skip(8); src.copyTo(o, Long.MAX_VALUE); break }
                        return@use RepairResult(false, "حجم atom 64-بت غير مدعوم في الإصلاح")
                    }
                    val remaining = src.remaining()
                    if (sz > remaining) {
                        if (t != "mdat" || !sawMoov) {
                            return@use RepairResult(false, "الفهرس moov مفقود؛ الإصلاح الحقيقي يتطلب ملف فيديو مرجعياً سليماً من نفس الكاميرا (غير مدعوم)")
                        }
                        if (remaining > 0xFFFFFFFFL) return@use RepairResult(false, "الحجم أكبر من المدعوم")
                        val p = remaining
                        o.write(((p shr 24) and 0xFF).toInt()); o.write(((p shr 16) and 0xFF).toInt())
                        o.write(((p shr 8) and 0xFF).toInt()); o.write((p and 0xFF).toInt())
                        o.write(h, 4, 4)
                        src.skip(8)
                        src.copyTo(o, remaining - 8)
                        sawMdat = true; patched = true
                        break
                    }
                    if (t == "moov" || t == "moof") sawMoov = true
                    if (t == "mdat") sawMdat = true
                    src.copyTo(o, sz)
                }
                when {
                    !sawMoov -> RepairResult(false, "الفهرس moov مفقود؛ الإصلاح يتطلب ملفاً مرجعياً (غير مدعوم)")
                    !sawMdat -> RepairResult(false, "بيانات الفيديو (mdat) مفقودة")
                    patched -> RepairResult(true, "تم تصحيح حجم mdat المبتور؛ سيُشغَّل الجزء الموجود فقط")
                    else -> RepairResult(true, "البنية سليمة، لم يلزم تعديل")
                }
            }
        }.also { if (!it.success) out.delete() }
}
