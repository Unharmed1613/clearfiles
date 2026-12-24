package eu.clearfiles.app.work

import android.content.Context
import android.media.MediaScannerConnection
import eu.clearfiles.app.core.Choice
import eu.clearfiles.app.core.Conflict
import eu.clearfiles.app.core.ConflictResolver
import eu.clearfiles.app.core.Decision
import eu.clearfiles.app.core.FailReason
import eu.clearfiles.app.core.Failure
import eu.clearfiles.app.core.FileOperations
import eu.clearfiles.app.core.Progress
import eu.clearfiles.app.core.Report
import eu.clearfiles.app.core.Storage
import eu.clearfiles.app.core.Storages
import eu.clearfiles.app.core.TrashedItem
import eu.clearfiles.app.core.UndoStep
import eu.clearfiles.app.core.isSameOrInside
import eu.clearfiles.app.data.isUsb
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface Task {
    data class Copy(val sources: List<File>, val targetDir: File) : Task
    data class Move(val sources: List<File>, val targetDir: File) : Task
    data class Restore(val items: List<TrashedItem>) : Task
    data class Delete(val files: List<File>) : Task
    data class Rename(val file: File, val newName: String) : Task
    data class CreateFolder(val parent: File, val name: String) : Task
    data class Purge(val items: List<TrashedItem>) : Task

    /** Empties the trash of the volumes with these roots. */
    data class EmptyTrash(val roots: List<File>) : Task
    data class Undo(val steps: List<UndoStep>) : Task
}

data class Finished(val task: Task, val report: Report)

