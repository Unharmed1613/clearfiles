package eu.clearfiles.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import eu.clearfiles.app.core.Decision
import eu.clearfiles.app.core.Entry
import eu.clearfiles.app.core.Listing
import eu.clearfiles.app.core.SortKey
import eu.clearfiles.app.core.TrashedItem
import eu.clearfiles.app.core.favoritePath
import eu.clearfiles.app.core.followMoves
import eu.clearfiles.app.core.list
import eu.clearfiles.app.core.showLowSpaceHint
import eu.clearfiles.app.core.sortEntries
import eu.clearfiles.app.data.ViewOptions
import eu.clearfiles.app.work.Finished
import eu.clearfiles.app.work.PurgeJob
import eu.clearfiles.app.work.Task
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data class Folder(val dir: File) : Screen
    data object Trash : Screen
}

/** What was read from [dir], already sorted as in [options]. */
data class FolderContent(val dir: File, val listing: Listing, val options: ViewOptions)

/** [bytes] is the size of all [items] together. */
data class TrashContent(val items: List<TrashedItem>, val bytes: Long)

/** [exists] is false while the folder is missing. */
data class Favorite(val dir: File, val exists: Boolean)

/** Files waiting for the user to choose where they go. */
data class Transfer(val sources: List<File>, val isMove: Boolean)

/** Coming back to the app within this time does not read the whole storage again. */
private const val INDEX_MAX_AGE_MS = 60_000L
private const val DIR = "dir"
private const val IN_TRASH = "in_trash"

class FilesViewModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as ClearFilesApp
    val volume = app.volume
    val thumbnails = app.thumbnails

    private val dir = saved.getStateFlow(DIR, volume.root.path)
    private val currentDir get() = File(dir.value)
    private val inTrash = saved.getStateFlow(IN_TRASH, false)
    val screen: StateFlow<Screen> = combine(dir, inTrash, ::screenOf)
        .stateIn(viewModelScope, SharingStarted.Eagerly, screenOf(dir.value, inTrash.value))

    private fun screenOf(dir: String, inTrash: Boolean) = if (inTrash) Screen.Trash else Screen.Folder(File(dir))

    private val locale get() = app.resources.configuration.locales[0]

    /** Null until the settings have been read. */
    val options: StateFlow<ViewOptions?> = app.viewSettings.options.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _content = MutableStateFlow<FolderContent?>(null)
    val content: StateFlow<FolderContent?> = _content.asStateFlow()
    private var reading: Job? = null

    private val _selection = MutableStateFlow<Set<File>>(emptySet())
    val selection: StateFlow<Set<File>> = _selection.asStateFlow()
    private val _transfer = MutableStateFlow<Transfer?>(null)
    val transfer: StateFlow<Transfer?> = _transfer.asStateFlow()

    /** Null until the trash has been read. */
    private val _trashContent = MutableStateFlow<TrashContent?>(null)
    val trashContent: StateFlow<TrashContent?> = _trashContent.asStateFlow()

    /** Ids of the selected items in the trash. */
    private val _trashSelection = MutableStateFlow<Set<String>>(emptySet())
    val trashSelection: StateFlow<Set<String>> = _trashSelection.asStateFlow()
    private var readingTrash: Job? = null

    /** Counted up when a folder may have appeared or disappeared. */
    private val favoritesChecked = MutableStateFlow(0)
    val favorites: StateFlow<List<Favorite>> = combine(app.favorites.paths, favoritesChecked) { paths, _ ->
        val entries = paths.map { Entry(File(volume.root, it), isDirectory = true, 0, 0, isLocked = false) }
        sortEntries(entries, SortKey.NAME, descending = false, locale).map { Favorite(it.file, it.file.isDirectory) }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Size of the trash if emptying it would help against a full storage, else null. */
    private val _lowSpace = MutableStateFlow<Long?>(null)
    val lowSpace: StateFlow<Long?> = _lowSpace.asStateFlow()

    val running = app.runner.running
    val progress = app.runner.progress
    val conflict = app.runner.conflict
    private val _result = MutableStateFlow<Finished?>(null)

    /** The last result until it has been shown or a new task starts. */
    val result: StateFlow<Finished?> = _result.asStateFlow()

    init {
        viewModelScope.launch {
            app.runner.finished.collect {
                _result.value = it
                app.scope.launch(Dispatchers.IO) { app.index.update(it.report.changed) }
                val moved = it.report.moved
                if (moved.isNotEmpty()) withContext(NonCancellable) {
                    app.favorites.update { paths -> followMoves(paths, moved, volume.root) }
                }
                refresh()
            }
        }
        viewModelScope.launch { options.filterNotNull().collect { read(orParent = true) } }
    }

    fun open(dir: File) {
        clearSelection()
        saved[DIR] = dir.path
        read(orParent = false)
    }

    /** Goes to the folder above; false in the root. */
    fun up(): Boolean {
        if (currentDir == volume.root) return false
        open(currentDir.parentFile ?: volume.root)
        return true
    }

    fun refresh() {
        read(orParent = true)
        readTrash()
        favoritesChecked.update { it + 1 }
    }

    /** The app comes to the front. */
    fun resume() {
        refresh()
        app.scope.launch(Dispatchers.IO) { app.index.refresh(INDEX_MAX_AGE_MS) }
        PurgeJob.schedule(app)
        viewModelScope.launch {
            app.runner.purgeExpired()
            readTrash()
        }
    }

    fun openTrash() {
        clearSelection()
        saved[IN_TRASH] = true
    }

    fun closeTrash() {
        clearSelection()
        saved[IN_TRASH] = false
    }

    fun toggleTrash(item: TrashedItem) = _trashSelection.update { if (item.id in it) it - item.id else it + item.id }

    fun selectAllTrash() {
        _trashSelection.value = _trashContent.value?.items.orEmpty().mapTo(LinkedHashSet()) { it.id }
    }

    fun dismissLowSpace() {
        app.lowSpaceDismissed = true
        _lowSpace.value = null
    }

    fun updateOptions(change: (ViewOptions) -> ViewOptions) {
        viewModelScope.launch { app.viewSettings.update(change) }
    }

    fun toggle(file: File) = _selection.update { if (file in it) it - file else it + file }

    fun selectAll() {
        val listing = _content.value?.takeIf { it.dir == currentDir }?.listing as? Listing.Loaded ?: return
        _selection.value = listing.entries.mapTo(LinkedHashSet()) { it.file }
    }

    fun clearSelection() {
        _trashSelection.value = emptySet()
        _selection.value = emptySet()
    }

    /** Takes the selection along to another folder. */
    fun beginTransfer(isMove: Boolean) {
        _transfer.value = Transfer(_selection.value.toList(), isMove)
        clearSelection()
    }

    fun endTransfer() {
        _transfer.value = null
    }

    fun transferHere() {
        val transfer = _transfer.value ?: return
        val task = if (transfer.isMove) Task.Move(transfer.sources, currentDir) else Task.Copy(transfer.sources, currentDir)
        if (start(task)) endTransfer()
    }

    /** Adds or removes [dir]; places that cannot be favorites are left alone. */
    fun toggleFavorite(dir: File) {
        val path = favoritePath(volume, dir) ?: return
        viewModelScope.launch { app.favorites.update { if (path in it) it - path else it + path } }
    }

    fun deleteSelection() = start(Task.Delete(_selection.value.toList()))
    fun rename(file: File, newName: String) = start(Task.Rename(file, newName))
    fun createFolder(name: String) = start(Task.CreateFolder(currentDir, name))

    /** False while another task runs. */
    fun start(task: Task): Boolean {
        if (!app.runner.start(task)) return false
        _result.value = null
        clearSelection()
        return true
    }

    fun answer(decision: Decision) = app.runner.answer(decision)
    fun cancel() = app.runner.cancel()

    fun resultShown(result: Finished) {
        _result.compareAndSet(result, null)
    }

    private fun readTrash() {
        readingTrash?.cancel()
        readingTrash = viewModelScope.launch {
            val content = withContext(Dispatchers.IO) { TrashContent(app.trash.items(), app.trash.size()) }
            _trashContent.value = content
            _trashSelection.update { selected -> content.items.map { it.id }.filterTo(LinkedHashSet()) { it in selected } }
            val free = withContext(Dispatchers.IO) { volume.root.usableSpace }
            _lowSpace.value = content.bytes.takeIf { showLowSpaceHint(free, it, app.lowSpaceDismissed) }
        }
    }

    /** [orParent] moves up to the next folder that still exists. */
    private fun read(orParent: Boolean) {
        reading?.cancel()
        reading = viewModelScope.launch {
            val options = options.filterNotNull().first()
            val wanted = currentDir
            val result = withContext(Dispatchers.IO) {
                var dir = wanted
                if (orParent) while (dir != volume.root && !volume.isLocked(dir) && !dir.isDirectory) dir = dir.parentFile ?: volume.root
                val listing = when (val read = list(dir, volume, options.showHidden)) {
                    is Listing.Loaded -> Listing.Loaded(sortEntries(read.entries, options.sort, options.descending, locale))
                    else -> read
                }
                FolderContent(dir, listing, options)
            }
            if (result.dir != wanted) saved[DIR] = result.dir.path
            _content.value = result
            val existing = (result.listing as? Listing.Loaded)?.entries.orEmpty().mapTo(HashSet()) { it.file }
            _selection.update { it intersect existing }
        }
    }
}
