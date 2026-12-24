package eu.clearfiles.app.ui

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import eu.clearfiles.app.BuildConfig
import eu.clearfiles.app.R
import eu.clearfiles.app.core.Choice
import eu.clearfiles.app.core.Conflict
import eu.clearfiles.app.core.Contents
import eu.clearfiles.app.core.Decision
import eu.clearfiles.app.core.FailReason
import eu.clearfiles.app.core.FileKind
import eu.clearfiles.app.core.NameProblem
import eu.clearfiles.app.core.SortKey
import eu.clearfiles.app.core.UndoStep
import eu.clearfiles.app.core.checkName
import eu.clearfiles.app.core.countContents
import eu.clearfiles.app.core.extensionStart
import eu.clearfiles.app.core.withoutNested
import eu.clearfiles.app.data.kindOf
import eu.clearfiles.app.ui.theme.LocalClearColors
import eu.clearfiles.app.work.Finished
import eu.clearfiles.app.work.Task
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private fun SortKey.label() = when (this) {
    SortKey.NAME -> R.string.sort_name
    SortKey.DATE -> R.string.sort_date
    SortKey.SIZE -> R.string.sort_size
    SortKey.TYPE -> R.string.sort_type
}

@Composable
fun SortDialog(sort: SortKey, descending: Boolean, onChange: (sort: SortKey, descending: Boolean) -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.sort)) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            SortKey.entries.forEach { key ->
                RadioRow(stringResource(key.label()), sort == key) { onChange(key, descending) }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = LocalClearColors.current.tint)
            RadioRow(stringResource(R.string.sort_ascending), !descending) { onChange(sort, false) }
            RadioRow(stringResource(R.string.sort_descending), descending) { onChange(sort, true) }
        }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
)

@Composable
fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).heightIn(min = 48.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    RadioButton(selected, onClick = null)
    Text(label, Modifier.padding(start = 12.dp))
}

@Composable
fun InfoDialog(onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.app_name)) },
    text = { Text(stringResource(R.string.info_text, BuildConfig.VERSION_NAME), Modifier.verticalScroll(rememberScrollState())) },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
)

private fun NameProblem.label(): Int? = when (this) {
    NameProblem.EMPTY -> null // The button is off, that says enough.
    NameProblem.RESERVED -> R.string.name_reserved
    NameProblem.INVALID_CHARACTER -> R.string.name_invalid
    NameProblem.TOO_LONG -> R.string.name_too_long
}

