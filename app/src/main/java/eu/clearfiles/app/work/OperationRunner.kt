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
import eu.clearfiles.app.core.Trash
import eu.clearfiles.app.core.TrashedItem
import eu.clearfiles.app.core.UndoStep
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
    data object EmptyTrash : Task
    data class Undo(val steps: List<UndoStep>) : Task
}

data class Finished(val task: Task, val report: Report)

/** Runs one task at a time, independent of any screen. */
class OperationRunner(
    private val context: Context,
    private val operations: FileOperations,
    private val trash: Trash,
    private val scope: CoroutineScope,
) {
    /** Held by whatever changes files, including the automatic purge. */
    private val mutex = Mutex()
    private val _running = MutableStateFlow<Task?>(null)
    val running: StateFlow<Task?> = _running.asStateFlow()
    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress.asStateFlow()
    private val _conflict = MutableStateFlow<Conflict?>(null)
    val conflict: StateFlow<Conflict?> = _conflict.asStateFlow()
    private val _finished = Channel<Finished>(Channel.UNLIMITED)

    /** Buffered, so a result waits for the next screen. */
    val finished: Flow<Finished> = _finished.receiveAsFlow()

    @Volatile private var cancelled = false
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

    init {
        // Whatever is left there comes from a copy that was killed.
        scope.launch(Dispatchers.IO) { mutex.withLock { trash.clearTemp() } }
    }

    /** False while another task runs. */
    fun start(task: Task): Boolean {
        if (!_running.compareAndSet(null, task)) return false
        cancelled = false
        if (task is Task.Copy) CopyService.start(context)
        scope.launch(Dispatchers.IO) {
            val report = mutex.withLock {
                try {
                    run(task)
                } catch (e: IOException) {
                    unexpected(task)
                } catch (e: RuntimeException) {
                    unexpected(task)
                }
            }
            if (report.changed.isNotEmpty()) {
                MediaScannerConnection.scanFile(context, report.changed.map { it.path }.toTypedArray(), null, null)
            }
            _progress.value = null
            _running.value = null
            _finished.send(Finished(task, report))
        }
        return true
    }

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
        withContext(Dispatchers.IO) { mutex.withLock { trash.purgeExpired() } }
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
        Task.EmptyTrash -> purge(trash.items()).also { trash.empty() }
    }

    private fun purge(items: List<TrashedItem>): Report {
        val (gone, left) = items.partition(trash::purge)
        return Report(done = gone.size, failures = left.map { Failure(originalFile(it), FailReason.IO) })
    }

    private fun originalFile(item: TrashedItem) = File(trash.volume.root, item.originalPath)

    /** A storage that fails in an unforeseen way must not take the app down or look like success. */
    private fun unexpected(task: Task): Report {
        val file = when (task) {
            is Task.Copy -> task.sources.first()
            is Task.Move -> task.sources.first()
            is Task.Delete -> task.files.first()
            is Task.Rename -> task.file
            is Task.CreateFolder -> File(task.parent, task.name)
            is Task.Restore -> originalFile(task.items.first())
            is Task.Purge -> originalFile(task.items.first())
            is Task.Undo, Task.EmptyTrash -> trash.volume.root
        }
        return Report(done = 0, failures = listOf(Failure(file, FailReason.IO)))
    }
}
