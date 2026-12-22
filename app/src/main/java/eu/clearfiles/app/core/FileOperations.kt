package eu.clearfiles.app.core

import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

enum class Choice { KEEP_BOTH, REPLACE, SKIP, CANCEL }
data class Decision(val choice: Choice, val forAll: Boolean = false)

/** [target] already has the name of [source]; [remaining] more files are still to come. */
data class Conflict(val source: File, val target: File, val remaining: Int)
fun interface ConflictResolver { suspend fun decide(conflict: Conflict): Decision }

enum class FailReason { MISSING, PROTECTED, INTO_ITSELF, EXISTS, NO_SPACE, IO }
data class Failure(val file: File, val reason: FailReason)

sealed interface UndoStep {
    data class MoveBack(val from: File, val to: File) : UndoStep
    data class Restore(val item: TrashedItem) : UndoStep
}

/** [from] is now [to]. */
data class Moved(val from: File, val to: File)

data class Report(
    val done: Int,
    val skipped: Int = 0,
    val failures: List<Failure> = emptyList(),
    val cancelled: Boolean = false,
    /** In the order done; [FileOperations.undo] runs them backwards. */
    val undo: List<UndoStep> = emptyList(),
    /** Old and new paths, for the media scanner. */
    val changed: List<File> = emptyList(),
    /** In the order done. */
    val moved: List<Moved> = emptyList(),
)

data class Progress(val name: String, val bytesDone: Long, val bytesTotal: Long)

private const val CHUNK_BYTES = 256 * 1024

/** Below this, a failed write is blamed on the full storage. */
private const val FULL_BYTES = 1_000_000L

/**
 * Everything that changes files. Nothing here overwrites or deletes for good:
 * what has to make room goes to the [trash], and one failed file never stops the others.
 */
