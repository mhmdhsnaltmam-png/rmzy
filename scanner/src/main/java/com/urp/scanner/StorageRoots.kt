package com.urp.scanner

import android.content.Context
import android.os.Environment
import java.io.File

object StorageRoots {
    fun primary(): File = Environment.getExternalStorageDirectory()

    fun all(ctx: Context): List<File> {
        val list = ctx.getExternalFilesDirs(null).filterNotNull().mapNotNull {
            val p = it.absolutePath
            val i = p.indexOf("/Android/data")
            if (i > 0) File(p.substring(0, i)) else null
        }.toMutableList()
        if (list.none { it.path == primary().path }) list.add(0, primary())
        return list.distinctBy { it.path }
    }

    fun removable(ctx: Context): List<File> = all(ctx).filter {
        it.path != primary().path && runCatching { Environment.isExternalStorageRemovable(it) }.getOrDefault(true)
    }

    fun appDirs(ctx: Context): List<String> =
        ctx.getExternalFilesDirs(null).filterNotNull().map { it.absolutePath.substringBefore("/Android/data") + "/Android/data/${ctx.packageName}" }

    private val TRASH_SEGMENTS = setOf(
        ".trash", ".trashed", "trash", "recycle", ".recycle", ".recyclebin", "recyclebin",
        "\$recycle.bin", ".recycle_bin", "deleted", ".deleted", "lost.dir", "recently deleted",
    )

    fun isTrashLike(path: String): Boolean {
        val segs = path.lowercase().split('/')
        if (segs.any { it in TRASH_SEGMENTS || it.startsWith(".trash") }) return true
        val name = segs.last()
        return name.startsWith(".trashed-") || name.startsWith(".pending-")
    }

    /** مجلدات الـ Cache: كاش التطبيقات (Glide/Fresco/المعرض) ومجلدات الحالات في واتساب. */
    fun isCacheLike(path: String): Boolean {
        val l = path.lowercase()
        return l.contains("/cache/") || l.contains("/.cache/") || l.contains("/.statuses/") ||
            l.contains("/image_manager_disk_cache/") || l.contains("/.thumbcache") || l.contains("/glide")
    }

    fun isThumbCache(path: String): Boolean {
        val l = path.lowercase()
        return l.contains("/.thumbnails/") || l.contains("/.thumbs/") || l.contains("/.thumbdata")
    }
}
