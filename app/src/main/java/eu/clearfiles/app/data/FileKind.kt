package eu.clearfiles.app.data

import android.webkit.MimeTypeMap
import eu.clearfiles.app.core.Entry
import eu.clearfiles.app.core.FileKind
import java.io.File
import java.util.Locale

private val ARCHIVES = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz")
private val DOCUMENTS = setOf(
    "pdf", "doc", "docx", "odt", "rtf", "xls", "xlsx", "ods", "ppt", "pptx", "odp", "epub", "md", "json", "xml",
)

fun kindOf(entry: Entry): FileKind = if (entry.isDirectory) FileKind.FOLDER else kindOf(entry.file)

fun kindOf(file: File): FileKind {
    val extension = file.extension.lowercase(Locale.ROOT)
    val type = mimeTypeOf(file).orEmpty()
    return when {
        extension == "apk" -> FileKind.APK
        extension in ARCHIVES -> FileKind.ARCHIVE
        extension in DOCUMENTS || type.startsWith("text/") -> FileKind.DOCUMENT
        type.startsWith("image/") -> FileKind.IMAGE
        type.startsWith("video/") -> FileKind.VIDEO
        type.startsWith("audio/") -> FileKind.AUDIO
        else -> FileKind.OTHER
    }
}

fun mimeTypeOf(file: File): String? =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase(Locale.ROOT))
