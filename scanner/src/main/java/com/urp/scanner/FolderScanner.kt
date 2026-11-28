package com.urp.scanner

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.urp.core.IntegrityStatus
import com.urp.core.MediaAnalyzer
import com.urp.core.MediaItem
import com.urp.core.MediaKind
import com.urp.core.MediaType
import com.urp.core.Origin
import com.urp.core.Signatures
import com.urp.core.Source
import java.io.File
import java.io.FileInputStream

enum class FolderMode {
    /** مجلدات معروفة فقط: سلة المحذوفات والمصغرات والكاش. */
    QUICK_TRASH,

    /** كل المجلدات، ملفات السلة/المصغرات فقط. */
    TRASH_ONLY,

    /** كل المجلدات: الكاش والمصغرات والسلة. */
    CACHE_ONLY,

    /** كل المجلدات + تحليل سلامة كل ملف وعرض التالف. */
    FULL_ANALYZE,
}

class FolderScanner(private val ctx: Context) {
    private val quickDirs = listOf(
        ".Trash", ".trash", ".thumbnails", ".cache", "DCIM", "Pictures", "Download", "Movies", "WhatsApp", "Telegram",
        "Android/media", "LOST.DIR",
    )

    private fun isSpecial(mode: FolderMode, path: String): Boolean {
        val trash = StorageRoots.isTrashLike(path)
        val thumb = StorageRoots.isThumbCache(path)
        val cache = StorageRoots.isCacheLike(path)
        return when (mode) {
            FolderMode.TRASH_ONLY -> trash || thumb
            else -> trash || thumb || cache
        }
    }

    private fun originOf(path: String): Origin? = when {
        StorageRoots.isThumbCache(path) -> Origin.THUMBNAIL_CACHE
        StorageRoots.isTrashLike(path) -> Origin.TRASH_FOLDER
        StorageRoots.isCacheLike(path) -> Origin.CACHE_FILE
        else -> null
    }

    fun scan(roots: List<File>, photos: Boolean, videos: Boolean, mode: FolderMode, sink: ScanSink) {
        sink.progress("جمع الملفات...", null)
        val own = StorageRoots.appDirs(ctx)
        val candidates = ArrayList<File>()
        var dirs = 0L
        var seen = 0L
        val startDirs = if (mode == FolderMode.QUICK_TRASH)
            roots.flatMap { r -> quickDirs.map { File(r, it) } }.filter { it.isDirectory }
        else roots
        for (dir in startDirs) {
            if (sink.cancelled()) return
            val walk = dir.walkTopDown().maxDepth(if (mode == FolderMode.QUICK_TRASH) 6 else 20)
                .onEnter { d ->
                    dirs++
                    if (dirs % 40 == 0L) sink.progress("جمع الملفات: $dirs مجلد، $seen ملف، مطابق ${candidates.size}", null)
                    // نتجنب الروابط الرمزية (قد تسبب حلقات لا نهائية) ومجلدات التطبيقات المحجوبة
                    (d == dir || !java.nio.file.Files.isSymbolicLink(d.toPath())) &&
                        own.none { d.path.startsWith(it) } &&
                        !d.path.contains("/Android/obb") && !d.path.contains("/Android/data")
                }
                .onFail { _, _ -> }
            for (f in walk) {
                if (sink.cancelled()) return
                seen++
                if (seen % 300 == 0L) sink.progress("جمع الملفات: $dirs مجلد، $seen ملف، مطابق ${candidates.size}", null)
                if (!f.isFile) continue
                val special = isSpecial(mode, f.path)
                if (!special && mode != FolderMode.FULL_ANALYZE) continue
                val extType = MediaType.fromExtension(f.extension)
                if (extType == null && !special) continue
                if (extType != null && !kindOk(extType, photos, videos)) continue
                // ملفات الكاش بدون امتداد: نتجاهل الصغيرة جداً
                if (extType == null && f.length() < 3000) continue
                candidates.add(f)
            }
        }
        val total = candidates.size.coerceAtLeast(1)
        for ((i, f) in candidates.withIndex()) {
            if (sink.cancelled()) return
            if (i % 5 == 0) sink.progress("تحليل الملفات (${i + 1}/${candidates.size})", i.toFloat() / total)
            val size = f.length()
            val type = MediaType.fromExtension(f.extension) ?: detectByHeader(f) ?: continue
            if (!kindOk(type, photos, videos)) continue
            val origin = originOf(f.path)
            if (origin == null && size <= 0) continue
            val report = MediaAnalyzer.analyze(type, size) { FileInputStream(f) }
            val finalOrigin = origin ?: if (report.status == IntegrityStatus.NEEDS_REPAIR || report.status == IntegrityStatus.PARTIAL)
                Origin.DAMAGED_EXISTING else continue
            sink.item(MediaItem("f:${f.path}", Source.FilePath(f.path), f.name, size, f.lastModified(), type, finalOrigin, report))
        }
        sink.progress("اكتمل", 1f)
    }

