package eu.clearfiles.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.clearfiles.app.FilesViewModel
import eu.clearfiles.app.R
import eu.clearfiles.app.core.FileKind
import eu.clearfiles.app.core.TrashedItem
import eu.clearfiles.app.core.daysLeft
import eu.clearfiles.app.data.kindOf
import eu.clearfiles.app.ui.theme.LocalClearColors
import eu.clearfiles.app.work.Task

private enum class TrashDialog { PURGE, EMPTY }

@Composable
fun TrashScreen(viewModel: FilesViewModel) {
    val content by viewModel.trashContent.collectAsStateWithLifecycle()
    val running by viewModel.running.collectAsStateWithLifecycle()
    val selected by viewModel.trashSelection.collectAsStateWithLifecycle()
    val idle = running == null
    val context = LocalContext.current
    val colors = LocalClearColors.current
    val items = content?.items.orEmpty()
    val selection = items.filter { it.id in selected }
    var dialog by rememberSaveable { mutableStateOf<TrashDialog?>(null) }
    var tapped by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler { if (selection.isEmpty()) viewModel.closeTrash() else viewModel.clearSelection() }

    Column(Modifier.fillMaxSize()) {
        if (selection.isEmpty()) {
            TopBar(
                stringResource(R.string.trash),
                navigation = { BarButton(R.drawable.ic_back, stringResource(R.string.back), onClick = viewModel::closeTrash) },
            ) {
                TextButton({ dialog = TrashDialog.EMPTY }, Modifier.heightIn(min = 48.dp), enabled = idle && items.isNotEmpty()) {
                    Text(stringResource(R.string.trash_empty_action))
                }
            }
        } else {
            TopBar(
                pluralStringResource(R.plurals.selected, selection.size, selection.size),
                navigation = { BarButton(R.drawable.ic_close, stringResource(R.string.select_end), onClick = viewModel::clearSelection) },
            ) {
                BarButton(R.drawable.ic_restore, stringResource(R.string.restore), idle) { viewModel.start(Task.Restore(selection)) }
                BarButton(R.drawable.ic_delete, stringResource(R.string.purge), idle) { dialog = TrashDialog.PURGE }
                Menu { close -> MenuItem(R.string.select_all) { close(); viewModel.selectAllTrash() } }
            }
        }
        val shown = content
        if (shown != null && items.isEmpty()) {
            Hint(R.drawable.ic_delete, R.string.trash_is_empty)
        } else if (shown != null) {
            Text(
                stringResource(R.string.trash_summary, formatSize(context, shown.bytes)),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = colors.body, fontSize = 14.sp, lineHeight = 20.sp,
            )
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 4.dp)) {
                items(items, key = { it.id }) { item ->
                    TrashRow(
                        item, item.id in selected,
                        onClick = { if (selection.isEmpty()) tapped = item.id else viewModel.toggleTrash(item) },
                        onLongClick = { viewModel.toggleTrash(item) },
                    )
                }
            }
        }
    }

    items.find { it.id == tapped }?.let { item ->
        AlertDialog(
            onDismissRequest = { tapped = null },
            title = { Text(item.content.name, maxLines = 4, overflow = TextOverflow.Ellipsis) },
            text = { Text(stringResource(R.string.restore_question)) },
            confirmButton = {
                TextButton(enabled = idle, onClick = { if (viewModel.start(Task.Restore(listOf(item)))) tapped = null }) {
                    Text(stringResource(R.string.restore))
                }
            },
            dismissButton = { TextButton(onClick = { tapped = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    when (dialog) {
        TrashDialog.EMPTY -> EmptyTrashDialog(idle, { if (viewModel.start(Task.EmptyTrash)) dialog = null }) { dialog = null }
        TrashDialog.PURGE -> if (selection.isEmpty()) dialog = null else ConfirmPurge(
            pluralStringResource(R.plurals.purge_title, selection.size, selection.size), idle,
            { if (viewModel.start(Task.Purge(selection))) dialog = null },
        ) { dialog = null }
        null -> Unit
    }
}

@Composable
fun EmptyTrashDialog(enabled: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) =
    ConfirmPurge(stringResource(R.string.trash_empty_title), enabled, onConfirm, onDismiss)

@Composable
private fun ConfirmPurge(title: String, enabled: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(stringResource(R.string.purge_text)) },
    confirmButton = {
        TextButton(onConfirm, enabled = enabled) { Text(stringResource(R.string.purge), color = LocalClearColors.current.error) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
)

@Composable
private fun TrashRow(item: TrashedItem, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val colors = LocalClearColors.current
    val kind = remember(item) { if (item.content.isDirectory) FileKind.FOLDER else kindOf(item.content) }
    val days = daysLeft(item.deletedAt, System.currentTimeMillis())
    val folder = item.originalPath.substringBeforeLast('/', "")
    Row(
        Modifier.fillMaxWidth()
            .background(if (selected) colors.tint else colors.page)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .semantics { this.selected = selected }
            .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(if (selected) colors.action else colors.soft), Alignment.Center) {
            Icon(
                painterResource(if (selected) R.drawable.ic_check else kind.icon()), stringResource(kind.label()),
                Modifier.size(24.dp), tint = if (selected) colors.onAction else colors.mark,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(item.content.name, color = colors.heading, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                folder.ifEmpty { stringResource(R.string.internal_storage) }, color = colors.body, fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.StartEllipsis,
                style = if (folder.isEmpty()) TextStyle.Default else TextStyle(textDirection = TextDirection.Ltr),
            )
            Text(pluralStringResource(R.plurals.days_left, days, days), color = colors.body, fontSize = 13.sp)
        }
    }
}
