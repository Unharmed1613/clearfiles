package eu.clearfiles.app.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.clearfiles.app.FilesViewModel
import eu.clearfiles.app.R
import eu.clearfiles.app.Screen
import eu.clearfiles.app.Transfer
import eu.clearfiles.app.core.FailReason
import eu.clearfiles.app.core.Listing
import eu.clearfiles.app.data.ViewOptions
import eu.clearfiles.app.ui.theme.LocalClearColors
import eu.clearfiles.app.work.Task
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Dialog { SORT, INFO, NEW_FOLDER, RENAME, DETAILS }

@Composable
fun BrowserScreen(viewModel: FilesViewModel) {
    val snackbar = remember { SnackbarHostState() }
    val conflict by viewModel.conflict.collectAsStateWithLifecycle()
    val screen by viewModel.screen.collectAsStateWithLifecycle()
    // Outside the screens, so that the way through the trash and back keeps the scroll positions.
    val folderStates = rememberSaveableStateHolder()

    Box(Modifier.fillMaxSize().background(LocalClearColors.current.page).safeDrawingPadding()) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                when (val current = screen) {
                    is Screen.Folder -> FolderScreen(viewModel, current.dir, folderStates, snackbar)
                    Screen.Trash -> TrashScreen(viewModel)
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
            }
            LowSpaceBar(viewModel)
            RunningBar(viewModel)
        }
    }
    conflict?.let { ConflictDialog(it, viewModel::answer) }
    Result(viewModel, snackbar)
}

