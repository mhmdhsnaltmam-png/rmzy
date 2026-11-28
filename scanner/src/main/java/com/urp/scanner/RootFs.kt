package com.urp.scanner

import com.urp.core.MediaAnalyzer
import com.urp.core.MediaItem
import com.urp.core.MediaKind
import com.urp.core.MediaType
import com.urp.core.Origin
import com.urp.core.Signatures
import com.urp.core.Source
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.GregorianCalendar

private fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF
private fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
private fun ByteArray.u32(i: Int): Long =
    u8(i).toLong() or (u8(i + 1).toLong() shl 8) or (u8(i + 2).toLong() shl 16) or (u8(i + 3).toLong() shl 24)
private fun ByteArray.u64(i: Int): Long = u32(i) or (u32(i + 4) shl 32)

private fun dosToMillis(date: Int, time: Int): Long? = try {
    GregorianCalendar(1980 + (date shr 9), ((date shr 5) and 15) - 1, date and 31, time shr 11, (time shr 5) and 63, (time and 31) * 2)
        .timeInMillis
} catch (e: Exception) {
    null
}

/** قراءة عشوائية للقسم بصلاحية Root عبر dd (قراءة فقط) مع ذاكرة تخزين مؤقتة بقطع 1MB. */
class RootBlockReader(private val dev: String, val devSize: Long) {
    init {
        require(RootShell.isSafeBlockPath(dev)) { "مسار القسم غير صالح" }
    }

    private val ch = 1 shl 20
    private val cache = object : LinkedHashMap<Long, ByteArray>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = this.size > 48
    }

    private fun chunk(i: Long): ByteArray = cache.getOrPut(i) {
        val p = ProcessBuilder("su", "-c", "dd if=$dev bs=1048576 skip=$i count=1 2>/dev/null").start()
        val b = p.inputStream.readBytes()
        p.waitFor()
        b
    }

    fun read(off: Long, len: Int): ByteArray {
        val out = ByteArray(len)
        var done = 0
        while (done < len) {
            val pos = off + done
            val c = chunk(pos / ch)
            val inChunk = (pos % ch).toInt()
            if (inChunk >= c.size) break
            val n = minOf(len - done, c.size - inChunk)
            System.arraycopy(c, inChunk, out, done, n)
            done += n
        }
        return if (done == len) out else out.copyOf(done)
    }

    /** ينسخ len بايت بدءاً من off إلى sink. يستخدم أكبر bs يقسم الإزاحة. */
    fun copyTo(off: Long, len: Long, sink: OutputStream, cancelled: () -> Boolean): Long {
        var bs = 512L
        while (bs < (1L shl 20) && off % (bs * 2) == 0L) bs *= 2
        val count = (len + bs - 1) / bs
        val p = ProcessBuilder("su", "-c", "dd if=$dev bs=$bs skip=${off / bs} count=$count 2>/dev/null").start()
        var left = len
        val buf = ByteArray(1 shl 16)
        try {
            while (left > 0 && !cancelled()) {
                val n = p.inputStream.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                sink.write(buf, 0, n)
                left -= n
            }
        } finally {
            p.destroy()
        }
        return len - left
    }
}

/**
 * استعادة الملفات المحذوفة من FAT32 وexFAT (بطاقات SD عادةً) بأسمائها وتواريخها.
 * يعتمد على أن الملف المحذوف كان متجاوراً (غير مجزأ) وأن مجموعاته لم يُكتب فوقها.
 * يتخطى الملفات التي تغيّر رأسها أو تداخلت مع مساحة مستخدمة حالياً.
 */
class FsRecoveryScanner {
    private lateinit var rd: RootBlockReader
    private lateinit var outDir: File
    private lateinit var sink: ScanSink
    private var photos = true
    private var videos = true
    var found = 0
        private set
    private var scannedEntries = 0L

