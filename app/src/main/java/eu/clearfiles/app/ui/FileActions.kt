package eu.clearfiles.app.ui

import android.content.Context
import android.content.res.Resources
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.clearfiles.app.FilesViewModel
import eu.clearfiles.app.R
import eu.clearfiles.app.core.Entry
import eu.clearfiles.app.core.favoritePath
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private enum class SelectionDialog { RENAME, DETAILS }

/** Hands files to other apps and says so if that does not work. */
class FileOpener(
    private val viewModel: FilesViewModel, private val snackbar: SnackbarHostState,
    private val context: Context, private val resources: Resources, private val scope: CoroutineScope,
) {
    /** [choose] always asks which app to use. */
    fun open(file: File, choose: Boolean = false) {
        val message = when (openFile(context, file, choose)) {
            OpenResult.Opened -> return
            OpenResult.NoApp -> R.string.open_no_app
            OpenResult.Apk -> R.string.open_apk
            OpenResult.Missing -> R.string.open_missing.also { viewModel.missing(listOf(file)) }
        }
        say(message)
    }

    fun share(files: List<File>) {
        if (files.size > MAX_SHARED_FILES) return say(R.string.share_too_many)
        val missing = files.filterNot { it.exists() }
        if (missing.isNotEmpty()) {
            viewModel.missing(missing)
            say(R.string.open_missing)
        } else if (!shareFiles(context, files)) {
            say(R.string.share_too_many)
        }
    }

    private fun say(message: Int) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(resources.getString(message))
        }
    }
}

@Composable
fun rememberFileOpener(viewModel: FilesViewModel, snackbar: SnackbarHostState): FileOpener {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    return remember(viewModel, snackbar, context, resources, scope) { FileOpener(viewModel, snackbar, context, resources, scope) }
}

/** Replaces the top bar while something in [entries] is selected. */
@Composable
fun SelectionBar(viewModel: FilesViewModel, entries: List<Entry>, opener: FileOpener, inResults: Boolean) {
    val selection by viewModel.selection.collectAsStateWithLifecycle()
    val running by viewModel.running.collectAsStateWithLifecycle()
    val canChange by viewModel.canChangeSelection.collectAsStateWithLifecycle()
    val canCopy by viewModel.canCopySelection.collectAsStateWithLifecycle()
    val idle = running == null
    val changeable = idle && canChange
    val onlyFiles = remember(entries, selection) { entries.none { it.isDirectory && it.file in selection } }
    val selected = selection.singleOrNull()
    var dialog by rememberSaveable { mutableStateOf<SelectionDialog?>(null) }

    TopBar(
        pluralStringResource(R.plurals.selected, selection.size, selection.size),
        navigation = { BarButton(R.drawable.ic_close, stringResource(R.string.select_end), onClick = viewModel::clearSelection) },
    ) {
        BarButton(R.drawable.ic_copy, stringResource(R.string.copy), idle && canCopy) { viewModel.beginTransfer(isMove = false) }
        BarButton(R.drawable.ic_move, stringResource(R.string.move), changeable) { viewModel.beginTransfer(isMove = true) }
        BarButton(R.drawable.ic_delete, stringResource(R.string.delete), changeable) { viewModel.deleteSelection() }
        Menu { close ->
            if (inResults && selected != null) MenuItem(R.string.show_in_folder) { close(); viewModel.showInFolder(selected) }
            MenuItem(R.string.rename, enabled = changeable && selected != null) { close(); dialog = SelectionDialog.RENAME }
            MenuItem(R.string.share, enabled = onlyFiles) { close(); opener.share(selection.toList()) }
            MenuItem(R.string.open_with, enabled = onlyFiles && selected != null) { close(); selected?.let { opener.open(it, choose = true) } }
            if (selected != null && !onlyFiles) FavoriteItem(viewModel, selected) { close(); viewModel.clearSelection() }
            MenuItem(R.string.details) { close(); dialog = SelectionDialog.DETAILS }
            MenuItem(R.string.select_all) { close(); viewModel.selectAll() }
        }
    }

    when (dialog) {
        SelectionDialog.RENAME -> if (selected == null) dialog = null else {
            NameDialog(selected.parentFile!!, selected, idle, { if (viewModel.rename(selected, it)) dialog = null }) { dialog = null }
        }
        SelectionDialog.DETAILS -> DetailsDialog(remember(selection) { selection.toList() }) { dialog = null }
        null -> Unit
    }
}

/** Adds [dir] to the favorites or removes it. Not shown for folders that cannot be favorites. */
@Composable
fun FavoriteItem(viewModel: FilesViewModel, dir: File, close: () -> Unit) {
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val path = remember(dir) { viewModel.volumeOf(dir)?.let { favoritePath(it, dir) } } ?: return
    val isFavorite = favorites.any { it.path == path }
    MenuItem(if (isFavorite) R.string.favorite_remove else R.string.favorite_add) { close(); viewModel.toggleFavorite(dir) }
}