class FileOperations(
    val volume: Volume,
    val trash: Trash,
    val usableSpace: () -> Long = { volume.root.usableSpace },
) {
    suspend fun copy(
        sources: List<File>, targetDir: File, resolver: ConflictResolver,
        isCancelled: () -> Boolean, onProgress: (Progress) -> Unit,
    ): Report {
        val sizes = sources.associateWith { source -> source.walk().filter { it.isFile }.sumOf { it.length() } }
        val total = sizes.values.sum()
        // Files with a name conflict may still be skipped, so they are only checked one by one.
        val certain = sources.filter { it.isIn(targetDir) || occupant(targetDir, it.name) == null }
        if (certain.sumOf(sizes::getValue) > usableSpace()) {
            return Report(done = 0, failures = sources.map { Failure(it, FailReason.NO_SPACE) })
        }
        var before = 0L
        return transfer(sources, targetDir, resolver, isCancelled, after = { before += sizes.getValue(it) }) { source, target, occupant, log ->
            if (sizes.getValue(source) > usableSpace()) throw FailedException(FailReason.NO_SPACE)
            var done = before
            onProgress(Progress(source.name, done, total))
            val temp = trash.newTempFile()
            try {
                copyTree(source, temp, isCancelled) { name, bytes ->
                    done += bytes
                    onProgress(Progress(name, done, total))
                }
                place(temp, target, occupant)
            } catch (e: IOException) {
                // The reason has to be found before the unfinished copy makes room again.
                throw if (isStorageFull(e)) FailedException(FailReason.NO_SPACE) else e
            } finally {
                trash.deleteTemp(temp)
            }
            log.changed += target
        }
    }

    suspend fun move(sources: List<File>, targetDir: File, resolver: ConflictResolver): Report {
        val (staying, moving) = sources.partition { it.exists() && it.isIn(targetDir) && !volume.isProtected(it) }
        val report = transfer(moving, targetDir, resolver) { source, target, occupant, log ->
            val replaced = place(source, target, occupant)
            replaced?.let { log.undo += UndoStep.Restore(it) }
            log.undo += UndoStep.MoveBack(from = target, to = source)
            log.changed += listOf(source, target)
            log.moved += Moved(source, target)
        }
        return report.copy(skipped = report.skipped + staying.size)
    }

    suspend fun restore(items: List<TrashedItem>, resolver: ConflictResolver): Report {
        val log = Log()
        val decisions = Decisions(resolver, items.map { it.content })
        for ((index, item) in items.withIndex()) {
            val original = File(volume.root, item.originalPath)
            log.attempt(original, item.content) {
                if (!item.content.exists()) throw FailedException(FailReason.MISSING)
                if (volume.isProtected(original)) throw FailedException(FailReason.PROTECTED)
                val parent = original.parentFile!!
                makeDirs(parent)
                val plan = decisions.plan(item.content, parent, index)
                if (plan != null) {
                    place(item.content, plan.target, plan.replace)
                    trash.forget(item)
                    log.done++
                    log.changed += plan.target
                } else if (!decisions.cancelled) {
                    log.skipped++
                }
            }
            if (decisions.cancelled) break
        }
        return log.report(decisions.cancelled)
    }

    fun delete(files: List<File>): Report {
        val log = Log()
        for (file in files) log.attempt(file) {
            checkSource(file)
            val item = try {
                trash.put(file)
            } catch (e: IOException) {
                throw if (isStorageFull(e)) FailedException(FailReason.NO_SPACE) else e
            }
            log.undo += UndoStep.Restore(item)
            log.done++
            log.changed += file
        }
        return log.report()
    }

    fun rename(file: File, newName: String): Report {
        if (file.name == newName) return Report(done = 0, skipped = 1)
        val log = Log()
        log.attempt(file) {
            checkSource(file)
            if (checkName(newName) != null) throw FailedException(FailReason.IO)
            val target = File(file.parentFile, newName)
            checkNewPlace(target)
            moveOrChangeCase(file, target)
            log.undo += UndoStep.MoveBack(from = target, to = file)
            log.done++
            log.changed += listOf(file, target)
            log.moved += Moved(file, target)
        }
        return log.report()
    }

    fun createFolder(parent: File, name: String): Report {
        val folder = File(parent, name)
        val log = Log()
        log.attempt(folder) {
            checkTarget(parent)
            if (checkName(name) != null) throw FailedException(FailReason.IO)
            checkNewPlace(folder)
            if (folder.exists()) throw FailedException(FailReason.EXISTS)
            if (!folder.mkdir()) throw FailedException(FailReason.IO)
            log.done++
            log.changed += folder
        }
        return log.report()
    }

    fun undo(steps: List<UndoStep>): Report {
        val log = Log()
        for (step in steps.asReversed()) {
            val (from, to) = when (step) {
                is UndoStep.MoveBack -> step.from to step.to
                is UndoStep.Restore -> step.item.content to File(volume.root, step.item.originalPath)
            }
            log.attempt(to, from) {
                if (!from.exists()) throw FailedException(FailReason.MISSING)
                val parent = to.parentFile!!
                makeDirs(parent)
                val target = if (to.exists() && !differsOnlyInCase(from, to)) File(parent, freeNameIn(parent, to.name, from.isDirectory)) else to
                moveOrChangeCase(from, target)
                when (step) {
                    is UndoStep.Restore -> trash.forget(step.item)
                    is UndoStep.MoveBack -> log.moved += Moved(from, target)
                }
                log.done++
                log.changed += listOf(from, target).filterNot(volume::isProtected)
            }
        }
        return log.report()
    }

    /** What copy and move have in common: checks, name conflicts and going on after a failure. */
    private suspend fun transfer(
        sources: List<File>, targetDir: File, resolver: ConflictResolver,
        isCancelled: () -> Boolean = { false }, after: (File) -> Unit = {},
        run: (source: File, target: File, occupant: File?, log: Log) -> Unit,
    ): Report {
        val log = Log()
        val decisions = Decisions(resolver, sources)
        var cancelled = false
        for ((index, source) in sources.withIndex()) {
            if (isCancelled()) cancelled = true
            if (cancelled) break
            log.attempt(source) {
                checkSource(source)
                checkTarget(targetDir)
                if (targetDir.isSameOrInside(source)) throw FailedException(FailReason.INTO_ITSELF)
                val plan = decisions.plan(source, targetDir, index)
                try {
                    if (plan != null) {
                        checkNewPlace(plan.target)
                        run(source, plan.target, plan.replace, log)
                        log.done++
                    } else if (!decisions.cancelled) {
                        log.skipped++
                    }
                } catch (_: CopyCancelled) {
                    cancelled = true
                }
            }
            cancelled = cancelled || decisions.cancelled
            after(source)
        }
        return log.report(cancelled)
    }

    private class Plan(val target: File, val replace: File?)

    private inner class Decisions(private val resolver: ConflictResolver, private val sources: List<File>) {
        private var forAll: Choice? = null

        /** Where this run has put something. */
        private val placed = HashSet<String>()
        var cancelled = false
            private set

        /** For the source at [index]. Null if it is skipped or everything is cancelled. */
        suspend fun plan(source: File, targetDir: File, index: Int): Plan? =
            choose(source, targetDir, index)?.also { placed += it.target.pathKey() }

        private suspend fun choose(source: File, targetDir: File, index: Int): Plan? {
            val occupant = occupant(targetDir, source.name) ?: return Plan(File(targetDir, source.name), null)
            val keepBoth = { Plan(File(targetDir, freeNameIn(targetDir, source.name, source.isDirectory)), null) }
            if (source.isIn(targetDir)) return keepBoth()
            val choice = forAll ?: resolver.decide(Conflict(source, occupant, sources.size - index - 1)).let { decision ->
                if (decision.forAll) forAll = decision.choice
                decision.choice
            }
            return when (choice) {
                Choice.KEEP_BOTH -> keepBoth()
                Choice.REPLACE -> {
                    // "For all" was meant for what was there before, not for files of the same selection.
                    if (forAll != null && occupant.pathKey() in placed) return keepBoth()
                    val toCome = sources.subList(index, sources.size)
                    if (occupant.isDirectory && toCome.any { it.isSameOrInside(occupant) } || source.isSameOrInside(occupant)) {
                        throw FailedException(FailReason.INTO_ITSELF)
                    }
                    if (volume.isProtected(occupant)) throw FailedException(FailReason.PROTECTED)
                    Plan(File(targetDir, source.name), occupant)
                }
                Choice.SKIP -> null
                Choice.CANCEL -> {
                    cancelled = true
                    null
                }
            }
        }
    }

    /** Puts [from] at [target]; an [occupant] goes to the trash first and comes back if that fails. */
    private fun place(from: File, target: File, occupant: File?): TrashedItem? {
        val replaced = occupant?.let(trash::put)
        try {
            moveToFreePlace(from, target)
        } catch (e: IOException) {
            if (replaced != null) {
                try {
                    moveToFreePlace(replaced.content, occupant)
                    trash.forget(replaced)
                } catch (_: IOException) {
                    // It stays in the trash and can be restored from there.
                }
            }
            throw e
        }
        return replaced
    }

    /** An atomic move silently overwrites the target, so the check comes right before it. */
    private fun moveToFreePlace(from: File, to: File) {
        if (to.exists()) throw FileAlreadyExistsException(to.path)
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private fun moveOrChangeCase(from: File, to: File) {
        if (!differsOnlyInCase(from, to)) return moveToFreePlace(from, to)
        // Android's storage takes both names for the same file, so it needs a name in between.
        val parent = from.parentFile!!
        val between = File(parent, freeNameIn(parent, to.name, from.isDirectory))
        moveToFreePlace(from, between)
        try {
            moveToFreePlace(between, to)
        } catch (e: IOException) {
            moveToFreePlace(between, from)
            throw e
        }
    }

    private fun differsOnlyInCase(a: File, b: File) =
        a.parentFile == b.parentFile && a.name != b.name && a.name.equals(b.name, ignoreCase = true)

    private fun copyTree(from: File, to: File, isCancelled: () -> Boolean, onBytes: (name: String, bytes: Long) -> Unit) {
        if (isCancelled()) throw CopyCancelled()
        if (from.isDirectory) {
            val children = from.listFiles() ?: throw IOException("Cannot read $from")
            if (!to.mkdir()) throw IOException("Cannot create $to")
            children.forEach { copyTree(it, File(to, it.name), isCancelled, onBytes) }
            return
        }
        val modified = from.lastModified()
        from.inputStream().use { input ->
            to.outputStream().use { output ->
                val buffer = ByteArray(CHUNK_BYTES)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    onBytes(from.name, count.toLong())
                    if (isCancelled()) throw CopyCancelled()
                }
            }
        }
        to.setLastModified(modified)
    }

    private fun checkSource(file: File) {
        if (volume.isProtected(file)) throw FailedException(FailReason.PROTECTED)
        if (!file.exists()) throw FailedException(FailReason.MISSING)
    }

    private fun checkTarget(dir: File) {
        if (!canWriteInto(dir)) throw FailedException(FailReason.PROTECTED)
        if (!dir.isDirectory) throw FailedException(FailReason.MISSING)
    }

    /** Nothing may become a trash folder or a folder of Android. */
    private fun checkNewPlace(target: File) {
        if (volume.isProtected(target)) throw FailedException(FailReason.PROTECTED)
    }

    /** The root and "Android" are protected themselves but take new files. */
    private fun canWriteInto(dir: File) = dir.isSameOrInside(volume.root) && !volume.isProtected(File(dir, "x"))

    private fun File.isIn(dir: File) = parentFile != null && parentFile!!.isSameOrInside(dir) && dir.isSameOrInside(parentFile!!)

    /** The file with this name in any case, under the name it really has. */
    private fun occupant(dir: File, name: String): File? {
        val file = File(dir, name)
        if (!file.exists()) return null
        val names = dir.list().orEmpty()
        return File(dir, if (name in names) name else names.firstOrNull { it.equals(name, ignoreCase = true) } ?: name)
    }

    private fun freeNameIn(dir: File, name: String, isDirectory: Boolean) = freeName(name, isDirectory) { File(dir, it).exists() }

    private fun makeDirs(dir: File) {
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("Cannot create $dir")
    }

    private fun isStorageFull(e: IOException) = e !is FailedException && e !is FileAlreadyExistsException &&
        (usableSpace() < FULL_BYTES || e.message.orEmpty().contains("ENOSPC"))

    private class FailedException(val reason: FailReason) : IOException(reason.name)
    private class CopyCancelled : Exception()

    private class Log {
        var done = 0
        var skipped = 0
        val failures = mutableListOf<Failure>()
        val undo = mutableListOf<UndoStep>()
        val changed = mutableListOf<File>()
        val moved = mutableListOf<Moved>()

        /** [source] is what the action moves, if that is not [file] itself. */
        inline fun attempt(file: File, source: File = file, action: () -> Unit) {
            try {
                action()
            } catch (e: IOException) {
                failures += Failure(
                    file,
                    when {
                        e is FailedException -> e.reason
                        e is FileAlreadyExistsException -> FailReason.EXISTS
                        !source.exists() -> FailReason.MISSING
                        else -> FailReason.IO
                    },
                )
            }
        }

        fun report(cancelled: Boolean = false) =
            Report(done, skipped, failures.toList(), cancelled, undo.toList(), changed.toList(), moved.toList())
    }
}
