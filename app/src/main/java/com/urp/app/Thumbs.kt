package com.urp.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.net.Uri
import android.util.LruCache
import android.util.Size
import com.urp.core.MediaItem
import com.urp.core.MediaKind
import com.urp.core.Source
import java.io.File

/** صور مصغرة حقيقية من الملف نفسه (حتى الملفات المبتورة تُفك جزئياً عندما يسمح المحلل). */
object Thumbs {
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    fun load(ctx: Context, item: MediaItem, px: Int): Bitmap? {
        val key = "${item.id}@$px"
        cache.get(key)?.let { return it }
        val bmp = try {
            when (val s = item.source) {
                is Source.ContentUri -> {
                    val uri = Uri.parse(s.uri)
                    try {
                        ctx.contentResolver.loadThumbnail(uri, Size(px, px), null)
                    } catch (e: Exception) {
                        if (item.type.kind == MediaKind.PHOTO) decodeStream(ctx, uri, px) else null
                    }
                }
                is Source.FilePath ->
                    if (item.type.kind == MediaKind.PHOTO) decodeFile(s.path, px)
                    else ThumbnailUtils.createVideoThumbnail(File(s.path), Size(px, px), null)
            }
        } catch (e: Throwable) {
            null
        }
        bmp?.let { cache.put(key, it) }
        return bmp
    }

    private fun sample(w: Int, h: Int, px: Int): Int {
        var s = 1
        while (w / (s * 2) >= px && h / (s * 2) >= px) s *= 2
        return s
    }

    private fun decodeFile(path: String, px: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0) return null
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample(o.outWidth, o.outHeight, px) })
    }

    private fun decodeStream(ctx: Context, uri: Uri, px: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0) return null
        return ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample(o.outWidth, o.outHeight, px) })
        }
    }
}
