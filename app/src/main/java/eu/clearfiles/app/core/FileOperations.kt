package eu.clearfiles.app.core

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

enum class Choice { KEEP_BOTH, REPLACE, SKIP, CANCEL }
data class Decision(val choice: Choice, val forAll: Boolean = false)

/** [target] already has the name of [source]; [remaining] more files are still to come. */
data class Conflict(val source: File, val target: File, val remaining: Int)
fun interface ConflictResolver { suspend fun decide(conflict: Conflict): Decision }

enum class FailReason { MISSING, PROTECTED, INTO_ITSELF, EXISTS, NO_SPACE, IO, READ_ONLY, TOO_LARGE, REMOVED }

/** [full] is the volume without space, for [FailReason.NO_SPACE]. */
data class Failure(val file: File, val reason: FailReason, val full: Volume? = null)

sealed interface UndoStep {
    data class MoveBack(val from: File, val to: File) : UndoStep
    data class Restore(val item: TrashedItem) : UndoStep

    /** [copy] is on another volume, [original] in the trash of the volume it came from. */
    data class MoveBackAcross(val copy: File, val original: TrashedItem, val source: File) : UndoStep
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

/** Smaller files are written out together at the end: one by one, that takes several times as long. */
private const val FLUSH_BYTES = 1_000_000L

/** Below this, a failed write is blamed on the full storage. */
private const val FULL_BYTES = 1_000_000L

/**
 * Everything that changes files. Nothing here overwrites or deletes for good:
 * what has to make room goes to the trash of its volume, and one failed file never stops the others.
 */
class FileOperations(
    /** The trash of the volume a file is on. Null if that volume is not attached. */
    private val trashOf: (File) -> Trash?,
    private val usableSpace: (Volume) -> Long = { it.root.usableSpace },
    /** Returns once Android has really written the file. */
    private val flush: (File) -> Unit = { file -> RandomAccessFile(file, "rw").use { it.fd.sync() } },
) {
    suspend fun copy(
        sources: List<File>, targetDir: File, resolver: ConflictResolver,
        isCancelled: () -> Boolean, onProgress: (Progress) -> Unit,
    ): Report {
        val copier = Copier(sources, targetDir, isCancelled, onProgress)
        copier.lackOfSpace(sources)?.let { return it }
        return transfer(sources, targetDir, resolver, isCancelled, copier) { source, target, occupant, log ->
            copier.copy(source, target) { temp -> place(temp, target, occupant) }
            log.changed += target
        }
    }

    /** Within a volume, files are only renamed. To another one they are copied, and the originals go to the trash. */
    suspend fun move(
        sources: List<File>, targetDir: File, resolver: ConflictResolver,
        isCancelled: () -> Boolean, onProgress: (Progress) -> Unit,
    ): Report {
        val (staying, moving) = sources.partition { it.exists() && it.isIn(targetDir) && !isProtected(it) }
        val copier = Copier(moving.filter { crosses(it, targetDir) }, targetDir, isCancelled, onProgress)
        copier.lackOfSpace(moving)?.let { return it }
        val report = transfer(moving, targetDir, resolver, isCancelled, copier, changesSources = true) { source, target, occupant, log ->
            if (crosses(source, targetDir)) copier.copy(source, target) { temp ->
                val original = putInTrash(source)
                val replaced = try {
                    place(temp, target, occupant)
                } catch (e: IOException) {
                    takeBack(original, source)
                    throw e
                }
                replaced?.let { log.undo += UndoStep.Restore(it) }
                log.undo += UndoStep.MoveBackAcross(copy = target, original, source)
            } else {
                val replaced = place(source, target, occupant)
                replaced?.let { log.undo += UndoStep.Restore(it) }
                log.undo += UndoStep.MoveBack(from = target, to = source)
            }
            log.changed += listOf(source, target)
            log.moved += Moved(source, target)
        }
        return report.copy(skipped = report.skipped + staying.size)
    }

    /** Whether a move has to copy at least one of the [sources]. */
    fun crossesVolumes(sources: List<File>, targetDir: File): Boolean = sources.any { crosses(it, targetDir) }

    suspend fun restore(items: List<TrashedItem>, resolver: ConflictResolver): Report {
        val log = Log()
        val decisions = Decisions(resolver, items.map { it.content })
        for ((index, item) in items.withIndex()) {
            val original = originalOf(item)
            log.attempt(original, item.content) {
                val trash = attachedTrash(item.content)
                checkWritable(trash.volume)
                if (!item.content.exists()) throw FailedException(FailReason.MISSING)
                if (trash.volume.isProtected(original)) throw FailedException(FailReason.PROTECTED)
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
            checkSource(file, changes = true)
            log.undo += UndoStep.Restore(putInTrash(file))
            log.done++
            log.changed += file
        }
        return log.report()
    }

    fun rename(file: File, newName: String): Report {
        if (file.name == newName) return Report(done = 0, skipped = 1)
        val log = Log()
        log.attempt(file) {
            checkSource(file, changes = true)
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
        /** Copies that had to stay: what they replaced cannot go back to its place. */
        val kept = HashSet<File>()
        for (step in steps.asReversed()) when (step) {
            is UndoStep.MoveBack -> log.attempt(step.to, step.from) {
                val target = moveBack(step.from, step.to)
                log.moved += Moved(step.from, target)
                log.done++
                log.changed += listOf(step.from, target)
            }
            is UndoStep.Restore -> if (originalOf(step.item) !in kept) log.attempt(originalOf(step.item), step.item.content) {
                log.changed += takeOutOfTrash(step.item, originalOf(step.item))
                log.done++
            }
            is UndoStep.MoveBackAcross -> {
                var isBack = false
                log.attempt(step.source, step.original.content) {
                    val target = takeOutOfTrash(step.original, step.source)
                    log.moved += Moved(step.copy, target)
                    log.done++
                    log.changed += listOf(step.copy, target)
                    isBack = true
                }
                // Only now: without the original, the copy may be the last one there is.
                if (step.copy.exists()) {
                    if (isBack) log.attempt(step.copy) { putInTrash(step.copy) } else kept += step.copy
                }
            }
        }
        return log.report()
    }

    private fun takeOutOfTrash(item: TrashedItem, to: File): File {
        val target = moveBack(item.content, to)
        attachedTrash(item.content).forget(item)
        return target
    }

    /** Returns where [from] is now: [to], or a free name next to it. */
    private fun moveBack(from: File, to: File): File {
        checkWritable(attachedTrash(from).volume)
        if (!from.exists()) throw FailedException(FailReason.MISSING)
        val parent = to.parentFile!!
        makeDirs(parent)
        val target = if (to.exists() && !differsOnlyInCase(from, to)) File(parent, freeNameIn(parent, to.name, from.isDirectory)) else to
        moveOrChangeCase(from, target)
        return target
    }

    /** Where [item] was, or [TrashedItem.content] while its volume is not attached. */
    private fun originalOf(item: TrashedItem) =
        trashOf(item.content)?.let { File(it.volume.root, item.originalPath) } ?: item.content

    private fun putInTrash(file: File): TrashedItem {
        val trash = attachedTrash(file)
        return try {
            trash.put(file)
        } catch (e: IOException) {
            throw withReason(e, trash.volume)
        }
    }

    /** Copies to [targetDir] by way of the temporary folder there and keeps track of the progress. */
    private inner class Copier(
        sources: List<File>, private val targetDir: File, private val isCancelled: () -> Boolean, private val onProgress: (Progress) -> Unit,
    ) {
        private inner class Size(source: File) {
            private val files = source.walk().filter { it.isFile }.map { it.length() }.toList()
            val bytes = files.sum()
            val isTooLarge = files.any { it > (trashOf(targetDir)?.volume?.maxFileSize ?: Long.MAX_VALUE) }
        }

        private val sizes = sources.associateWith(::Size)
        private val total = sizes.values.sumOf { it.bytes }
        private var before = 0L

        /** Copies that are in their place, but may not have been written completely. */
        private val unwritten = mutableListOf<File>()

        /** The report if there is no room for what will be copied for certain. Any other obstacle is found file by file. */
        fun lackOfSpace(all: List<File>): Report? {
            val volume = trashOf(targetDir)?.volume ?: return null
            if (volume.isReadOnly || !volume.root.exists()) return null
            // Files with a name conflict may still be skipped, so they are only checked one by one.
            val certain = sizes.filter { (source, size) ->
                !size.isTooLarge && (source.isIn(targetDir) || occupant(targetDir, source.name) == null)
            }
            if (certain.values.sumOf { it.bytes } <= usableSpace(volume)) return null
            return Report(done = 0, failures = all.map { Failure(it, FailReason.NO_SPACE, volume) })
        }

        fun check(source: File) {
            if (sizes[source]?.isTooLarge == true) throw FailedException(FailReason.TOO_LARGE)
        }

        fun finished(source: File) {
            before += sizes[source]?.bytes ?: 0
        }

        /**
         * Waits until everything has been written, so that a drive can be pulled out once the task is over.
         * Until then, the originals are still there: in their place or in the trash.
         */
        fun writeOut(log: Log) {
            for (file in unwritten.asSequence().flatMap { it.walk() }.filter { it.isFile && it.length() < FLUSH_BYTES }) {
                val failed = log.failures.size
                log.attempt(file) { flush(file) }
                if (log.failures.size > failed) return
            }
        }

        /** [finish] gets the complete copy and puts it at [target]. */
        fun copy(source: File, target: File, finish: (File) -> Unit) {
            val trash = attachedTrash(targetDir)
            val volume = trash.volume
            if (sizes.getValue(source).bytes > usableSpace(volume)) throw FailedException(FailReason.NO_SPACE, volume)
            var done = before
            try {
                val temp = trash.newTempFile()
                try {
                    onProgress(Progress(source.name, done, total))
                    copyTree(source, temp, flushes = !volume.isPrimary, isCancelled) { name, bytes ->
                        done += bytes
                        onProgress(Progress(name, done, total))
                    }
                    finish(temp)
                    if (!volume.isPrimary) unwritten += target
                } catch (e: IOException) {
                    // The reason has to be found before the unfinished copy makes room again.
                    throw withReason(e, volume)
                } finally {
                    trash.deleteTemp(temp)
                }
            } catch (e: IOException) {
                throw withReason(e, volume)
            }
        }
    }

    /** What copy and move have in common: checks, name conflicts and going on after a failure. */
    private suspend fun transfer(
        sources: List<File>, targetDir: File, resolver: ConflictResolver,
        isCancelled: () -> Boolean, copier: Copier, changesSources: Boolean = false,
        run: (source: File, target: File, occupant: File?, log: Log) -> Unit,
    ): Report {
        val log = Log()
        val decisions = Decisions(resolver, sources)
        var cancelled = false
        for ((index, source) in sources.withIndex()) {
            if (isCancelled()) cancelled = true
            if (cancelled) break
            log.attempt(source, other = targetDir) {
                checkSource(source, changesSources)
                checkTarget(targetDir)
                if (targetDir.isSameOrInside(source)) throw FailedException(FailReason.INTO_ITSELF)
                copier.check(source)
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
            // Everything else would fail for the same reason.
            if (log.failures.lastOrNull()?.reason == FailReason.REMOVED) break
            cancelled = cancelled || decisions.cancelled
            copier.finished(source)
        }
        if (log.failures.none { it.reason == FailReason.REMOVED }) copier.writeOut(log)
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
                    if (isProtected(occupant)) throw FailedException(FailReason.PROTECTED)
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
        val replaced = occupant?.let(::putInTrash)
        try {
            moveToFreePlace(from, target)
        } catch (e: IOException) {
            if (replaced != null) takeBack(replaced, occupant)
            throw e
        }
        return replaced
    }

    /** Puts [item] back after a failure. */
    private fun takeBack(item: TrashedItem, to: File) {
        try {
            moveToFreePlace(item.content, to)
            trashOf(item.content)?.forget(item)
        } catch (_: IOException) {
            // It stays in the trash and can be restored from there.
        }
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

    private fun copyTree(
        from: File, to: File, flushes: Boolean, isCancelled: () -> Boolean, onBytes: (name: String, bytes: Long) -> Unit,
    ) {
        if (isCancelled()) throw CopyCancelled()
        if (from.isDirectory) {
            val children = from.listFiles() ?: throw IOException("Cannot read $from")
            if (!to.mkdir()) throw IOException("Cannot create $to")
            children.forEach { copyTree(it, File(to, it.name), flushes, isCancelled, onBytes) }
            return
        }
        // Some file systems take two different names for the same file.
        if (to.exists()) throw FileAlreadyExistsException(to.path)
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
        if (flushes && to.length() >= FLUSH_BYTES) flush(to)
        to.setLastModified(modified)
    }

    private fun crosses(source: File, targetDir: File) = trashOf(source)?.volume?.root != trashOf(targetDir)?.volume?.root

    /** What is on no attached volume is nothing to touch either. */
    private fun isProtected(file: File) = trashOf(file)?.volume?.isProtected(file) != false

    private fun isRemoved(file: File) = trashOf(file)?.volume?.root?.exists() != true

    private fun attachedTrash(file: File): Trash =
        if (isRemoved(file)) throw FailedException(FailReason.REMOVED) else trashOf(file) ?: throw FailedException(FailReason.REMOVED)

    private fun checkWritable(volume: Volume) {
        if (volume.isReadOnly) throw FailedException(FailReason.READ_ONLY)
    }

    private fun checkSource(file: File, changes: Boolean) {
        val volume = attachedTrash(file).volume
        if (volume.isProtected(file)) throw FailedException(FailReason.PROTECTED)
        if (changes) checkWritable(volume)
        if (!file.exists()) throw FailedException(FailReason.MISSING)
    }

    /** The root and "Android" are protected themselves but take new files. */
    private fun checkTarget(dir: File) {
        val volume = attachedTrash(dir).volume
        if (volume.isProtected(File(dir, "x"))) throw FailedException(FailReason.PROTECTED)
        checkWritable(volume)
        if (!dir.isDirectory) throw FailedException(FailReason.MISSING)
    }

    /** Nothing may become a trash folder or a folder of Android. */
    private fun checkNewPlace(target: File) {
        if (isProtected(target)) throw FailedException(FailReason.PROTECTED)
    }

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

    /** [e] with the reason why writing to [volume] failed, as far as that can be told. */
    private fun withReason(e: IOException, volume: Volume): IOException {
        val message = e.message.orEmpty()
        return when {
            e is FailedException || e is FileAlreadyExistsException -> e
            !volume.root.exists() -> FailedException(FailReason.REMOVED)
            "EFBIG" in message -> FailedException(FailReason.TOO_LARGE)
            usableSpace(volume) < FULL_BYTES || "ENOSPC" in message -> FailedException(FailReason.NO_SPACE, volume)
            else -> e
        }
    }

    private class FailedException(val reason: FailReason, val full: Volume? = null) : IOException(reason.name)
    private class CopyCancelled : Exception()

    private inner class Log {
        var done = 0
        var skipped = 0
        val failures = mutableListOf<Failure>()
        val undo = mutableListOf<UndoStep>()
        val changed = mutableListOf<File>()
        val moved = mutableListOf<Moved>()

        /** [source] is what the action moves, if that is not [file] itself; [other] is on the second volume involved. */
        inline fun attempt(file: File, source: File = file, other: File = source, action: () -> Unit) {
            try {
                action()
            } catch (e: IOException) {
                failures += Failure(
                    file,
                    when {
                        e is FailedException -> e.reason
                        e is FileAlreadyExistsException -> FailReason.EXISTS
                        isRemoved(source) || isRemoved(other) -> FailReason.REMOVED
                        !source.exists() -> FailReason.MISSING
                        else -> FailReason.IO
                    },
                    (e as? FailedException)?.full,
                )
            }
        }

        fun report(cancelled: Boolean = false) =
            Report(done, skipped, failures.toList(), cancelled, undo.toList(), changed.toList(), moved.toList())
    }
}
