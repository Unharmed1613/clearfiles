package eu.clearfiles.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import eu.clearfiles.app.core.Decision
import eu.clearfiles.app.core.Entry
import eu.clearfiles.app.core.FileKind
import eu.clearfiles.app.core.IndexedFile
import eu.clearfiles.app.core.Listing
import eu.clearfiles.app.core.Query
import eu.clearfiles.app.core.SortKey
import eu.clearfiles.app.core.TrashedItem
import eu.clearfiles.app.core.favoritePath
import eu.clearfiles.app.core.followMoves
import eu.clearfiles.app.core.list
import eu.clearfiles.app.core.recent
import eu.clearfiles.app.core.search
import eu.clearfiles.app.core.showLowSpaceHint
import eu.clearfiles.app.core.sortEntries
import eu.clearfiles.app.core.withoutNested
import eu.clearfiles.app.data.ViewOptions
import eu.clearfiles.app.work.Finished
import eu.clearfiles.app.work.PurgeJob
import eu.clearfiles.app.work.Task
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What was read from [dir], already sorted as in [options]. */
data class FolderContent(val dir: File, val listing: Listing, val options: ViewOptions)

/** What was found for [screen]. [isComplete] is false until the storage has been read for the first time. */
data class Results(val screen: Screen, val entries: List<Entry>, val isComplete: Boolean)

/** Room on the storage, in bytes. */
data class Space(val free: Long, val total: Long)

/** [bytes] is the size of all [items] together. */
data class TrashContent(val items: List<TrashedItem>, val bytes: Long)

/** [exists] is false while the folder is missing. */
data class Favorite(val dir: File, val exists: Boolean)

/** Files waiting for the user to choose where they go. */
data class Transfer(val sources: List<File>, val isMove: Boolean)

/** Coming back to the app within this time does not read the whole storage again. */
private const val INDEX_MAX_AGE_MS = 60_000L

/** Typing goes on for this long before a search starts. */
private const val TYPING_MS = 150L
private const val STACK = "stack"

