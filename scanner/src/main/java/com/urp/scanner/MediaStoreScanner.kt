package com.urp.scanner

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import com.urp.core.IntegrityStatus
import com.urp.core.MediaAnalyzer
import com.urp.core.MediaItem
import com.urp.core.MediaKind
import com.urp.core.MediaType
import com.urp.core.Origin
import com.urp.core.Source
import java.io.IOException

/**
 * فحص MediaStore: العناصر في سلة المحذوفات (Android 11+) وتحليل سلامة الملفات الموجودة.
 * ملاحظة: ما يظهر من سلة تطبيقات أخرى يعتمد على صلاحيات الجهاز والشركة المصنّعة.
 */
class MediaStoreScanner(private val ctx: Context) {
    fun scan(photos: Boolean, videos: Boolean, analyzeExisting: Boolean, sink: ScanSink) {
        val targets = buildList {
            if (photos) add(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) to MediaKind.PHOTO)
            if (videos) add(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) to MediaKind.VIDEO)
        }
        for ((base, kind) in targets) {
            if (Build.VERSION.SDK_INT >= 30) query(base, kind, true, sink)
            if (analyzeExisting) query(base, kind, false, sink)
        }
    }

    private fun query(base: android.net.Uri, kind: MediaKind, trashed: Boolean, sink: ScanSink) {
        val proj = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.MIME_TYPE,
        )
        val cursor = if (Build.VERSION.SDK_INT >= 30) {
            val b = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
            }
            ctx.contentResolver.query(base, proj, b, null)
        } else ctx.contentResolver.query(base, proj, null, null, null)
        val label = (if (kind == MediaKind.PHOTO) "صور" else "فيديو") + if (trashed) " - المحذوفات" else " - تحليل السلامة"
        cursor?.use { c ->
            val total = c.count.coerceAtLeast(1)
            var i = 0
            while (c.moveToNext()) {
                if (sink.cancelled()) return
                i++
                if (i % 10 == 0) sink.progress("MediaStore: $label", i.toFloat() / total)
                val id = c.getLong(0)
                val name = c.getString(1) ?: continue
                val size = c.getLong(2)
                val date = c.getLong(3) * 1000
                val type = MediaType.fromExtension(name.substringAfterLast('.', ""))
                    ?: MediaType.fromMime(c.getString(4)) ?: continue
                if (type.kind != kind) continue
                val uri = ContentUris.withAppendedId(base, id)
                val report = MediaAnalyzer.analyze(type, size) {
                    ctx.contentResolver.openInputStream(uri) ?: throw IOException("لا يمكن فتح الملف")
                }
                val emit = trashed || report.status == IntegrityStatus.NEEDS_REPAIR || report.status == IntegrityStatus.PARTIAL
                if (emit) {
                    sink.item(
                        MediaItem(
                            "ms:$uri", Source.ContentUri(uri.toString()), name, size, date, type,
                            if (trashed) Origin.MEDIASTORE_TRASH else Origin.DAMAGED_EXISTING, report,
                        ),
                    )
                }
            }
        }
    }
}
