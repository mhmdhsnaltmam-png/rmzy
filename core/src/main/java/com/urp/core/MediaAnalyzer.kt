package com.urp.core

import java.io.InputStream

/** يحلل سلامة ملف صورة/فيديو فعلياً عبر المرور على بنيته، دون أي نتائج وهمية. */
object MediaAnalyzer {
    fun analyze(type: MediaType, size: Long, open: () -> InputStream): IntegrityReport {
        if (size <= 0) return IntegrityReport(IntegrityStatus.PARTIAL, 0, "الملف فارغ")
        if (!Carvers.supports(type))
            return IntegrityReport(IntegrityStatus.UNVERIFIED, null, "لا يوجد محلل بنيوي لهذه الصيغة")
        return try {
            open().use { ins ->
                val src = ByteSource(ins, total = size, capacity = 1 shl 16)
                if (!src.ensure(16)) return@use IntegrityReport(IntegrityStatus.PARTIAL, 0, "الملف أصغر من أي ترويسة صالحة")
                val head = ByteArray(16) { src.peek(it).toByte() }
                val det = Signatures.detect(head)
                    ?: return@use IntegrityReport(IntegrityStatus.PARTIAL, 0, "الترويسة (Header) تالفة أو غير معروفة")
                if (!Carvers.supports(det) || det.kind != type.kind)
                    return@use IntegrityReport(IntegrityStatus.UNVERIFIED, null, "نوع المحتوى لا يطابق الامتداد")
                interpret(det, size, Carvers.carve(det, src, null, Long.MAX_VALUE))
            }
        } catch (e: Exception) {
            IntegrityReport(IntegrityStatus.UNVERIFIED, null, "تعذرت القراءة: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun interpret(type: MediaType, size: Long, r: CarveResult): IntegrityReport {
        if (r.complete && r.length <= size) {
            val extra = size - r.length
            return IntegrityReport(
                IntegrityStatus.INTACT, 100,
                if (extra > 0) "سليم (يوجد $extra بايت زائد بعد نهاية الملف)" else "البنية كاملة وسليمة",
            )
        }
        val pct = r.expected?.takeIf { it > 0 }?.let { (size * 100 / it).toInt().coerceIn(0, 99) }
        return when (type) {
            MediaType.JPEG ->
                if (r.payload) IntegrityReport(IntegrityStatus.NEEDS_REPAIR, pct, "نهاية الصورة (EOI) مفقودة؛ يمكن إصلاحها")
                else IntegrityReport(IntegrityStatus.PARTIAL, 0, "الملف تالف قبل بيانات الصورة")
            MediaType.PNG ->
                if (r.payload) IntegrityReport(IntegrityStatus.NEEDS_REPAIR, pct, "الملف مبتور (لا يوجد IEND)؛ يمكن إصلاحه")
                else IntegrityReport(IntegrityStatus.PARTIAL, 0, "الملف تالف قبل بيانات الصورة")
            MediaType.MP4, MediaType.MOV, MediaType.M4V, MediaType.GP3 ->
                when {
                    r.index && r.expected != null ->
                        IntegrityReport(IntegrityStatus.NEEDS_REPAIR, pct, "الفيديو مبتور لكن الفهرس (moov) موجود؛ يمكن إصلاح الأحجام")
                    !r.index ->
                        IntegrityReport(IntegrityStatus.PARTIAL, pct, "فهرس الفيديو (moov) مفقود؛ الإصلاح يتطلب ملفاً مرجعياً سليماً")
                    else -> IntegrityReport(IntegrityStatus.PARTIAL, pct, "بنية الفيديو غير مكتملة")
                }
            else -> IntegrityReport(IntegrityStatus.PARTIAL, pct, "الملف مبتور أو بنيته غير مكتملة")
        }
    }
}
