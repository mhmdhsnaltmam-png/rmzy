package com.urp.recovery

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.urp.core.IntegrityReport
import com.urp.core.IntegrityStatus
import com.urp.core.MediaAnalyzer
import com.urp.core.MediaItem
import com.urp.core.Repair
import com.urp.core.SourceOpener
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RecoveryResult(
    val item: MediaItem,
    val ok: Boolean,
    val savedName: String?,
    val verified: IntegrityReport?,
    val message: String,
)

data class RecoveryOutcome(val results: List<RecoveryResult>, val report: String, val destLabel: String)

/** يستعيد الملفات بنسخها (قراءة فقط من المصدر) إلى مجلد جديد، ثم يتحقق منها ويكتب تقريراً. */
class RecoveryManager(private val ctx: Context) {

    private class Created(val out: OutputStream, val name: String, val path: String?, val reopen: () -> InputStream)

    private interface Dest {
        val label: String
        fun create(name: String): Created?
    }

    private class FileDest(val dir: File) : Dest {
        override val label get() = dir.absolutePath
        override fun create(name: String): Created? {
            dir.mkdirs()
            val base = name.substringBeforeLast('.', name)
            val ext = name.substringAfterLast('.', "")
            var f = File(dir, name)
            var n = 1
            while (f.exists()) { // لا نكتب فوق أي ملف أبداً
                f = File(dir, if (ext.isEmpty()) "${base}_$n" else "${base}_$n.$ext")
                n++
            }
            return Created(FileOutputStream(f), f.name, f.absolutePath) { FileInputStream(f) }
        }
    }

    private class TreeDest(val ctx: Context, val tree: DocumentFile) : Dest {
        override val label get() = tree.name ?: tree.uri.toString()
        override fun create(name: String): Created? {
            val doc = tree.createFile("application/octet-stream", name) ?: return null
            val out = ctx.contentResolver.openOutputStream(doc.uri) ?: return null
            return Created(out, doc.name ?: name, null) { ctx.contentResolver.openInputStream(doc.uri)!! }
        }
    }

    fun defaultDir(): File =
        if (android.os.Build.VERSION.SDK_INT >= 30 && android.os.Environment.isExternalStorageManager())
            File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_PICTURES), "UltimateRecovery")
        else File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "Recovered")

    fun recover(
        items: List<MediaItem>,
        destTree: Uri?,
        autoRepair: Boolean,
        onProgress: (Int, Int) -> Unit,
    ): RecoveryOutcome {
        val dest: Dest = destTree?.let { DocumentFile.fromTreeUri(ctx, it)?.let { d -> TreeDest(ctx, d) } }
            ?: FileDest(defaultDir())
        val results = ArrayList<RecoveryResult>()
        for ((i, item) in items.withIndex()) {
            onProgress(i, items.size)
            results.add(recoverOne(item, dest, autoRepair))
        }
        onProgress(items.size, items.size)
        val report = buildReport(results, dest.label)
        dest.create("recovery_report_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.txt")
            ?.let { c -> c.out.use { it.write(report.toByteArray()) } }
        return RecoveryOutcome(results, report, dest.label)
    }

    private fun recoverOne(item: MediaItem, dest: Dest, autoRepair: Boolean): RecoveryResult = try {
        // ملاحظة: المصدر يُفتح للقراءة فقط ولا يُعدَّل ولا يُحذف أبداً.
        val created = dest.create(item.name) ?: return RecoveryResult(item, false, null, null, "تعذر إنشاء الملف في مجلد الحفظ")
        var copied = 0L
        SourceOpener.open(ctx, item.source).use { ins ->
            created.out.use { o ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    copied += n
                }
            }
        }
        created.path?.let { android.media.MediaScannerConnection.scanFile(ctx, arrayOf(it), null, null) }
        val verified = MediaAnalyzer.analyze(item.type, copied, created.reopen)
        val sizeOk = item.size <= 0 || copied == item.size
        var msg = buildString {
            append(if (sizeOk) "نُسخ $copied بايت" else "تحذير: الحجم المنسوخ $copied يختلف عن المتوقع ${item.size}")
            append(" | التحقق: ${verified.note}")
        }
        if (autoRepair && verified.status == IntegrityStatus.NEEDS_REPAIR) {
            val tmp = File.createTempFile("repair", ".tmp", ctx.cacheDir)
            val r = Repair.repair(item.type, copied, created.reopen, tmp)
            if (r.success) {
                val rn = item.name.substringBeforeLast('.', item.name) + "_repaired." + item.name.substringAfterLast('.', item.type.ext)
                val rc = dest.create(rn)
                if (rc != null) {
                    FileInputStream(tmp).use { i2 -> rc.out.use { i2.copyTo(it) } }
                    val v2 = MediaAnalyzer.analyze(item.type, tmp.length(), rc.reopen)
                    msg += " | إصلاح: ${r.note} → ${rc.name} (${v2.note})"
                }
            } else msg += " | تعذر الإصلاح: ${r.note}"
            tmp.delete()
        }
        RecoveryResult(item, sizeOk, created.name, verified, msg)
    } catch (e: Exception) {
        RecoveryResult(item, false, null, null, "فشل: ${e.message ?: e.javaClass.simpleName}")
    }

    private fun buildReport(results: List<RecoveryResult>, dest: String): String = buildString {
        appendLine("Ultimate Recovery Pro - تقرير الاستعادة")
        appendLine("التاريخ: ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())}")
        appendLine("مجلد الحفظ: $dest")
        appendLine("الإجمالي: ${results.size} | نجح: ${results.count { it.ok }} | فشل: ${results.count { !it.ok }}")
        appendLine("سليم بعد الاستعادة: ${results.count { it.verified?.status == IntegrityStatus.INTACT }}")
        appendLine("-----")
        results.forEach { r ->
            appendLine("${if (r.ok) "[OK]" else "[FAIL]"} ${r.item.name} -> ${r.savedName ?: "-"}")
            appendLine("    ${r.message}")
        }
    }
}