    fun scan(part: RawPartition, outDir: File, photos: Boolean, videos: Boolean, sink: ScanSink) {
        this.rd = RootBlockReader(part.path, part.sizeBytes)
        this.outDir = outDir
        this.sink = sink
        this.photos = photos
        this.videos = videos
        outDir.mkdirs()
        val bases = ArrayList<Long>()
        bases.add(0L)
        val s0 = rd.read(0, 512)
        if (s0.size == 512 && s0.u8(510) == 0x55 && s0.u8(511) == 0xAA) {
            for (i in 0..3) {
                val o = 446 + 16 * i
                val type = s0.u8(o + 4)
                val start = s0.u32(o + 8) * 512
                if (type != 0 && start > 0 && type != 0xEE) bases.add(start)
            }
        }
        var handled = false
        for (base in bases) {
            if (sink.cancelled()) return
            val boot = rd.read(base, 512)
            if (boot.size < 512) continue
            val sig = String(boot, 3, 8, Charsets.ISO_8859_1)
            if (sig == "EXFAT   ") {
                sink.progress("exFAT: قراءة المجلدات", null)
                ExFat(base, boot).walkRoot(); handled = true
            } else if (String(boot, 82, 8, Charsets.ISO_8859_1) == "FAT32   ") {
                sink.progress("FAT32: قراءة المجلدات", null)
                Fat32(base, boot).walkRoot(); handled = true
            }
        }
        if (!handled) throw IllegalStateException("نظام ملفات غير مدعوم (المدعوم FAT32 وexFAT فقط)")
        sink.progress("اكتمل فحص نظام الملفات: $found ملف", 1f)
    }

    private fun kindOk(t: MediaType) = (t.kind == MediaKind.PHOTO && photos) || (t.kind == MediaKind.VIDEO && videos)

    private fun safeName(n: String): String =
        n.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim().ifEmpty { "file" }

    /** يستخرج الملف من (offset,size) بعد التحقق من الترويسة، ويصدر العنصر. */
    private fun recover(name: String, offset: Long, size: Long, date: Long?) {
        if (size < 2048 || size > (8L shl 30) || offset < 0 || offset + size > rd.devSize) return
        val head = rd.read(offset, 16)
        if (head.size < 16) return
        val type = Signatures.detect(head) ?: return
        if (!kindOk(type)) return
        var fname = safeName(name)
        if (MediaType.fromExtension(fname.substringAfterLast('.', "")) != type) fname = fname.substringBeforeLast('.', fname) + "." + type.ext
        var f = File(outDir, fname)
        var n = 1
        while (f.exists()) {
            f = File(outDir, fname.substringBeforeLast('.') + "_$n." + type.ext); n++
        }
        val got = FileOutputStream(f).buffered().use { rd.copyTo(offset, size, it) { sink.cancelled() } }
        if (got < size) { f.delete(); return }
        val rep = MediaAnalyzer.analyze(type, f.length()) { FileInputStream(f) }
        found++
        sink.item(MediaItem("fs:${f.path}", Source.FilePath(f.path), f.name, f.length(), date, type, Origin.FS_DELETED, rep))
        sink.progress("وُجد $found ملف محذوف (فحص $scannedEntries مدخلاً)", null)
    }

