package eu.clearfiles.app.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.text.CollationKey
import java.text.Collator
import java.util.Locale

/** A file or folder as shown in a list. [size] is 0 for folders. */
data class Entry(val file: File, val isDirectory: Boolean, val size: Long, val modified: Long, val isLocked: Boolean)

sealed interface Listing {
    data class Loaded(val entries: List<Entry>) : Listing
    data object Locked : Listing
    data object Unreadable : Listing
    data object Missing : Listing
}

/** [volume] is the one [dir] is on, null if it is not attached. */
fun list(dir: File, volume: Volume?, showHidden: Boolean): Listing {
    if (volume == null) return Listing.Missing
    if (volume.isLocked(dir)) return Listing.Locked
    if (!dir.exists()) return Listing.Missing
    val files = dir.listFiles() ?: return Listing.Unreadable
    return Listing.Loaded(
        files.filter { (showHidden || !it.name.startsWith(".")) && !it.isSameOrInside(volume.trashDir) }
            .mapNotNull { readEntry(it, volume.isLocked(it)) },
    )
}

/** Null if the file has disappeared in the meantime. */
private fun readEntry(file: File, isLocked: Boolean): Entry? = try {
    val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
    val isDirectory = attributes.isDirectory
    Entry(file, isDirectory, if (isDirectory) 0 else attributes.size(), attributes.lastModifiedTime().toMillis(), isLocked)
} catch (e: IOException) {
    if (e is NoSuchFileException && !isLocked) null else Entry(file, isLocked || file.isDirectory, 0, 0, isLocked)
}

enum class SortKey { NAME, DATE, SIZE, TYPE }

/** Folders always come first; equal values are sorted by name. */
fun sortEntries(entries: List<Entry>, key: SortKey, descending: Boolean, locale: Locale): List<Entry> {
    // Case is only a tie-breaker, otherwise "bild 10" would come before "Bild 2".
    val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
    val byName = compareBy<Named> { it.name }.thenBy { it.entry.file.name }
    val byKey: Comparator<Named> = when (key) {
        SortKey.NAME -> byName
        SortKey.DATE -> compareBy { it.entry.modified }
        SortKey.SIZE -> compareBy { it.entry.size }
        SortKey.TYPE -> compareBy { if (it.entry.isDirectory) "" else it.entry.file.extension.lowercase(Locale.ROOT) }
    }
    return entries.map { Named(it, NaturalName(it.file.name, collator)) }
        .sortedWith(compareByDescending<Named> { it.entry.isDirectory }.then(if (descending) byKey.reversed() else byKey).then(byName))
        .map { it.entry }
}

private class Named(val entry: Entry, val name: NaturalName)

/** A name cut into digits and other text, so that "2" comes before "10". */
private class NaturalName(name: String, collator: Collator) : Comparable<NaturalName> {
    /** Sorting by date or size hardly ever needs the name. */
    private val parts: List<Part> by lazy(LazyThreadSafetyMode.NONE) {
        PARTS.findAll(name).map { match ->
            val text = match.value
            if (text[0] in '0'..'9') Part(text.trimStart('0'), null) else Part(null, collator.getCollationKey(text))
        }.toList()
    }

    private class Part(val digits: String?, val text: CollationKey?)

    override fun compareTo(other: NaturalName): Int {
        for (i in 0 until minOf(parts.size, other.parts.size)) {
            val a = parts[i]
            val b = other.parts[i]
            val result = when {
                a.digits != null && b.digits != null -> compareValuesBy(a.digits, b.digits, { it.length }, { it })
                a.text != null && b.text != null -> a.text.compareTo(b.text)
                else -> if (a.digits != null) -1 else 1
            }
            if (result != 0) return result
        }
        return parts.size - other.parts.size
    }

    private companion object {
        val PARTS = Regex("[0-9]+|[^0-9]+")
    }
}

data class Contents(val files: Int, val folders: Int, val bytes: Long)

/** Counts what is in [files], the folders in it included; stops when [isActive] turns false. */
fun countContents(files: Collection<File>, isActive: () -> Boolean): Contents {
    var fileCount = 0
    var folderCount = 0
    var bytes = 0L
    for (file in files.asSequence().flatMap { it.walk() }.takeWhile { isActive() }) {
        if (file.isDirectory) {
            folderCount++
        } else {
            fileCount++
            bytes += file.length()
        }
    }
    return Contents(fileCount, folderCount, bytes)
}
