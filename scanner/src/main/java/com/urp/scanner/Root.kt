package com.urp.scanner

import android.content.Context
import com.urp.core.ByteSource
import com.urp.core.Carvers
import com.urp.core.MediaAnalyzer
import com.urp.core.MediaItem
import com.urp.core.MediaType
import com.urp.core.Origin
import com.urp.core.Signatures
import com.urp.core.Source
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

enum class PartitionKind { USERDATA, SD_CARD, OTHER }

data class RawPartition(
    val path: String,
    val label: String,
    val sizeBytes: Long,
    val kind: PartitionKind,
    val warning: String?,
)

object RootShell {
    /** لا تُستدعى إلا بعد موافقة صريحة من المستخدم. تُظهر مدير Root نافذة الإذن. */
    fun isRootAvailable(): Boolean = try {
        val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
        val finished = p.waitFor(40, TimeUnit.SECONDS)
        if (!finished) { p.destroy(); false } else p.inputStream.bufferedReader().readText().contains("uid=0")
    } catch (e: Exception) {
        false
    }

    fun exec(cmd: String): String = try {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(20, TimeUnit.SECONDS)
        out
    } catch (e: Exception) {
        ""
    }

    fun getprop(name: String): String = try {
        ProcessBuilder("getprop", name).start().inputStream.bufferedReader().readText().trim()
    } catch (e: Exception) {
        ""
    }

    private val SAFE_PATH = Regex("^/dev/block/[A-Za-z0-9_./:,-]+$")

    fun isSafeBlockPath(p: String) = SAFE_PATH.matches(p) && !p.contains("..")

    /** يعدّد أقسام التخزين الكبيرة القابلة للفحص ويحدد تحذيرات التشفير. */
    fun listPartitions(): List<RawPartition> {
        val byName = HashMap<String, String>() // /dev/block/sdaXX -> label
        exec("ls -l /dev/block/by-name 2>/dev/null").lines().forEach { l ->
            val parts = l.trim().split(Regex("\\s+"))
            val i = parts.indexOf("->")
            if (i > 0 && i + 1 < parts.size) byName[parts[i + 1]] = parts[i - 1]
        }
        val vold = exec("ls /dev/block/vold 2>/dev/null").lines().map { it.trim() }.filter { it.startsWith("public:") }.toSet()
        val encrypted = getprop("ro.crypto.state") == "encrypted"
        val cryptoType = getprop("ro.crypto.type")
        val result = ArrayList<RawPartition>()
        File("/proc/partitions").readLines().drop(2).forEach { line ->
            val p = line.trim().split(Regex("\\s+"))
            if (p.size < 4) return@forEach
            val major = p[0]; val minor = p[1]
            val bytes = (p[2].toLongOrNull() ?: return@forEach) * 1024
            val name = p[3]
            if (bytes < (512L shl 20) || name.startsWith("loop") || name.startsWith("ram") ||
                name.startsWith("zram") || name.startsWith("dm-")
            ) return@forEach
            val devPath = "/dev/block/$name"
            val voldName = "public:$major,$minor"
            val label = byName[devPath] ?: name
            when {
                voldName in vold -> result.add(
                    RawPartition("/dev/block/vold/$voldName", "بطاقة SD ($name)", bytes, PartitionKind.SD_CARD, null),
                )
                label == "userdata" || label == "data" -> result.add(
                    RawPartition(
                        devPath, "الذاكرة الداخلية (userdata)", bytes, PartitionKind.USERDATA,
                        if (encrypted) "الجهاز مشفّر ($cryptoType). البيانات الخام مشفرة، ومن المتوقع ألا يُعثر على صور صالحة. TRIM قد يمسح المحذوفات أيضاً." else
                            "TRIM على ذاكرة NAND قد يكون مسح البيانات المحذوفة.",
                    ),
                )
                name.startsWith("mmcblk1") -> result.add(
                    RawPartition(devPath, "بطاقة SD ($name)", bytes, PartitionKind.SD_CARD, null),
                )
            }
        }
        return result
    }
}