    // ---------------- exFAT ----------------
    private inner class ExFat(val base: Long, boot: ByteArray) {
        val bps = 1 shl boot.u8(108)
        val cs = bps.toLong() shl boot.u8(109)
        val fatOff = base + boot.u32(80) * bps
        val heapOff = base + boot.u32(88) * bps
        val clusterCount = boot.u32(92)
        val rootCluster = boot.u32(96)

        fun clusterOffset(c: Long) = heapOff + (c - 2) * cs

        fun nextCluster(c: Long): Long {
            val b = rd.read(fatOff + c * 4, 4)
            return if (b.size < 4) 0xFFFFFFFFL else b.u32(0)
        }

        fun readDir(first: Long, noChain: Boolean, length: Long): ByteArray {
            val max = 64L shl 20
            val out = java.io.ByteArrayOutputStream()
            var c = first
            var left = if (noChain && length > 0) length else Long.MAX_VALUE
            var guard = 0
            while (c >= 2 && c < clusterCount + 2 && left > 0 && out.size() < max && guard++ < 200000) {
                val b = rd.read(clusterOffset(c), cs.toInt())
                out.write(b)
                left -= cs
                if (b.size < cs) break
                c = if (noChain) c + 1 else nextCluster(c).also { if (it >= 0xFFFFFFF8L || it == 0L) left = 0 }
            }
            return out.toByteArray()
        }

        fun walkRoot() = walk(rootCluster, false, 0, 0)

        fun walk(first: Long, noChain: Boolean, length: Long, depth: Int) {
            if (depth > 12 || sink.cancelled()) return
            val d = readDir(first, noChain, length)
            var i = 0
            while (i + 32 <= d.size && !sink.cancelled()) {
                val t = d.u8(i)
                if (t == 0x00) break
                if (t == 0x85 || t == 0x05) {
                    val sc = d.u8(i + 1)
                    if (i + 32 * (sc + 1) > d.size) break
                    scannedEntries++
                    val deleted = t == 0x05
                    val attrs = d.u16(i + 4)
                    val ts = d.u32(i + 12)
                    var cl = 0L; var valid = 0L; var dataLen = 0L; var nc = false
                    val name = StringBuilder()
                    for (k in 1..sc) {
                        val o = i + 32 * k
                        when (d.u8(o) and 0x7F) {
                            0x40 -> {
                                nc = d.u8(o + 1) and 2 != 0
                                valid = d.u64(o + 8); cl = d.u32(o + 20); dataLen = d.u64(o + 24)
                            }
                            0x41 -> for (j in 0 until 15) {
                                val ch = d.u16(o + 2 + 2 * j)
                                if (ch == 0) break
                                name.append(ch.toChar())
                            }
                        }
                    }
                    if (attrs and 0x10 != 0) {
                        if (!deleted) walk(cl, nc, dataLen, depth + 1)
                    } else if (deleted && cl >= 2 && cl < clusterCount + 2) {
                        val size = if (valid in 1..dataLen) valid else dataLen
                        recover(name.toString().ifEmpty { "deleted_$cl" }, clusterOffset(cl), size,
                            dosToMillis((ts shr 16).toInt() and 0xFFFF, (ts and 0xFFFF).toInt()))
                    }
                    i += 32 * (sc + 1)
                } else i += 32
            }
        }
    }

    // ---------------- FAT32 ----------------
    private inner class Fat32(val base: Long, boot: ByteArray) {
        val bps = boot.u16(11)
        val spc = boot.u8(13)
        val cs = (bps * spc).toLong()
        val reserved = boot.u16(14)
        val nFats = boot.u8(16)
        val spf = boot.u32(36)
        val rootCluster = boot.u32(44)
        val fatStart = base + reserved.toLong() * bps
        val dataStart = base + (reserved + nFats * spf) * bps
        val maxCluster = (rd.devSize - dataStart) / cs + 2

        fun clusterOffset(c: Long) = dataStart + (c - 2) * cs

        fun nextCluster(c: Long): Long {
            val b = rd.read(fatStart + c * 4, 4)
            return if (b.size < 4) 0x0FFFFFFFL else b.u32(0) and 0x0FFFFFFFL
        }

        fun readDir(first: Long): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            var c = first
            var guard = 0
            while (c >= 2 && c < maxCluster && out.size() < (64 shl 20) && guard++ < 200000) {
                val b = rd.read(clusterOffset(c), cs.toInt())
                out.write(b)
                if (b.size < cs) break
                val n = nextCluster(c)
                if (n >= 0x0FFFFFF8L || n < 2) break
                c = n
            }
            return out.toByteArray()
        }

        /** هل مجموعات الملف المحذوف ما زالت حرة (غير مستخدمة)؟ */
        fun clustersFree(start: Long, n: Long): Boolean {
            if (n > 2_000_000 || start + n > maxCluster) return false
            val b = rd.read(fatStart + start * 4, (n * 4).toInt())
            if (b.size < n * 4) return false
            for (k in 0 until n.toInt()) if (b.u32(k * 4) and 0x0FFFFFFFL != 0L) return false
            return true
        }

        fun walkRoot() = walk(rootCluster, 0)

