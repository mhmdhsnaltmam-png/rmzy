package com.urp.core

import android.content.Context
import android.net.Uri
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

object SourceOpener {
    /** يفتح المصدر للقراءة فقط. لا يكتب ولا يعدّل أي شيء. */
    fun open(ctx: Context, s: Source): InputStream = when (s) {
        is Source.ContentUri -> ctx.contentResolver.openInputStream(Uri.parse(s.uri))
            ?: throw IOException("تعذر فتح الملف")
        is Source.FilePath -> FileInputStream(s.path)
    }
}
