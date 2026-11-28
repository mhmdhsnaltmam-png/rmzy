package com.urp.core

enum class MediaKind { PHOTO, VIDEO }

enum class MediaType(val ext: String, val kind: MediaKind, val mime: String) {
    JPEG("jpg", MediaKind.PHOTO, "image/jpeg"),
    PNG("png", MediaKind.PHOTO, "image/png"),
    WEBP("webp", MediaKind.PHOTO, "image/webp"),
    GIF("gif", MediaKind.PHOTO, "image/gif"),
    BMP("bmp", MediaKind.PHOTO, "image/bmp"),
    HEIC("heic", MediaKind.PHOTO, "image/heic"),
    TIFF("tiff", MediaKind.PHOTO, "image/tiff"),
    DNG("dng", MediaKind.PHOTO, "image/x-adobe-dng"),
    RAW("raw", MediaKind.PHOTO, "image/x-raw"),
    MP4("mp4", MediaKind.VIDEO, "video/mp4"),
    MOV("mov", MediaKind.VIDEO, "video/quicktime"),
    AVI("avi", MediaKind.VIDEO, "video/x-msvideo"),
    MKV("mkv", MediaKind.VIDEO, "video/x-matroska"),
    GP3("3gp", MediaKind.VIDEO, "video/3gpp"),
    WEBM("webm", MediaKind.VIDEO, "video/webm"),
    M4V("m4v", MediaKind.VIDEO, "video/x-m4v");

    val label: String get() = ext.uppercase()

    companion object {
        fun fromExtension(e: String): MediaType? = when (e.lowercase()) {
            "jpg", "jpeg", "jpe" -> JPEG
            "png" -> PNG
            "webp" -> WEBP
            "gif" -> GIF
            "bmp" -> BMP
            "heic", "heif" -> HEIC
            "tif", "tiff" -> TIFF
            "dng" -> DNG
            "raw", "cr2", "nef", "arw", "orf", "rw2" -> RAW
            "mp4" -> MP4
            "mov" -> MOV
            "avi" -> AVI
            "mkv" -> MKV
            "3gp" -> GP3
            "webm" -> WEBM
            "m4v" -> M4V
            else -> null
        }

        fun fromMime(m: String?): MediaType? = values().firstOrNull { it.mime.equals(m, true) }
    }
}

enum class IntegrityStatus { INTACT, PARTIAL, NEEDS_REPAIR, UNVERIFIED }

data class IntegrityReport(val status: IntegrityStatus, val completeness: Int?, val note: String)

enum class Origin { MEDIASTORE_TRASH, TRASH_FOLDER, THUMBNAIL_CACHE, DAMAGED_EXISTING, RAW_CARVE, CACHE_FILE, FS_DELETED }

sealed interface Source {
    data class ContentUri(val uri: String) : Source
    data class FilePath(val path: String) : Source
}

data class MediaItem(
    val id: String,
    val source: Source,
    val name: String,
    val size: Long,
    val dateMillis: Long?,
    val type: MediaType,
    val origin: Origin,
    val report: IntegrityReport,
)