        fun walk(first: Long, depth: Int) {
            if (depth > 12 || sink.cancelled()) return
            val d = readDir(first)
            val lfn = ArrayList<String>()
            var i = 0
            while (i + 32 <= d.size && !sink.cancelled()) {
                val b0 = d.u8(i)
                if (b0 == 0x00) break
                val attr = d.u8(i + 11)
                if (attr == 0x0F) {
                    val sb = StringBuilder()
                    val offs = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
                    for (o in offs) {
                        val ch = d.u16(i + o)
                        if (ch == 0 || ch == 0xFFFF) break
                        sb.append(ch.toChar())
                    }
                    lfn.add(sb.toString())
                    i += 32; continue
                }
                scannedEntries++
                val deleted = b0 == 0xE5
                val cl = (d.u16(i + 20).toLong() shl 16) or d.u16(i + 26).toLong()
                val size = d.u32(i + 28)
                val date = dosToMillis(d.u16(i + 24), d.u16(i + 22))
                val longName = if (lfn.isNotEmpty()) lfn.reversed().joinToString("") else null
                lfn.clear()
                if (attr and 0x08 != 0) { i += 32; continue }
                if (attr and 0x10 != 0) {
                    if (!deleted && b0 != '.'.code && cl >= 2) walk(cl, depth + 1)
                } else if (deleted && cl >= 2 && size > 0) {
                    val short = String(d, i, 11, Charsets.ISO_8859_1)
                    val base8 = "_" + short.substring(1, 8).trim()
                    val ext = short.substring(8, 11).trim()
                    val name = longName ?: if (ext.isEmpty()) base8 else "$base8.$ext"
                    val n = (size + cs - 1) / cs
                    if (clustersFree(cl, n)) recover(name, clusterOffset(cl), size, date)
                }
                i += 32
            }
        }
    }
}

/**
 * فحص الـ Cache بصلاحية Root: جلسة su واحدة تفحص ترويسات الملفات في مجلدات الكاش
 * وتنسخ الصور والفيديوهات المكتشفة (قراءة فقط من المصدر).
 */
class RootCacheScanner {
    fun scan(outDir: File, photos: Boolean, videos: Boolean, sink: ScanSink) {
        outDir.mkdirs()
        val finder = ProcessBuilder(
            "su", "-c",
            "find /data/data /data/user/0 /data/media/0/Android/data /data/media/0/Android/media -type f -size +3k " +
                "\\( -path '*/cache/*' -o -path '*thumb*' -o -path '*/.Statuses/*' \\) 2>/dev/null",
        ).start()
        val session = ProcessBuilder("su").redirectErrorStream(true).start()
        val w = session.outputStream
        val r = BufferedReader(InputStreamReader(session.inputStream))
        var checked = 0L
        var saved = 0
        try {
            val lines = BufferedReader(InputStreamReader(finder.inputStream))
            while (!sink.cancelled() && checked < 500_000) {
                val path = lines.readLine() ?: break
                if (path.contains('\'') || path.contains('\n') || !path.startsWith("/")) continue
                checked++
                if (checked % 50 == 0L) sink.progress("فحص الكاش: $checked ملف، وُجد $saved", null)
                w.write("head -c 16 '$path' | od -An -tx1 -v; stat -c %Y '$path'; echo __E__\n".toByteArray())
                w.flush()
                val hex = StringBuilder()
                var mtime = 0L
                while (true) {
                    val l = r.readLine() ?: return
                    if (l == "__E__") break
                    val t = l.trim()
                    if (t.matches(Regex("[0-9a-f ]+")) && t.contains(' ')) hex.append(' ').append(t)
                    else t.toLongOrNull()?.let { mtime = it }
                }
                val bytes = hex.toString().trim().split(' ').filter { it.length == 2 }.map { it.toInt(16).toByte() }.toByteArray()
                if (bytes.size < 16) continue
                val type = Signatures.detect(bytes) ?: continue
                if ((type.kind == MediaKind.PHOTO && !photos) || (type.kind == MediaKind.VIDEO && !videos)) continue
                saved++
                val base = File(path).name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(60)
                val dest = File(outDir, "cache_${saved}_$base.${type.ext}")
                val p = ProcessBuilder("su", "-c", "cat '$path'").start()
                FileOutputStream(dest).use { o -> p.inputStream.copyTo(o) }
                p.waitFor()
                if (dest.length() < 3000) { dest.delete(); saved--; continue }
                val rep = MediaAnalyzer.analyze(type, dest.length()) { FileInputStream(dest) }
                sink.item(MediaItem("cache:${dest.path}", Source.FilePath(dest.path), dest.name, dest.length(), mtime * 1000, type, Origin.CACHE_FILE, rep))
            }
            sink.progress("اكتمل فحص الكاش: فُحص $checked ملف، وُجد $saved", 1f)
        } finally {
            finder.destroy(); session.destroy()
        }
    }
}
