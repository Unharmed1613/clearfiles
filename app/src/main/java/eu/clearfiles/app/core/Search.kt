package eu.clearfiles.app.core

import java.io.File
import java.text.Normalizer
import java.util.Locale

enum class FileKind { FOLDER, IMAGE, VIDEO, AUDIO, DOCUMENT, ARCHIVE, APK, OTHER }

enum class SizeFilter(val minBytes: Long) { MB_10(10_000_000), MB_100(100_000_000), GB_1(1_000_000_000) }
enum class AgeFilter(val days: Int) { WEEK(7), MONTH(30), YEAR(365) }

data class Query(val text: String = "", val kind: FileKind? = null, val size: SizeFilter? = null, val age: AgeFilter? = null) {
    val hasFilter get() = kind != null || size != null || age != null
    val isEmpty get() = text.isBlank() && !hasFilter
}

/**
 * [isHidden]: the name or a folder above it, below the root, starts with a dot.
 * No data class: comparing two lists of all files would take long and says nothing new.
 */
class IndexedFile(val entry: Entry, val kind: FileKind, val isHidden: Boolean, val searchName: String)

const val RECENT_LIMIT = 200
private const val DAY_MS = 86_400_000L
private val ACCENTS = Regex("\\p{Mn}+")
private val SPACES = Regex("\\s+")

/** [name] without case and accents. Names from a Mac have their accents as separate characters. */
fun searchName(name: String): String {
    val plain = if (name.all { it < '\u0080' }) name else Normalizer.normalize(name, Normalizer.Form.NFD).replace(ACCENTS, "")
    return plain.lowercase(Locale.ROOT).replace('ı', 'i')
}

/** Every word has to occur in the name and every filter has to match. Filters leave out folders. */
fun search(files: List<IndexedFile>, query: Query, showHidden: Boolean, now: Long): List<Entry> {
    val words = searchName(query.text).split(SPACES).filter { it.isNotEmpty() }
    if (words.isEmpty() && !query.hasFilter) return emptyList()
    val oldest = query.age?.let { now - it.days * DAY_MS }
    return files.filter { file ->
        val entry = file.entry
        (showHidden || !file.isHidden) &&
            (!query.hasFilter || !entry.isDirectory) &&
            (query.kind == null || file.kind == query.kind) &&
            (query.size == null || entry.size >= query.size.minBytes) &&
            (oldest == null || entry.modified >= oldest && !isInFuture(entry, now)) &&
            words.all { it in file.searchName }
    }.map { it.entry }
}

/** The files changed last, newest first. */
fun recent(files: List<IndexedFile>, showHidden: Boolean, now: Long): List<Entry> =
    files.filter { (showHidden || !it.isHidden) && !it.entry.isDirectory && !isInFuture(it.entry, now) }
        .map { it.entry }.sortedByDescending { it.modified }.take(RECENT_LIMIT)

/** A day of tolerance, for other time zones and clocks that are slightly wrong. */
private fun isInFuture(entry: Entry, now: Long) = entry.modified > now + DAY_MS

/** Drops what lies in another listed folder, because an action on the folder includes it. */
fun withoutNested(files: List<File>): List<File> {
    val paths = files.mapTo(HashSet()) { it.pathKey() }
    // Many files share few folders, so each folder is only looked at once.
    val known = HashMap<File, Boolean>()
    fun isListed(dir: File?): Boolean = dir != null && known.getOrPut(dir) { dir.pathKey() in paths || isListed(dir.parentFile) }
    return files.filterNot { isListed(it.parentFile) }
}

/** Android's storage ignores case, so paths are compared without it. */
internal fun File.pathKey(): String = path.lowercase(Locale.ROOT)