@Composable
private fun FolderScreen(viewModel: FilesViewModel, dir: File, folderStates: SaveableStateHolder, snackbar: SnackbarHostState) {
    val content by viewModel.content.collectAsStateWithLifecycle()
    val options by viewModel.options.collectAsStateWithLifecycle()
    val selection by viewModel.selection.collectAsStateWithLifecycle()
    val transfer by viewModel.transfer.collectAsStateWithLifecycle()
    val running by viewModel.running.collectAsStateWithLifecycle()
    val root = viewModel.volume.root
    val idle = running == null
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var dialog by rememberSaveable { mutableStateOf<Dialog?>(null) }

    fun say(message: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message)
        }
    }

    fun openWith(file: File, choose: Boolean) {
        val message = when (openFile(context, file, choose)) {
            OpenResult.Opened -> return
            OpenResult.NoApp -> R.string.open_no_app
            OpenResult.Apk -> R.string.open_apk
            OpenResult.Missing -> R.string.open_missing.also { viewModel.refresh() }
        }
        say(resources.getString(message))
    }

    fun share(files: List<File>) {
        if (files.any { !it.exists() }) {
            viewModel.refresh()
            say(resources.getString(R.string.open_missing))
        } else if (!shareFiles(context, files)) {
            say(resources.getQuantityString(R.plurals.share_limit, MAX_SHARED_FILES, MAX_SHARED_FILES))
        }
    }

    BackHandler(enabled = dir != root) { viewModel.up() }
    BackHandler(enabled = selection.isNotEmpty()) { viewModel.clearSelection() }

    Column(Modifier.fillMaxSize()) {
        if (selection.isEmpty()) {
            TopBar(if (dir == root) stringResource(R.string.internal_storage) else dir.name) {
                Menu { close ->
                    MenuItem(R.string.new_folder, enabled = idle && !viewModel.volume.isLocked(dir)) { close(); dialog = Dialog.NEW_FOLDER }
                    options?.let { FolderMenu(it, viewModel::updateOptions, { dialog = Dialog.SORT }, viewModel::openTrash, { dialog = Dialog.INFO }, close) }
                }
            }
        } else {
            val changeable = idle && selection.none(viewModel.volume::isProtected)
            val entries = (content?.listing as? Listing.Loaded)?.entries.orEmpty().filter { it.file in selection }
            val onlyFiles = entries.none { it.isDirectory }
            TopBar(
                pluralStringResource(R.plurals.selected, selection.size, selection.size),
                navigation = { BarButton(R.drawable.ic_close, stringResource(R.string.select_end), onClick = viewModel::clearSelection) },
            ) {
                BarButton(R.drawable.ic_copy, stringResource(R.string.copy), changeable) { viewModel.beginTransfer(isMove = false) }
                BarButton(R.drawable.ic_move, stringResource(R.string.move), changeable) { viewModel.beginTransfer(isMove = true) }
                BarButton(R.drawable.ic_delete, stringResource(R.string.delete), changeable) { viewModel.deleteSelection() }
                Menu { close ->
                    MenuItem(R.string.rename, enabled = changeable && selection.size == 1) { close(); dialog = Dialog.RENAME }
                    MenuItem(R.string.share, enabled = onlyFiles) { close(); share(selection.toList()) }
                    MenuItem(R.string.open_with, enabled = onlyFiles && selection.size == 1) { close(); openWith(selection.first(), choose = true) }
                    MenuItem(R.string.details) { close(); dialog = Dialog.DETAILS }
                    MenuItem(R.string.select_all) { close(); viewModel.selectAll() }
                }
            }
        }
        PathBar(root, dir, viewModel::open)
        // Only a folder that has been read is shown, otherwise its scroll position would be lost.
        val shown = content?.takeIf { it.dir == dir }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (shown != null) folderStates.SaveableStateProvider(dir.path) {
                when (val listing = shown.listing) {
                    is Listing.Loaded -> if (listing.entries.isEmpty()) Hint(R.drawable.ic_folder, R.string.folder_empty) else EntryList(
                        listing.entries, shown.options.grid, "${shown.options.sort} ${shown.options.descending}",
                        viewModel.thumbnails, selection,
                        onClick = {
                            when {
                                selection.isNotEmpty() -> viewModel.toggle(it.file)
                                it.isDirectory -> viewModel.open(it.file)
                                else -> openWith(it.file, choose = false)
                            }
                        },
                        // While a place for other files is being chosen, there is nothing to select.
                        onLongClick = { if (transfer == null) viewModel.toggle(it.file) },
                        Modifier.fillMaxSize(),
                    )
                    Listing.Locked -> Hint(R.drawable.ic_lock, R.string.folder_locked)
                    Listing.Unreadable -> Hint(R.drawable.ic_lock, R.string.folder_unreadable)
                    Listing.Missing -> Hint(R.drawable.ic_folder, R.string.folder_missing)
                }
            }
        }
        transfer?.let {
            TransferBar(it, enabled = idle && shown?.listing is Listing.Loaded, viewModel::endTransfer, viewModel::transferHere)
        }
    }

    val selected = selection.singleOrNull()
    when (dialog) {
        Dialog.SORT -> options?.let { SortDialog(it, viewModel::updateOptions) { dialog = null } }
        Dialog.INFO -> InfoDialog { dialog = null }
        Dialog.NEW_FOLDER -> NameDialog(dir, null, idle, { if (viewModel.createFolder(it)) dialog = null }) { dialog = null }
        Dialog.RENAME -> if (selected == null) dialog = null else {
            NameDialog(dir, selected, idle, { if (viewModel.rename(selected, it)) dialog = null }) { dialog = null }
        }
        Dialog.DETAILS -> if (selection.isEmpty()) dialog = null else DetailsDialog(remember(selection) { selection.toList() }) { dialog = null }
        null -> Unit
    }
}