object RawOutput {
    fun cacheDir(ctx: Context): File =
        File(ctx.getExternalFilesDirs(null).filterNotNull().let { it.drop(1).firstOrNull() ?: it.firstOrNull() } ?: ctx.filesDir, "cache_found").also { it.mkdirs() }

    /** يختار وحدة تخزين مختلفة عن القسم الممسوح قدر الإمكان. يعيد المجلد وتحذيراً إن لم يتوفر بديل. */
    fun choose(ctx: Context, partition: RawPartition): Pair<File, String?> {
        val dirs = ctx.getExternalFilesDirs(null).filterNotNull()
        val primary = dirs.firstOrNull()
        val secondary = dirs.drop(1).firstOrNull()
        return when (partition.kind) {
            PartitionKind.SD_CARD -> (primary ?: ctx.filesDir) to null
            else -> if (secondary != null) secondary to null
            else (primary ?: ctx.filesDir) to "لا توجد وحدة تخزين خارجية: الحفظ على نفس الذاكرة قد يكتب فوق بقايا بيانات محذوفة. يُفضّل إدخال بطاقة SD."
        }.also { it.first.mkdirs() }
    }
}

/**
 * نحت البيانات الخام: يقرأ القسم للقراءة فقط عبر `su -c dd if=...` ويبحث عن التواقيع
 * ثم يتتبع بنية الملف (قطاعات/Atoms) لتحديد نهايته. لا يكتب أي شيء على القسم.
 * المحدودية: يجد الملفات المتجاورة (غير المجزأة) فقط، ولا يفك التشفير.
 */
class RootRawScanner {
    fun scan(partition: RawPartition, outDir: File, photos: Boolean, videos: Boolean, sink: ScanSink) {
        require(RootShell.isSafeBlockPath(partition.path)) { "مسار القسم غير صالح" }
        outDir.mkdirs()
        val proc = ProcessBuilder("su", "-c", "dd if=${partition.path} bs=1048576 2>/dev/null").start()
        try {
            val src = ByteSource(proc.inputStream.buffered(1 shl 20), total = partition.sizeBytes)
            val skip = setOf(MediaType.TIFF, MediaType.DNG, MediaType.RAW)
            var found = 0
            while (!sink.cancelled()) {
                if (!src.advanceToCandidate(Signatures.firstBytes)) break
                sink.progress("قراءة خام: ${partition.label} - عُثر على $found", src.position.toFloat() / partition.sizeBytes)
                val head = ByteArray(16) { src.peek(it).toByte() }
                val type = Signatures.detect(head)
                if (type == null || type in skip || !Carvers.supports(type) ||
                    (type.kind == com.urp.core.MediaKind.PHOTO && !photos) ||
                    (type.kind == com.urp.core.MediaKind.VIDEO && !videos)
                ) {
                    src.skip(1); continue
                }
                if (outDir.usableSpace < (300L shl 20)) throw IllegalStateException("مساحة الحفظ غير كافية")
                val offset = src.position
                val tmp = File(outDir, "tmp_carve.part")
                val before = src.position
                val r = BufferedOutputStream(FileOutputStream(tmp), 1 shl 16).use { Carvers.carve(type, src, it) }
                if (src.position == before) src.skip(1)
                if (r.payload && r.length >= Carvers.minSize(type)) {
                    val dest = File(outDir, "carved_%010x.%s".format(offset, type.ext))
                    tmp.renameTo(dest)
                    val rep = MediaAnalyzer.analyze(type, dest.length()) { FileInputStream(dest) }
                    found++
                    sink.item(MediaItem("raw:${dest.path}", Source.FilePath(dest.path), dest.name, dest.length(), null, type, Origin.RAW_CARVE, rep))
                } else tmp.delete()
            }
            if (src.position == 0L) throw IllegalStateException("تعذرت قراءة القسم (تحقق من منح صلاحية Root للتطبيق)")
            sink.progress("اكتمل", 1f)
        } finally {
            proc.destroy()
            File(outDir, "tmp_carve.part").delete()
        }
    }
}
