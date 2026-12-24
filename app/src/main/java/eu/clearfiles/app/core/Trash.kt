package eu.clearfiles.app.core

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Properties
import java.util.UUID

const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000

/** 1 January 2026. The app did not exist before, so an earlier deletion time comes from a wrong clock. */
private const val EARLIEST_DELETION = 1_767_225_600_000L
private const val RECORD_VERSION = "1"
private const val NO_MEDIA = ".nomedia"

/** [originalPath] is relative to the root of the volume and uses "/". */
data class TrashedItem(val id: String, val content: File, val originalPath: String, val deletedAt: Long)

/**
 * The trash of one volume, see docs/adr/0002:
 * `<trash>/<UUID>/info.properties` and `<trash>/<UUID>/content/<original name>`, unfinished work in `<trash>/tmp`.
 * Everything else in the folder is foreign and never touched.
 */
class Trash(val volume: Volume, private val now: () -> Long = System::currentTimeMillis) {
    private val tempDir = File(volume.trashDir, "tmp")

    /** Throws an [IOException] if the file cannot be moved; then it is still in its place. */
    fun put(file: File): TrashedItem {
        if (volume.isProtected(file)) throw IOException("Protected: $file")
        if (!file.exists()) throw IOException("Missing: $file")
        val path = file.absoluteFile.normalize().relativeTo(volume.root.absoluteFile.normalize()).invariantSeparatorsPath
        prepare()
        val id = UUID.randomUUID().toString()
        val dir = itemDir(id)
        val item = TrashedItem(id, File(contentDir(dir), file.name), path, now())
        try {
            makeDirs(contentDir(dir))
            // The record comes first: without it, nobody would know where the content belongs.
            writeRecord(dir, item)
            Files.move(file.toPath(), item.content.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            removeRecord(dir)
            throw e
        }
        return item
    }

    /** Newest first. */
    fun items(): List<TrashedItem> = records().filter { it.content.exists() }.sortedByDescending { it.deletedAt }

    /** Removes the record after the content has been moved out. */
    fun forget(item: TrashedItem) {
        if (isOwnId(item.id) && !item.content.exists()) removeRecord(itemDir(item.id))
    }

    fun purge(item: TrashedItem): Boolean {
        val dir = itemDir(item.id)
        if (!isOwnId(item.id) || dir.parentFile != volume.trashDir) return false
        return try {
            // Out of the list in one step, so that an interruption never leaves half an item behind.
            val doomed = newTempFile()
            Files.move(dir.toPath(), doomed.toPath(), StandardCopyOption.ATOMIC_MOVE)
            deleteTree(doomed)
        } catch (_: IOException) {
            false
        }
    }

    /**
     * Returns the number of purged items. An expired item is only marked at first and purged when it is
     * still expired a day later: a clock that was set forward for a while must not cost any files.
     */
    fun purgeExpired(): Int {
        val time = now()
        return records().count { item ->
            val mark = markFile(itemDir(item.id))
            if (!item.content.exists()) {
                forget(item)
                false
            } else if (item.deletedAt < EARLIEST_DELETION || time - item.deletedAt < RETENTION_MS) {
                mark.delete()
                false
            } else {
                val markedAt = readMark(mark)
                if (markedAt == null || markedAt > time) writeMark(mark, time)
                markedAt != null && time - markedAt >= DAY_MS && purge(item)
            }
        }
    }

    private fun readMark(mark: File): Long? = try {
        mark.readText().toLongOrNull()
    } catch (_: IOException) {
        null
    }

    private fun writeMark(mark: File, time: Long) = try {
        mark.writeText(time.toString())
    } catch (_: IOException) {
        // Without a mark the item simply stays.
    }

    fun empty(): Boolean {
        val (complete, broken) = records().partition { it.content.exists() }
        broken.forEach(::forget)
        return complete.map(::purge).all { it }
    }

    fun size(): Long = items().sumOf { item -> item.content.walk().filter { it.isFile }.sumOf { it.length() } }

    /** A unique path for unfinished work, not created yet. */
    fun newTempFile(): File {
        prepare()
        return File(tempDir, UUID.randomUUID().toString())
    }

    fun clearTemp() {
        tempDir.listFiles()?.forEach { deleteTree(it) }
    }

    /** Removes the folder of the trash if nothing is in it, so that it does not lie around on cards and USB drives. */
    fun removeIfEmpty() {
        val names = volume.trashDir.list() ?: return
        if (names.any { it != tempDir.name && it != NO_MEDIA }) return
        // Fails while there is unfinished work, and then everything stays.
        if (tempDir.exists() && !tempDir.delete()) return
        File(volume.trashDir, NO_MEDIA).delete()
        volume.trashDir.delete()
    }

    /** Deletes something below the temporary folder for good. */
    fun deleteTemp(file: File) {
        if (file.parentFile == tempDir) deleteTree(file)
    }

    private fun itemDir(id: String) = File(volume.trashDir, id)
    private fun contentDir(itemDir: File) = File(itemDir, "content")
    private fun recordFile(itemDir: File) = File(itemDir, "info.properties")
    private fun markFile(itemDir: File) = File(itemDir, "expired")

    private fun prepare() {
        // Purging needs the temporary folder, and on a full storage it could not be created anymore.
        makeDirs(tempDir)
        // Keeps deleted pictures out of the gallery.
        File(volume.trashDir, NO_MEDIA).createNewFile()
    }

    private fun makeDirs(dir: File) {
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("Cannot create $dir")
    }

    /** All readable records, also those whose content is missing. */
    private fun records(): List<TrashedItem> =
        volume.trashDir.listFiles().orEmpty().filter { isOwnId(it.name) }.mapNotNull(::readRecord)

    private fun writeRecord(dir: File, item: TrashedItem) {
        val properties = Properties()
        properties["version"] = RECORD_VERSION
        properties["path"] = item.originalPath
        properties["deletedAt"] = item.deletedAt.toString()
        recordFile(dir).outputStream().use { out ->
            properties.store(out, null)
            out.fd.sync()
        }
    }

    private fun readRecord(dir: File): TrashedItem? {
        val properties = Properties()
        try {
            recordFile(dir).inputStream().use { properties.load(it) }
        } catch (_: IOException) {
            return null
        } catch (_: IllegalArgumentException) { // broken escape sequence
            return null
        }
        if (properties.getProperty("version") != RECORD_VERSION) return null
        val path = properties.getProperty("path") ?: return null
        val deletedAt = properties.getProperty("deletedAt")?.toLongOrNull() ?: return null
        // Other apps can write here: a path must not lead out of the volume. Unusual names are fine,
        // because other apps can create files that clearfiles itself would not name like that.
        if (path.split('/').any { it.isEmpty() || it == "." || it == ".." || '\u0000' in it }) return null
        return TrashedItem(dir.name, File(contentDir(dir), path.substringAfterLast('/')), path, deletedAt)
    }

    /** Only removes empty folders and the record itself, never content. */
    private fun removeRecord(dir: File) {
        if (contentDir(dir).exists() && !contentDir(dir).delete()) return
        markFile(dir).delete()
        recordFile(dir).delete()
        dir.delete()
    }

    private fun isOwnId(name: String) = try {
        UUID.fromString(name).toString() == name
    } catch (_: IllegalArgumentException) {
        false
    }
}

/** Does not follow links. Returns false if something is left. */
private fun deleteTree(file: File): Boolean = try {
    Files.walkFileTree(file.toPath(), object : SimpleFileVisitor<Path>() {
        override fun visitFile(path: Path, attributes: BasicFileAttributes): FileVisitResult {
            Files.delete(path)
            return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(path: Path, error: IOException?): FileVisitResult {
            error?.let { throw it }
            Files.delete(path)
            return FileVisitResult.CONTINUE
        }
    })
    true
} catch (_: IOException) {
    false
}

private const val LOW_SPACE_BYTES = 1_000_000_000L
private const val DAY_MS = 24L * 60 * 60 * 1000

/** Emptying the trash is only suggested when that would free something. */
fun showLowSpaceHint(freeBytes: Long, trashBytes: Long, dismissed: Boolean): Boolean =
    freeBytes < LOW_SPACE_BYTES && trashBytes > 0 && !dismissed

/** Days until an item is purged; a started day counts. */
fun daysLeft(deletedAt: Long, now: Long): Int =
    ((RETENTION_MS - (now - deletedAt).coerceIn(0, RETENTION_MS) + DAY_MS - 1) / DAY_MS).toInt()
