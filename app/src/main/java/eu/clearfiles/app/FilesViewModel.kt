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
import eu.clearfiles.app.core.Volume
import eu.clearfiles.app.core.favoriteDir
import eu.clearfiles.app.core.favoritePath
import eu.clearfiles.app.core.followMoves
import eu.clearfiles.app.core.isSameOrInside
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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What was read from [dir], already sorted as in [options]. */
data class FolderContent(val dir: File, val listing: Listing, val options: ViewOptions)

/** What was found for [screen], without the volumes still [reading]. [isEmptyYet]: no volume has been read so far. */
data class Results(val screen: Screen, val entries: List<Entry>, val reading: List<Volume>, val isEmptyYet: Boolean)

/** Room on the storage, in bytes. */
data class Space(val free: Long, val total: Long)

/** An attached volume. [space] is null until it has been read. */
data class StorageRow(val volume: Volume, val space: Space?)

data class TrashEntry(val item: TrashedItem, val volume: Volume) {
    /** Ids would not do: a cloned USB drive has the same ones as the original. */
    val key get() = item.content.path
}

/** Everything in the trashes of the attached volumes, and how much each of them takes up. */
data class TrashContent(val entries: List<TrashEntry>, val bytes: Map<Volume, Long>)

/** [dir] is null while the volume is not attached, [exists] is false while the folder is missing. */
data class Favorite(val path: String, val name: String, val dir: File?, val exists: Boolean)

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

    /** The attached volumes, the internal storage first. */
    val volumes: StateFlow<List<Volume>> = app.storages.all.map { all -> all.map { it.volume } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, app.storages.all.value.map { it.volume })
    val internalRoot: File = app.storages.all.value.first().volume.root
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
    val canChangeSelection: StateFlow<Boolean> = selectionAllows { !it.isReadOnly }

    /** Whether the selection may be copied: that also works from a read-only volume. */
    val canCopySelection: StateFlow<Boolean> = selectionAllows { true }
    private val _transfer = MutableStateFlow<Transfer?>(null)
    val transfer: StateFlow<Transfer?> = _transfer.asStateFlow()

    /** Null until the trash has been read. */
    private val _trashContent = MutableStateFlow<TrashContent?>(null)
    val trashContent: StateFlow<TrashContent?> = _trashContent.asStateFlow()

    /** [TrashEntry.key] of the selected items in the trash. */
    private val _trashSelection = MutableStateFlow<Set<String>>(emptySet())
    val trashSelection: StateFlow<Set<String>> = _trashSelection.asStateFlow()
    private var readingTrash: Job? = null

    /** Counted up when a folder may have appeared or disappeared. */
    private val favoritesChecked = MutableStateFlow(0)
    val favorites: StateFlow<List<Favorite>> = combine(app.favorites.paths, volumes, favoritesChecked) { paths, volumes, _ ->
        val entries = paths.associateBy { Entry(File(it), isDirectory = true, 0, 0, isLocked = false) }
        sortEntries(entries.keys.toList(), SortKey.NAME, descending = false, locale).map { entry ->
            val path = entries.getValue(entry)
            val dir = favoriteDir(path, volumes)
            Favorite(path, entry.file.name, dir, exists = dir?.isDirectory == true)
        }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Size of the trash if emptying it would help against a full storage, else null. */
    private val _lowSpace = MutableStateFlow<Long?>(null)
    val lowSpace: StateFlow<Long?> = _lowSpace.asStateFlow()

    /** By the root of the volume. */
    private val spaces = MutableStateFlow<Map<File, Space>>(emptyMap())
    val storages: StateFlow<List<StorageRow>> = combine(volumes, spaces) { volumes, spaces ->
        volumes.map { StorageRow(it, spaces[it.root]) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, volumes.value.map { StorageRow(it, null) })

    /** Name of the volume that was removed while one of its folders was open, until that has been shown. */
    private val _removed = MutableStateFlow<String?>(null)
    val removed: StateFlow<String?> = _removed.asStateFlow()

    val running = app.runner.running
    val isCopying = app.runner.isCopying
    val progress = app.runner.progress
    val conflict = app.runner.conflict
    private val _result = MutableStateFlow<Finished?>(null)

    /** The last result until it has been shown or a new task starts. */
    val result: StateFlow<Finished?> = _result.asStateFlow()

    init {
        viewModelScope.launch {
            app.runner.finished.collect {
                _result.value = it
                app.filesChanged(it.report.changed)
                val moved = it.report.moved
                if (moved.isNotEmpty()) {
                    _transfer.update { waiting -> waiting?.copy(sources = followMoves(waiting.sources, moved)) }
                    withContext(NonCancellable) { app.favorites.update { paths -> followMoves(paths, moved, volumes.value) } }
                }
                refresh()
            }
        }
        viewModelScope.launch { options.filterNotNull().collect { read(orParent = true) } }
        viewModelScope.launch(Dispatchers.Default) {
            combine(_stack.map { it.top }.distinctUntilChanged(), indexed, options.filterNotNull(), ::Triple)
                .collectLatest { (screen, indexed, options) -> find(screen, indexed, options) }
        }
        viewModelScope.launch {
            var before = volumes.value
            volumes.collect { now ->
                val gone = before.filter { old -> now.none { it.root == old.root } }
                if (now != before) volumesChanged(gone)
                before = now
            }
        }
    }

    /** What is known of the files on each volume. */
    private val indexed get() = app.storages.all.flatMapLatest { all ->
        val readable = all.filter { it.volume.isReadable }
        combine(readable.map { storage -> storage.index.files.map { storage.volume to it } }) { it.toList() }
    }

    private fun selectionAllows(isAllowed: (Volume) -> Boolean) = combine(_selection, volumes) { files, _ -> files }
        .mapLatest { files -> files.all { file -> volumeOf(file)?.let { isAllowed(it) && !it.isProtected(file) } == true } }
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** Null if [file] is on no attached volume. */
    fun volumeOf(file: File): Volume? = app.storages.of(file)?.volume

    private fun volumesChanged(gone: List<Volume>) {
        fun isGone(file: File) = gone.any { file.isSameOrInside(it.root) }
        currentDir?.let { dir -> _removed.value = gone.find { dir.isSameOrInside(it.root) }?.label ?: _removed.value }
        _selection.update { files -> if (files.any(::isGone)) emptySet() else files }
        _transfer.update { waiting -> waiting?.takeIf { it.sources.none(::isGone) } }
        if (gone.isNotEmpty()) show(_stack.value.without(::isGone))
        refresh()
    }

    private suspend fun find(screen: Screen, indexed: List<Pair<Volume, List<IndexedFile>?>>, options: ViewOptions) {
        if (screen !is Screen.Search && screen !is Screen.Category && screen != Screen.Recent) {
            _results.value = null
            return
        }
        val before = _results.value?.screen
        if (screen is Screen.Search && before is Screen.Search && screen.query.text != before.query.text) delay(TYPING_MS)
        val now = System.currentTimeMillis()
        val context = currentCoroutineContext()
        val files = indexed.mapNotNull { it.second }.let { it.singleOrNull() ?: it.flatten() }
        fun sorted(query: Query): List<Entry> {
            val found = search(files, query, options.showHidden, now)
            context.ensureActive()
            return sortEntries(found, options.resultSort, options.resultDescending, locale)
        }
        val entries = when (screen) {
            is Screen.Search -> sorted(screen.query)
            is Screen.Category -> sorted(Query(kind = screen.kind))
            else -> recent(files, options.showHidden, now)
        }
        context.ensureActive()
        _results.value = Results(
            screen, entries, reading = indexed.filter { it.second == null }.map { it.first }, isEmptyYet = indexed.all { it.second == null },
        )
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
    fun showInFolder(file: File) = go(_stack.value.push(Screen.Folder(file.parentFile ?: internalRoot, reveal = file)))

    /** The file to scroll to has been reached. */
    fun revealed() {
        val top = _stack.value.top
        if (top is Screen.Folder) show(_stack.value.replaceTop(top.copy(reveal = null)))
    }

    fun back() {
        _stack.value.back { volumeOf(it)?.root }?.let { go(it) }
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
        app.filesChanged(files)
    }

    /** The app comes to the front. */
    fun resume() {
        refresh()
        app.volumeWatcher.refresh()
        app.readFiles(INDEX_MAX_AGE_MS)
        PurgeJob.schedule(app)
        viewModelScope.launch {
            app.runner.purgeExpired()
            readTrash()
        }
    }

    fun toggleTrash(entry: TrashEntry) = _trashSelection.update { if (entry.key in it) it - entry.key else it + entry.key }

    fun selectAllTrash() {
        _trashSelection.value = _trashContent.value?.entries.orEmpty().mapTo(LinkedHashSet()) { it.key }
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
        val path = volumeOf(dir)?.let { favoritePath(it, dir) } ?: return
        viewModelScope.launch { app.favorites.update { if (path in it) it - path else it + path } }
    }

    fun removeFavorite(path: String) {
        viewModelScope.launch { app.favorites.update { it - path } }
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

    fun removedShown() {
        _removed.value = null
    }

    fun resultShown(result: Finished) {
        _result.compareAndSet(result, null)
    }

    private fun readTrash() {
        readingTrash?.cancel()
        readingTrash = viewModelScope.launch {
            val readable = app.storages.all.value.filter { it.volume.isReadable }
            val content = withContext(Dispatchers.IO) {
                val entries = readable.flatMap { storage -> storage.trash.items().map { TrashEntry(it, storage.volume) } }
                TrashContent(entries.sortedByDescending { it.item.deletedAt }, readable.associate { it.volume to it.trash.size() })
            }
            _trashContent.value = content
            _trashSelection.update { selected -> content.entries.map { it.key }.filterTo(LinkedHashSet()) { it in selected } }
            val read = withContext(Dispatchers.IO) { readable.associate { it.volume.root to Space(it.volume.root.usableSpace, it.volume.root.totalSpace) } }
            spaces.value = read
            // Only the internal storage: a full card is no reason to worry.
            val free = read[internalRoot]?.free ?: return@launch
            val bytes = content.bytes.entries.find { it.key.isPrimary }?.value ?: 0
            _lowSpace.value = bytes.takeIf { showLowSpaceHint(free, it, app.lowSpaceDismissed) }
        }
    }

    /** [orParent] moves up to the next folder that still exists. */
    private fun read(orParent: Boolean) {
        reading?.cancel()
        val wanted = currentDir ?: return
        reading = viewModelScope.launch {
            val options = options.filterNotNull().first()
            var volume = volumeOf(wanted)
            if (volume == null) {
                // After a restart, the volumes may not have been read yet.
                app.volumeWatcher.hasRead.first { it }
                volume = volumeOf(wanted)
            }
            if (volume == null) {
                clearSelection()
                show(_stack.value.without { volumeOf(it) == null })
                return@launch read(orParent = true)
            }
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