/** Shows what became of the last task, with "Undo" where that is possible. */
@Composable
private fun Result(viewModel: FilesViewModel, snackbar: SnackbarHostState) {
    val result by viewModel.result.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val undoLabel = stringResource(R.string.undo)
    val finished = result
    val undo = finished?.report?.undo.orEmpty()
    if (finished != null && finished.report.failures.isNotEmpty()) {
        val trash by viewModel.trashContent.collectAsStateWithLifecycle()
        val trashBytes = trash?.bytes ?: 0
        var emptying by rememberSaveable { mutableStateOf(false) }
        val noSpace = trashBytes > 0 && finished.report.failures.any { it.reason == FailReason.NO_SPACE }
        if (emptying) {
            EmptyTrashDialog(enabled = true, { viewModel.start(Task.EmptyTrash) }) { emptying = false }
            return
        }
        FailureDialog(
            finished, note = if (noSpace) stringResource(R.string.trash_takes, formatSize(context, trashBytes)) else null,
            action = when {
                undo.isNotEmpty() -> ({ TextButton(onClick = { viewModel.start(Task.Undo(undo)) }) { Text(undoLabel) } })
                noSpace -> ({ TextButton(onClick = { emptying = true }) { Text(stringResource(R.string.trash_empty_action)) } })
                else -> null
            },
        ) { viewModel.resultShown(finished) }
        return
    }
    LaunchedEffect(finished) {
        if (finished == null) return@LaunchedEffect
        val message = successMessage(resources, finished)
        if (message != null) {
            snackbar.currentSnackbarData?.dismiss()
            val answer = snackbar.showSnackbar(message, if (undo.isEmpty()) null else undoLabel, duration = if (undo.isEmpty()) SnackbarDuration.Short else SnackbarDuration.Long)
            if (answer == SnackbarResult.ActionPerformed) viewModel.start(Task.Undo(undo))
        }
        viewModel.resultShown(finished)
    }
}

@Composable
private fun TransferBar(transfer: Transfer, enabled: Boolean, onCancel: () -> Unit, onConfirm: () -> Unit) {
    val colors = LocalClearColors.current
    val count = transfer.sources.size
    FlowRow(
        Modifier.fillMaxWidth().background(colors.raised).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(8.dp, Alignment.End), itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(pluralStringResource(R.plurals.selected, count, count), Modifier.weight(1f), color = colors.body, fontSize = 14.sp)
        TextButton(onCancel, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        Button(
            onConfirm, Modifier.heightIn(min = 48.dp), enabled,
            colors = ButtonDefaults.buttonColors(containerColor = colors.action, contentColor = colors.onAction),
        ) { Text(stringResource(if (transfer.isMove) R.string.move_here else R.string.copy_here)) }
    }
}

/** Offers to empty the trash when the storage is almost full. */
@Composable
private fun LowSpaceBar(viewModel: FilesViewModel) {
    val bytes by viewModel.lowSpace.collectAsStateWithLifecycle()
    val running by viewModel.running.collectAsStateWithLifecycle()
    var confirming by rememberSaveable { mutableStateOf(false) }
    val trashBytes = bytes ?: return
    val colors = LocalClearColors.current
    val swipe = rememberSwipeToDismissBoxState()
    SwipeToDismissBox(swipe, backgroundContent = {}, onDismiss = { viewModel.dismissLowSpace() }) {
        Row(
            Modifier.fillMaxWidth().background(colors.raised).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.low_space, formatSize(LocalContext.current, trashBytes)), Modifier.weight(1f),
                color = colors.heading, fontSize = 14.sp, lineHeight = 20.sp,
            )
            TextButton({ confirming = true }, Modifier.heightIn(min = 48.dp), enabled = running == null) {
                Text(stringResource(R.string.trash_empty_action))
            }
            BarButton(R.drawable.ic_close, stringResource(R.string.dismiss), onClick = viewModel::dismissLowSpace)
        }
    }
    if (confirming) EmptyTrashDialog(running == null, { if (viewModel.start(Task.EmptyTrash)) confirming = false }) { confirming = false }
}

