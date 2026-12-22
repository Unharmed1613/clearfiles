package eu.clearfiles.app.core

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Every file and folder on the [volume], kept in memory only. */
class FileIndex(
    private val volume: Volume,
    private val kindOf: (File) -> FileKind,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val scanMutex = Mutex()

    /** Guards the list, only for as long as it takes to exchange it. */
    private val listMutex = Mutex()

    /** What a running scan may have read too early. */
    private val changedMeanwhile = mutableListOf<File>()
    private var scannedAt: Long? = null
    private val _files = MutableStateFlow<List<IndexedFile>?>(null)
    private val _isScanning = MutableStateFlow(false)

    /** Null until the first scan is complete. */
    val files: StateFlow<List<IndexedFile>?> = _files.asStateFlow()
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    /** Reads everything again, unless the last scan ended less than [maxAgeMs] ago. */
    suspend fun refresh(maxAgeMs: Long = 0) = scanMutex.withLock {
        val age = scannedAt?.let { now() - it }
        if (age != null && age in 0 until maxAgeMs) return@withLock
        listMutex.withLock {
            changedMeanwhile.clear()
            _isScanning.value = true
        }
        try {
            val found = scan(volume.root)
            listMutex.withLock {
                _files.value = reread(found, changedMeanwhile)
                _isScanning.value = false
            }
            scannedAt = now()
        } finally {
            _isScanning.value = false
        }
    }

    /** Reads just the [changed] paths again, with everything in them. */
    suspend fun update(changed: List<File>) = listMutex.withLock {
        if (_isScanning.value) changedMeanwhile += changed
        _files.value = _files.value?.let { reread(it, changed) }
    }

    private suspend fun reread(old: List<IndexedFile>, changed: List<File>): List<IndexedFile> {
        if (changed.isEmpty()) return old
        // Where paths differ only in case, the last one is the current name.
        val paths = changed.associateBy { it.pathKey() }
        val new = old.filterTo(ArrayList(old.size)) { !isInOneOf(paths.keys, it.entry.file.pathKey()) }
        val folders = new.filter { it.entry.isDirectory }.mapTo(HashSet()) { it.entry.file.pathKey() }
        for (file in withoutNested(paths.values.toList())) {
            val found = scan(file)
            if (found.isEmpty()) continue
            val missingParents = generateSequence(file.parentFile) { it.parentFile }
                .takeWhile { it != volume.root && it.pathKey() !in folders }
            missingParents.mapNotNullTo(new) { parent ->
                folders += parent.pathKey()
                try {
                    indexed(parent, Files.readAttributes(parent.toPath(), BasicFileAttributes::class.java))
                } catch (_: IOException) {
                    null
                }
            }
            new += found
            found.filter { it.entry.isDirectory }.mapTo(folders) { it.entry.file.pathKey() }
        }
        return new
    }

    private fun isInOneOf(paths: Set<String>, path: String): Boolean {
        var end = path.length
        while (end > 0) {
            if (path.substring(0, end) in paths) return true
            end = path.lastIndexOf(File.separatorChar, end - 1)
        }
        return false
    }

    /** What is in [start], and [start] itself unless it is the root. Empty if it does not exist. */
    private suspend fun scan(start: File): List<IndexedFile> {
        val context = currentCoroutineContext()
        val found = ArrayList<IndexedFile>()
        if (volume.isLocked(start) || volume.isTrash(start)) return found
        // Links are not followed: they could lead in circles.
        Files.walkFileTree(start.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                context.ensureActive()
                val file = dir.toFile()
                if (file == volume.root) return FileVisitResult.CONTINUE
                if (volume.isLocked(file) || volume.isTrash(file)) return FileVisitResult.SKIP_SUBTREE
                found += indexed(file, attrs)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                context.ensureActive()
                if (!attrs.isSymbolicLink) found += indexed(file.toFile(), attrs)
                return FileVisitResult.CONTINUE
            }

            // One unreadable folder must not hide all the others.
            override fun visitFileFailed(file: Path, e: IOException) = FileVisitResult.CONTINUE
            override fun postVisitDirectory(dir: Path, e: IOException?) = FileVisitResult.CONTINUE
        })
        return found
    }

    private fun indexed(file: File, attributes: BasicFileAttributes): IndexedFile {
        val isDirectory = attributes.isDirectory
        val size = if (isDirectory) 0 else attributes.size()
        return IndexedFile(
            Entry(file, isDirectory, size, attributes.lastModifiedTime().toMillis(), isLocked = false),
            if (isDirectory) FileKind.FOLDER else kindOf(file),
            isHidden = file.path.indexOf("${File.separatorChar}.", volume.root.path.length) >= 0,
            searchName(file.name),
        )
    }
}
