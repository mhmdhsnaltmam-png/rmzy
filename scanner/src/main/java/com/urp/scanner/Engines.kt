package com.urp.scanner

import android.content.Context
import com.urp.core.MediaKind

enum class MsMode { NONE, TRASHED, TRASHED_AND_DAMAGED }

/** محرك مركّب من مصادر الفحص. المحركات السبعة أدناه تُعرَّف بتركيبات مختلفة منه. */
class PipelineEngine(
    override val id: String,
    override val title: String,
    private val photos: Boolean,
    private val videos: Boolean,
    private val ms: MsMode,
    private val folders: FolderMode?,
    private val sdOnly: Boolean = false,
    override val needsAllFiles: Boolean = true,
) : BaseEngine() {
    override fun execute(ctx: Context, req: ScanRequest, sink: ScanSink) {
        if (ms != MsMode.NONE) {
            MediaStoreScanner(ctx).scan(photos, videos, ms == MsMode.TRASHED_AND_DAMAGED, sink)
        }
        if (sink.cancelled()) return
        val fs = FolderScanner(ctx)
        if (sdOnly && req.sdTree != null) {
            fs.scanTree(req.sdTree, photos, videos, sink)
            return
        }
        if (folders != null) {
            val roots = if (sdOnly) StorageRoots.removable(ctx) else StorageRoots.all(ctx)
            if (sdOnly && roots.isEmpty()) throw IllegalStateException("لم يتم العثور على بطاقة SD. اختر مجلد البطاقة يدوياً.")
            fs.scan(roots, photos, videos, folders, sink)
        }
    }
}

class RootRawEngine : BaseEngine() {
    override val id = "root_raw"
    override val title = "Root Raw Scan"
    override val needsAllFiles = false
    override fun execute(ctx: Context, req: ScanRequest, sink: ScanSink) {
        val p = req.partition ?: throw IllegalArgumentException("لم يتم اختيار قسم")
        val out = req.rawOutDir ?: throw IllegalArgumentException("لم يتم تحديد مجلد الحفظ")
        if (p.kind == PartitionKind.SD_CARD) {
            // أولاً: استعادة بأسماء الملفات من جداول FAT/exFAT، ثم النحت الخام لما تبقى
            try {
                FsRecoveryScanner().scan(p, out, true, true, sink)
            } catch (e: IllegalStateException) {
                sink.progress("${e.message} — الانتقال إلى النحت الخام", null)
            }
        }
        if (!sink.cancelled()) RootRawScanner().scan(p, out, true, true, sink)
    }
}

class RootCacheEngine : BaseEngine() {
    override val id = "root_cache"
    override val title = "Root Cache Scan"
    override val needsAllFiles = false
    override fun execute(ctx: Context, req: ScanRequest, sink: ScanSink) {
        val out = req.rawOutDir ?: throw IllegalArgumentException("لم يتم تحديد مجلد الحفظ")
        RootCacheScanner().scan(out, true, true, sink)
    }
}

object ScanEngines {
    val quick = PipelineEngine("quick", "Quick Scan", true, true, MsMode.TRASHED, FolderMode.QUICK_TRASH, needsAllFiles = false)
    val deep = PipelineEngine("deep", "Deep Scan", true, true, MsMode.TRASHED_AND_DAMAGED, FolderMode.FULL_ANALYZE)
    val photo = PipelineEngine("photo", "Photo Scan", true, false, MsMode.TRASHED_AND_DAMAGED, FolderMode.FULL_ANALYZE)
    val video = PipelineEngine("video", "Video Scan", false, true, MsMode.TRASHED_AND_DAMAGED, FolderMode.FULL_ANALYZE)
    val sdCard = PipelineEngine("sd", "SD Card Scan", true, true, MsMode.NONE, FolderMode.FULL_ANALYZE, sdOnly = true)
    val deleted = PipelineEngine("deleted", "Deleted Media Scan", true, true, MsMode.TRASHED, FolderMode.TRASH_ONLY)
    val cache = PipelineEngine("cache", "Cache & Thumbnails Scan", true, true, MsMode.NONE, FolderMode.CACHE_ONLY)
    val rootRaw = RootRawEngine()
    val rootCache = RootCacheEngine()
}