/** Progress of the running task. Quick tasks are over before it appears. */
@Composable
private fun RunningBar(viewModel: FilesViewModel) {
    val running by viewModel.running.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(running) {
        visible = false
        if (running != null) {
            delay(300)
            visible = true
        }
    }
    if (!visible || running == null) return
    val colors = LocalClearColors.current
    val context = LocalContext.current
    val current = progress
    Row(
        Modifier.fillMaxWidth().background(colors.raised).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
            Text(current?.name ?: stringResource(R.string.working), color = colors.heading, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (current != null && current.bytesTotal > 0) {
                LinearProgressIndicator(
                    { current.bytesDone.toFloat() / current.bytesTotal }, Modifier.fillMaxWidth(), color = colors.mark, trackColor = colors.tint,
                )
                Text(
                    stringResource(R.string.progress_bytes, formatSize(context, current.bytesDone), formatSize(context, current.bytesTotal)),
                    color = colors.body, fontSize = 13.sp,
                )
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.mark, trackColor = colors.tint)
            }
        }
        if (running is Task.Copy) BarButton(R.drawable.ic_close, stringResource(R.string.cancel), onClick = viewModel::cancel)
    }
}

@Composable
fun TopBar(title: String, navigation: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
) {
    navigation()
    Text(
        title, Modifier.weight(1f).padding(horizontal = 12.dp).semantics { heading() },
        color = LocalClearColors.current.heading, fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    actions()
}

@Composable
fun BarButton(@DrawableRes icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = LocalClearColors.current
    IconButton(onClick, Modifier.size(48.dp), enabled) {
        Icon(painterResource(icon), label, tint = if (enabled) colors.heading else colors.heading.copy(alpha = 0.38f))
    }
}

@Composable
fun Menu(items: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        BarButton(R.drawable.ic_more, stringResource(R.string.menu)) { open = true }
        DropdownMenu(open, onDismissRequest = { open = false }) { items { open = false } }
    }
}

@Composable
fun MenuItem(label: Int, checked: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) = DropdownMenuItem(
    text = { Text(stringResource(label)) }, onClick = onClick, enabled = enabled,
    trailingIcon = if (checked) ({ Icon(painterResource(R.drawable.ic_check), null) }) else null,
)

@Composable
private fun FolderMenu(
    options: ViewOptions, onChange: ((ViewOptions) -> ViewOptions) -> Unit, onSort: () -> Unit,
    onTrash: () -> Unit, onInfo: () -> Unit, close: () -> Unit,
) {
    MenuItem(if (options.grid) R.string.view_list else R.string.view_grid) { close(); onChange { it.copy(grid = !it.grid) } }
    MenuItem(R.string.sort) { close(); onSort() }
    MenuItem(R.string.show_hidden, options.showHidden) { close(); onChange { it.copy(showHidden = !it.showHidden) } }
    MenuItem(R.string.trash) { close(); onTrash() }
    MenuItem(R.string.info) { close(); onInfo() }
}

/** The way from the root to [dir]; every folder on it can be tapped. */
@Composable
private fun PathBar(root: File, dir: File, onOpen: (File) -> Unit) {
    val colors = LocalClearColors.current
    val scroll = rememberScrollState()
    val folders = remember(root, dir) { generateSequence(dir) { if (it == root) null else it.parentFile }.toList().asReversed() }
    LaunchedEffect(dir, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        folders.forEachIndexed { index, folder ->
            if (index > 0) Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp), tint = colors.mark)
            Box(
                Modifier.clickable(role = Role.Button) { onOpen(folder) }.heightIn(min = 48.dp).widthIn(min = 48.dp).padding(horizontal = 8.dp),
                Alignment.Center,
            ) {
                Text(
                    if (index == 0) stringResource(R.string.internal_storage) else folder.name,
                    color = if (index == folders.lastIndex) colors.heading else colors.mark, fontSize = 14.sp, maxLines = 1,
                    fontWeight = if (index == folders.lastIndex) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
fun Hint(@DrawableRes icon: Int, text: Int) = Column(
    Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally,
) {
    val colors = LocalClearColors.current
    Icon(painterResource(icon), null, Modifier.size(48.dp), tint = colors.mark)
    Text(stringResource(text), Modifier.padding(top = 16.dp), color = colors.body, fontSize = 16.sp, textAlign = TextAlign.Center)
}