    private fun kindOk(t: MediaType, photos: Boolean, videos: Boolean) =
        (t.kind == MediaKind.PHOTO && photos) || (t.kind == MediaKind.VIDEO && videos)

    private fun detectByHeader(f: File): MediaType? = try {
        FileInputStream(f).use { ins ->
            val h = ByteArray(16)
            if (ins.read(h) < 16) null else Signatures.detect(h)
        }
    } catch (e: Exception) {
        null
    }

    /** فحص بطاقة SD عبر Storage Access Framework بموافقة المستخدم على المجلد. */
    fun scanTree(tree: Uri, photos: Boolean, videos: Boolean, sink: ScanSink) {
        val root = DocumentFile.fromTreeUri(ctx, tree) ?: return
        sink.progress("جمع ملفات البطاقة...", null)
        class Entry(val doc: DocumentFile, val path: String)
        val found = ArrayList<Entry>()
        val stack = ArrayDeque<Entry>()
        stack.add(Entry(root, root.name ?: ""))
        while (stack.isNotEmpty()) {
            if (sink.cancelled()) return
            val e = stack.removeLast()
            for (d in e.doc.listFiles()) {
                val p = e.path + "/" + (d.name ?: "")
                if (d.isDirectory) stack.add(Entry(d, p))
                else {
                    val t = MediaType.fromExtension((d.name ?: "").substringAfterLast('.', ""))
                    val special = isSpecial(FolderMode.CACHE_ONLY, p)
                    if ((t != null && kindOk(t, photos, videos)) || (t == null && special)) found.add(Entry(d, p))
                }
            }
        }
        val total = found.size.coerceAtLeast(1)
        for ((i, e) in found.withIndex()) {
            if (sink.cancelled()) return
            if (i % 5 == 0) sink.progress("تحليل ملفات البطاقة (${i + 1}/${found.size})", i.toFloat() / total)
            val name = e.doc.name ?: continue
            val size = e.doc.length()
            val uri = e.doc.uri
            val type = MediaType.fromExtension(name.substringAfterLast('.', "")) ?: runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { ins ->
                    val h = ByteArray(16)
                    if (ins.read(h) < 16) null else Signatures.detect(h)
                }
            }.getOrNull() ?: continue
            if (!kindOk(type, photos, videos)) continue
            val origin = originOf(e.path)
            val report = MediaAnalyzer.analyze(type, size) {
                ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException("تعذر الفتح")
            }
            val finalOrigin = origin ?: if (report.status == IntegrityStatus.NEEDS_REPAIR || report.status == IntegrityStatus.PARTIAL)
                Origin.DAMAGED_EXISTING else continue
            sink.item(MediaItem("saf:$uri", Source.ContentUri(uri.toString()), name, size, e.doc.lastModified(), type, finalOrigin, report))
        }
        sink.progress("اكتمل", 1f)
    }
}