/** For a new folder in [parent], or for renaming [renamed]. */
@Composable
fun NameDialog(parent: File, renamed: File?, enabled: Boolean, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    val old = renamed?.name.orEmpty()
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        // The extension stays unless the user changes it on purpose.
        val end = if (renamed == null || renamed.isDirectory) old.length else extensionStart(old).takeIf { it > 0 } ?: old.length
        mutableStateOf(TextFieldValue(old, TextRange(0, end)))
    }
    val name = value.text
    val problem = checkName(name)
    val taken = remember(name) { problem == null && !name.equals(old, ignoreCase = true) && File(parent, name).exists() }
    val message = problem?.label() ?: if (taken) R.string.name_taken else null
    val valid = enabled && problem == null && !taken && name != old
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (renamed == null) R.string.new_folder else R.string.rename)) },
        text = {
            OutlinedTextField(
                value, { value = it }, Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text(stringResource(R.string.name)) },
                supportingText = message?.let { { Text(stringResource(it)) } },
                isError = message != null, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (valid) onConfirm(name) }),
            )
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { onConfirm(name) }) {
                Text(stringResource(if (renamed == null) R.string.create else R.string.rename))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun ConflictDialog(conflict: Conflict, onDecide: (Decision) -> Unit) = key(conflict) {
    val context = LocalContext.current
    var choice by rememberSaveable { mutableStateOf(Choice.KEEP_BOTH) }
    var forAll by rememberSaveable { mutableStateOf(false) }
    val isFolder = remember { conflict.target.isDirectory }
    fun describe(file: File) = formatDate(context, file.lastModified(), withTime = true) +
        if (file.isDirectory) "" else " · ${formatSize(context, file.length())}"
    AlertDialog(
        onDismissRequest = { onDecide(Decision(Choice.CANCEL)) },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.conflict_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.conflict_text, conflict.target.name))
                Text(
                    stringResource(R.string.conflict_existing, remember { describe(conflict.target) }) + "\n" +
                        stringResource(R.string.conflict_new, remember { describe(conflict.source) }),
                    Modifier.padding(vertical = 12.dp), fontSize = 13.sp,
                )
                RadioRow(stringResource(R.string.conflict_keep_both), choice == Choice.KEEP_BOTH) { choice = Choice.KEEP_BOTH }
                RadioRow(stringResource(R.string.conflict_replace), choice == Choice.REPLACE) { choice = Choice.REPLACE }
                if (choice == Choice.REPLACE) Text(
                    stringResource(if (isFolder) R.string.conflict_replace_folder else R.string.conflict_replace_file),
                    Modifier.padding(start = 32.dp, bottom = 8.dp), fontSize = 13.sp,
                )
                RadioRow(stringResource(R.string.conflict_skip), choice == Choice.SKIP) { choice = Choice.SKIP }
                if (conflict.remaining > 0) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = LocalClearColors.current.tint)
                    Row(
                        Modifier.fillMaxWidth().toggleable(forAll, role = Role.Checkbox) { forAll = it }.heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(forAll, onCheckedChange = null)
                        Text(stringResource(R.string.conflict_for_all), Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDecide(Decision(choice, forAll)) }) { Text(stringResource(R.string.continue_action)) }
        },
        dismissButton = { TextButton(onClick = { onDecide(Decision(Choice.CANCEL)) }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun DetailsDialog(files: List<File>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val single = files.singleOrNull()
    val contents by produceState<Contents?>(null, files) {
        value = withContext(Dispatchers.IO) { countContents(withoutNested(files)) { isActive } }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(single?.name ?: pluralStringResource(R.plurals.selected, files.size, files.size), maxLines = 4, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                val isFolder = remember(files) { single?.isDirectory == true }
                val counting = stringResource(R.string.detail_counting)
                if (single != null) Detail(R.string.detail_kind, stringResource((if (isFolder) FileKind.FOLDER else kindOf(single)).label()))
                Detail(R.string.detail_size, contents?.let { formatSize(context, it.bytes) } ?: counting)
                if (single == null || isFolder) Detail(
                    R.string.detail_content,
                    contents?.let {
                        // A folder does not count itself.
                        val folders = if (isFolder) it.folders - 1 else it.folders
                        stringResource(
                            R.string.list_pair,
                            pluralStringResource(R.plurals.files, it.files, it.files), pluralStringResource(R.plurals.folders, folders, folders),
                        )
                    } ?: counting,
                )
                if (single != null) {
                    Detail(R.string.detail_date, remember { formatDate(context, single.lastModified(), withTime = true) })
                    Detail(R.string.detail_path, single.path, isPath = true)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun Detail(label: Int, text: String, isPath: Boolean = false) = Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(stringResource(label), color = LocalClearColors.current.mark, fontSize = 13.sp)
    val style = LocalTextStyle.current
    SelectionContainer { Text(text, style = if (isPath) style.copy(textDirection = TextDirection.Ltr) else style) }
}

private fun FailReason.label() = when (this) {
    FailReason.MISSING -> R.string.fail_missing
    FailReason.PROTECTED -> R.string.fail_protected
    FailReason.INTO_ITSELF -> R.string.fail_into_itself
    FailReason.EXISTS -> R.string.fail_exists
    FailReason.NO_SPACE -> R.string.fail_no_space
    FailReason.IO -> R.string.fail_io
    FailReason.READ_ONLY -> R.string.fail_read_only
    FailReason.TOO_LARGE -> R.string.fail_too_large
    FailReason.REMOVED -> R.string.fail_removed
}

/** Says what failed and why, and what went well all the same. */
@Composable
fun FailureDialog(finished: Finished, note: String?, action: (@Composable () -> Unit)?, onDismiss: () -> Unit) {
    val failures = finished.report.failures
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.result_failed, failures.size, failures.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                failures.groupBy { it.reason }.forEach { (reason, group) ->
                    Column {
                        Text(stringResource(reason.label()), color = LocalClearColors.current.error)
                        group.take(NAMED_FAILURES).forEach { Text(it.file.name, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        val more = group.size - NAMED_FAILURES
                        if (more > 0) Text(pluralStringResource(R.plurals.more, more, more), fontSize = 14.sp)
                    }
                }
                successMessage(LocalResources.current, finished)?.let { Text(it) }
                note?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        dismissButton = action,
    )
}

private const val NAMED_FAILURES = 10

/** Null if there is nothing to say. */
fun successMessage(resources: Resources, finished: Finished): String? {
    val report = finished.report
    fun count(id: Int, number: Int) = if (number == 0) null else resources.getQuantityString(id, number, number)
    val done = if (report.done == 0) null else when (finished.task) {
        is Task.Copy -> count(R.plurals.result_copied, report.done)
        is Task.Move -> listOfNotNull(
            count(R.plurals.result_moved, report.done),
            count(R.plurals.result_originals, report.undo.count { it is UndoStep.MoveBackAcross }),
        ).joinToString(". ")
        is Task.Delete -> count(R.plurals.result_deleted, report.done)
        is Task.Restore -> count(R.plurals.result_restored, report.done)
        is Task.Purge, is Task.EmptyTrash -> count(R.plurals.result_purged, report.done)
        is Task.Rename -> resources.getString(R.string.result_renamed)
        is Task.Undo -> resources.getString(R.string.result_undone)
        is Task.CreateFolder -> null // The new folder is visible.
    }
    val cancelled = if (report.cancelled) resources.getString(R.string.result_cancelled) else null
    return listOfNotNull(cancelled, done, count(R.plurals.result_skipped, report.skipped)).joinToString(" · ").ifEmpty { null }
}