/** Runs one task at a time, independent of any screen. */
class OperationRunner(
    private val context: Context,
    private val operations: FileOperations,
    private val storages: Storages,
    private val scope: CoroutineScope,
) {
    /** Held by whatever changes files, including the automatic purge. */
    private val mutex = Mutex()
    private val _running = MutableStateFlow<Task?>(null)
    val running: StateFlow<Task?> = _running.asStateFlow()
    private val _isCopying = MutableStateFlow(false)

    /** True while files are copied, also for a move to another volume: that takes long and can be cancelled. */
    val isCopying: StateFlow<Boolean> = _isCopying.asStateFlow()
    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress.asStateFlow()
    private val _conflict = MutableStateFlow<Conflict?>(null)
    val conflict: StateFlow<Conflict?> = _conflict.asStateFlow()
    private val _finished = Channel<Finished>(Channel.UNLIMITED)

    /** Buffered, so a result waits for the next screen. */
    val finished: Flow<Finished> = _finished.receiveAsFlow()

    @Volatile private var cancelled = false

    /** Set when the running task was cancelled because one of its volumes is gone. */
    @Volatile private var volumeGone = false
    @Volatile private var answer: CompletableDeferred<Decision>? = null

    private val resolver = ConflictResolver { conflict ->
        val pending = CompletableDeferred<Decision>()
        answer = pending
        _conflict.value = conflict
        if (cancelled) pending.complete(Decision(Choice.CANCEL))
        try {
            pending.await()
        } finally {
            answer = null
            _conflict.value = null
        }
    }

    fun volumeAdded(storage: Storage) {
        if (!canClean(storage)) return
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                // Whatever is left there comes from a copy that was killed, or from a volume that was pulled out.
                storage.trash.clearTemp()
                tidyUp()
            }
        }
    }

    /** Ends a copy from or to a volume that is not there anymore. */
    fun volumeRemoved(root: File) {
        val (sources, targetDir) = when (val task = _running.value) {
            is Task.Copy -> task.sources to task.targetDir
            is Task.Move -> task.sources to task.targetDir
            else -> return
        }
        if (!targetDir.isSameOrInside(root) && sources.none { it.isSameOrInside(root) }) return
        volumeGone = true
        cancel()
    }

    /** False while another task runs. */
    fun start(task: Task): Boolean {
        if (!_running.compareAndSet(null, task)) return false
        cancelled = false
        volumeGone = false
        if (task is Task.Copy) copyStarts()
        scope.launch(Dispatchers.IO) {
            if (task is Task.Move && operations.crossesVolumes(task.sources, task.targetDir)) copyStarts()
            val report = mutex.withLock {
                try {
                    withReason(task, run(task)).also { tidyUp() }
                } catch (e: IOException) {
                    unexpected(task)
                } catch (e: RuntimeException) {
                    unexpected(task)
                }
            }
            // Android keeps no list of what is on USB drives.
            val listed = report.changed.filterNot(::isUsb)
            if (listed.isNotEmpty()) MediaScannerConnection.scanFile(context, listed.map { it.path }.toTypedArray(), null, null)
            _progress.value = null
            _isCopying.value = false
            _running.value = null
            _finished.send(Finished(task, report))
        }
        return true
    }

    private fun copyStarts() {
        _isCopying.value = true
        CopyService.start(context)
    }

    /** The user did not cancel if the volume is gone. */
    private fun withReason(task: Task, report: Report): Report {
        if (!volumeGone) return report
        // Shortly before Android notices, reading and writing just fails.
        val failures = report.failures.filterNot { it.reason == FailReason.IO }
        val isNoted = failures.any { it.reason == FailReason.REMOVED }
        if (isNoted || !report.cancelled && failures.size == report.failures.size) return report.copy(cancelled = false, failures = failures)
        val source = if (task is Task.Copy) task.sources.first() else (task as Task.Move).sources.first()
        val file = _progress.value?.let { File(source.parentFile, it.name) } ?: source
        return report.copy(cancelled = false, failures = failures + Failure(file, FailReason.REMOVED))
    }

    private fun canClean(storage: Storage) = storage.volume.isReadable && !storage.volume.isReadOnly

    /** Cards and USB drives are used elsewhere too, where an empty trash would only be in the way. */
    private fun tidyUp() = storages.all.value.filter { !it.volume.isPrimary && canClean(it) }.forEach { it.trash.removeIfEmpty() }

    fun answer(decision: Decision) {
        answer?.complete(decision)
    }

    fun cancel() {
        cancelled = true
        answer(Decision(Choice.CANCEL))
    }

    /** False if a task is running. */
    suspend fun purgeExpired(): Boolean {
        if (_running.value != null) return false
        withContext(Dispatchers.IO) { 
            mutex.withLock {
                storages.all.value.filter(::canClean).forEach { it.trash.purgeExpired() }
                tidyUp()
            }
        }
        return true
    }

    private suspend fun run(task: Task): Report = when (task) {
        is Task.Copy -> operations.copy(task.sources, task.targetDir, resolver, { cancelled }) { _progress.value = it }
        is Task.Move -> operations.move(task.sources, task.targetDir, resolver, { cancelled }) { _progress.value = it }
        is Task.Restore -> operations.restore(task.items, resolver)
        is Task.Delete -> operations.delete(task.files)
        is Task.Rename -> operations.rename(task.file, task.newName)
        is Task.CreateFolder -> operations.createFolder(task.parent, task.name)
        is Task.Undo -> operations.undo(task.steps)
        is Task.Purge -> purge(task.items)
        is Task.EmptyTrash -> {
            val trashes = storages.all.value.filter { it.volume.root in task.roots }.map { it.trash }
            purge(trashes.flatMap { it.items() }).also { trashes.forEach { it.empty() } }
        }
    }

    private fun purge(items: List<TrashedItem>): Report {
        val failures = items.mapNotNull { item ->
            val storage = storages.of(item.content)
            val reason = when {
                storage == null -> FailReason.REMOVED
                storage.volume.isReadOnly -> FailReason.READ_ONLY
                !storage.trash.purge(item) -> FailReason.IO
                else -> null
            }
            reason?.let { Failure(File(item.originalPath), it) }
        }
        return Report(done = items.size - failures.size, failures = failures)
    }

    /** A storage that fails in an unforeseen way must not take the app down or look like success. */
    private fun unexpected(task: Task): Report {
        val file = when (task) {
            is Task.Copy -> task.sources.first()
            is Task.Move -> task.sources.first()
            is Task.Delete -> task.files.first()
            is Task.Rename -> task.file
            is Task.CreateFolder -> File(task.parent, task.name)
            is Task.Restore -> File(task.items.first().originalPath)
            is Task.Purge -> File(task.items.first().originalPath)
            is Task.Undo, is Task.EmptyTrash -> storages.all.value.first().volume.root
        }
        return Report(done = 0, failures = listOf(Failure(file, FailReason.IO)))
    }
}