@OptIn(ExperimentalCoroutinesApi::class)
class FilesViewModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as ClearFilesApp
    val volume = app.volume
    val thumbnails = app.thumbnails

    private val _stack = MutableStateFlow(
        saved.get<ArrayList<String>>(STACK)?.let(BackStack::decode) ?: BackStack(listOf(Screen.Home)),
    )
    val stack: StateFlow<BackStack> = _stack.asStateFlow()
    private val currentDir get() = (_stack.value.top as? Screen.Folder)?.dir

    /** Set when the user opens the search, so that the keyboard comes up once. */
    var focusSearch = false

    private val locale get() = app.resources.configuration.locales[0]

    /** Null until the settings have been read. */
    val options: StateFlow<ViewOptions?> = app.viewSettings.options.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _content = MutableStateFlow<FolderContent?>(null)
    val content: StateFlow<FolderContent?> = _content.asStateFlow()
    private var reading: Job? = null

    /** Null while no results are open. */
    private val _results = MutableStateFlow<Results?>(null)
    val results: StateFlow<Results?> = _results.asStateFlow()

    private val _selection = MutableStateFlow<Set<File>>(emptySet())
    val selection: StateFlow<Set<File>> = _selection.asStateFlow()

    /** Whether the selection may be moved, renamed or deleted. Takes too long for the main thread with many files. */
    val canChangeSelection: StateFlow<Boolean> = _selection.mapLatest { files -> files.none(volume::isProtected) }
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, true)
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

    /** Null until it has been read. */
    private val _space = MutableStateFlow<Space?>(null)
    val space: StateFlow<Space?> = _space.asStateFlow()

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
                if (moved.isNotEmpty()) {
                    _transfer.update { waiting -> waiting?.copy(sources = followMoves(waiting.sources, moved)) }
                    withContext(NonCancellable) { app.favorites.update { paths -> followMoves(paths, moved, volume.root) } }
                }
                refresh()
            }
        }
        viewModelScope.launch { options.filterNotNull().collect { read(orParent = true) } }
        viewModelScope.launch(Dispatchers.Default) {
            combine(_stack.map { it.top }.distinctUntilChanged(), app.index.files, options.filterNotNull(), ::Triple)
                .collectLatest { (screen, files, options) -> find(screen, files, options) }
        }
    }

    private suspend fun find(screen: Screen, files: List<IndexedFile>?, options: ViewOptions) {
        if (screen !is Screen.Search && screen !is Screen.Category && screen != Screen.Recent) {
            _results.value = null
            return
        }
        val before = _results.value?.screen
        if (screen is Screen.Search && before is Screen.Search && screen.query.text != before.query.text) delay(TYPING_MS)
        val now = System.currentTimeMillis()
        val context = currentCoroutineContext()
        fun sorted(query: Query): List<Entry> {
            val found = search(files.orEmpty(), query, options.showHidden, now)
            context.ensureActive()
            return sortEntries(found, options.resultSort, options.resultDescending, locale)
        }
        val entries = when (screen) {
            is Screen.Search -> sorted(screen.query)
            is Screen.Category -> sorted(Query(kind = screen.kind))
            else -> recent(files.orEmpty(), options.showHidden, now)
        }
        context.ensureActive()
        _results.value = Results(screen, entries, isComplete = files != null)
        if (_selection.value.isEmpty()) return
        val existing = entries.mapTo(HashSet()) { it.file }
        if (_stack.value.top == screen) _selection.update { it intersect existing }
    }

    /** Opens a folder, on the way back below the folder the user came in through. */
    fun open(dir: File) = go(_stack.value.openFolder(dir), orParent = false)

    /** Opens results, the start page or the trash. */
    fun open(screen: Screen) = go(_stack.value.push(screen))

    fun openSearch(kind: FileKind? = null) {
        focusSearch = true
        open(Screen.Search(Query(kind = kind)))
    }

    fun updateQuery(change: (Query) -> Query) {
        val top = _stack.value.top
        if (top is Screen.Search) show(_stack.value.replaceTop(Screen.Search(change(top.query))))
    }

    /** Opens the folder of [file] and scrolls to it. */
    fun showInFolder(file: File) = go(_stack.value.push(Screen.Folder(file.parentFile ?: volume.root, reveal = file)))

    /** The file to scroll to has been reached. */
    fun revealed() {
        val top = _stack.value.top
        if (top is Screen.Folder) show(_stack.value.replaceTop(top.copy(reveal = null)))
    }

    fun back() {
        _stack.value.back(volume.root)?.let { go(it) }
    }

    private fun go(stack: BackStack, orParent: Boolean = true) {
        clearSelection()
        show(stack)
        read(orParent)
    }

    private fun show(stack: BackStack) {
        _stack.value = stack
        saved[STACK] = stack.encode()
    }

    fun refresh() {
        read(orParent = true)
        readTrash()
        favoritesChecked.update { it + 1 }
    }

    /** [files] turned out to be gone. */
    fun missing(files: List<File>) {
        refresh()
        app.scope.launch(Dispatchers.IO) { app.index.update(files) }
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
        val listing = _content.value?.takeIf { it.dir == currentDir }?.listing as? Listing.Loaded
        val entries = listing?.entries ?: _results.value?.takeIf { it.screen == _stack.value.top }?.entries ?: return
        _selection.value = entries.mapTo(LinkedHashSet()) { it.file }
    }

    fun clearSelection() {
        _trashSelection.value = emptySet()
        _selection.value = emptySet()
    }

    /** Takes the selection along to another folder. */
    fun beginTransfer(isMove: Boolean) = withSelection {
        _transfer.value = Transfer(it, isMove)
        go(_stack.value.forTransfer(Screen.Home))
    }

    /** Runs [action] with the selected files, without those that lie in a selected folder. */
    private fun withSelection(action: (List<File>) -> Unit) {
        val selected = _selection.value
        viewModelScope.launch {
            val files = withContext(Dispatchers.Default) { withoutNested(selected.toList()) }
            // A second tap must not run it twice.
            if (files.isNotEmpty() && _selection.value === selected) action(files)
        }
    }

    fun endTransfer() {
        _transfer.value = null
    }

    fun transferHere() {
        val transfer = _transfer.value ?: return
        val dir = currentDir ?: return
        val task = if (transfer.isMove) Task.Move(transfer.sources, dir) else Task.Copy(transfer.sources, dir)
        if (start(task)) endTransfer()
    }

    /** Adds or removes [dir]; places that cannot be favorites are left alone. */
    fun toggleFavorite(dir: File) {
        val path = favoritePath(volume, dir) ?: return
        viewModelScope.launch { app.favorites.update { if (path in it) it - path else it + path } }
    }

    fun deleteSelection() = withSelection { start(Task.Delete(it)) }
    fun rename(file: File, newName: String) = start(Task.Rename(file, newName))
    fun createFolder(parent: File, name: String) = start(Task.CreateFolder(parent, name))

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
            val space = withContext(Dispatchers.IO) { Space(volume.root.usableSpace, volume.root.totalSpace) }
            _space.value = space
            _lowSpace.value = content.bytes.takeIf { showLowSpaceHint(space.free, it, app.lowSpaceDismissed) }
        }
    }

    /** [orParent] moves up to the next folder that still exists. */
    private fun read(orParent: Boolean) {
        reading?.cancel()
        val wanted = currentDir ?: return
        reading = viewModelScope.launch {
            val options = options.filterNotNull().first()
            val result = withContext(Dispatchers.IO) {
                var dir = wanted
                if (orParent) while (dir != volume.root && !volume.isLocked(dir) && !dir.isDirectory) dir = dir.parentFile ?: volume.root
                val listing = when (val read = list(dir, volume, options.showHidden)) {
                    is Listing.Loaded -> Listing.Loaded(sortEntries(read.entries, options.sort, options.descending, locale))
                    else -> read
                }
                FolderContent(dir, listing, options)
            }
            val top = _stack.value.top
            if (result.dir != wanted && top is Screen.Folder) show(_stack.value.replaceTop(Screen.Folder(result.dir, top.entry)))
            _content.value = result
            val existing = (result.listing as? Listing.Loaded)?.entries.orEmpty().mapTo(HashSet()) { it.file }
            _selection.update { it intersect existing }
        }
    }
}
