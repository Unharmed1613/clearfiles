package eu.clearfiles.app.ui

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.clearfiles.app.FilesViewModel
import eu.clearfiles.app.R
import eu.clearfiles.app.Screen
import eu.clearfiles.app.core.AgeFilter
import eu.clearfiles.app.core.FileKind
import eu.clearfiles.app.core.Query
import eu.clearfiles.app.core.SizeFilter
import eu.clearfiles.app.ui.theme.LocalClearColors

/** Kinds to filter by. "Other" would say nothing. */
private val FILTER_KINDS = listOf(FileKind.IMAGE, FileKind.VIDEO, FileKind.AUDIO, FileKind.DOCUMENT, FileKind.ARCHIVE, FileKind.APK)

/** Search, a category or the recently changed files. [stateKey] keeps the scroll position of this step on the way back. */
@Composable
fun ResultsScreen(viewModel: FilesViewModel, screen: Screen, stateKey: String, states: SaveableStateHolder, snackbar: SnackbarHostState) {
    val results by viewModel.results.collectAsStateWithLifecycle()
    val options by viewModel.options.collectAsStateWithLifecycle()
    val selection by viewModel.selection.collectAsStateWithLifecycle()
    val opener = rememberFileOpener(viewModel, snackbar)
    var sorting by rememberSaveable { mutableStateOf(false) }
    val query = (screen as? Screen.Search)?.query
    // While typing, the last results stay until the new ones are there.
    val shown = results?.takeIf { it.screen == screen || query != null && it.screen is Screen.Search }

    BackHandler { viewModel.back() }
    BackHandler(enabled = selection.isNotEmpty()) { viewModel.clearSelection() }

    val menu: @Composable () -> Unit = {
        Menu { close ->
            options?.let { ViewItems(it, viewModel::updateOptions, if (screen == Screen.Recent) null else ({ sorting = true }), close) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        when {
            selection.isNotEmpty() -> SelectionBar(viewModel, shown?.entries.orEmpty(), opener, inResults = true)
            query != null -> SearchBar(viewModel, query, menu)
            else -> TopBar(
                stringResource(if (screen is Screen.Category) screen.kind.categoryLabel() else R.string.recent),
                navigation = { BarButton(R.drawable.ic_back, stringResource(R.string.back), onClick = viewModel::back) },
            ) {
                BarButton(R.drawable.ic_search, stringResource(R.string.search)) { viewModel.openSearch((screen as? Screen.Category)?.kind) }
                menu()
            }
        }
        if (query != null) Filters(query, enabled = selection.isEmpty(), viewModel::updateQuery)
        if (shown != null && !shown.isEmptyYet && query?.isEmpty != true) shown.reading.forEach { volume ->
            Text(
                stringResource(R.string.storage_reading, volume.name()), Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                color = LocalClearColors.current.body, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val view = options
            when {
                query?.isEmpty == true -> Hint(R.drawable.ic_search, R.string.search_hint)
                shown == null || view == null -> Unit
                shown.isEmptyYet -> Hint(R.drawable.ic_search, R.string.search_reading)
                shown.entries.isEmpty() -> Hint(R.drawable.ic_search, R.string.search_nothing)
                else -> states.SaveableStateProvider(stateKey) {
                    EntryList(
                        shown.entries, view.grid, "${shown.screen} ${view.resultSort} ${view.resultDescending}", viewModel.thumbnails, selection,
                        onClick = {
                            when {
                                selection.isNotEmpty() -> viewModel.toggle(it.file)
                                it.isDirectory -> viewModel.open(it.file)
                                else -> opener.open(it.file)
                            }
                        },
                        onLongClick = { viewModel.toggle(it.file) },
                        Modifier.fillMaxSize(), volumeOf = viewModel::volumeOf,
                    )
                }
            }
        }
    }
    if (sorting) options?.let {
        SortDialog(it.resultSort, it.resultDescending, { sort, descending ->
            viewModel.updateOptions { old -> old.copy(resultSort = sort, resultDescending = descending) }
        }) { sorting = false }
    }
}

@Composable
private fun SearchBar(viewModel: FilesViewModel, query: Query, menu: @Composable () -> Unit) {
    val colors = LocalClearColors.current
    val focusManager = LocalFocusManager.current
    val focus = remember { FocusRequester() }
    var value by remember { mutableStateOf(TextFieldValue(query.text, TextRange(query.text.length))) }
    fun change(new: TextFieldValue) {
        val changed = new.text != value.text
        value = new
        if (changed) viewModel.updateQuery { it.copy(text = new.text) }
    }
    LaunchedEffect(Unit) {
        if (viewModel.focusSearch) focus.requestFocus()
        viewModel.focusSearch = false
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        BarButton(R.drawable.ic_back, stringResource(R.string.back), onClick = viewModel::back)
        TextField(
            value, ::change, Modifier.weight(1f).padding(vertical = 4.dp).focusRequester(focus),
            placeholder = { Text(stringResource(R.string.search_field), maxLines = 1) },
            trailingIcon = if (value.text.isEmpty()) null else ({
                BarButton(R.drawable.ic_close, stringResource(R.string.search_clear)) { change(TextFieldValue()); focus.requestFocus() }
            }),
            singleLine = true, shape = CircleShape,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = colors.raised, unfocusedContainerColor = colors.raised,
                focusedTextColor = colors.heading, unfocusedTextColor = colors.heading,
                focusedPlaceholderColor = colors.body, unfocusedPlaceholderColor = colors.body, cursorColor = colors.mark,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            ),
        )
        menu()
    }
}

@Composable
private fun Filters(query: Query, enabled: Boolean, onChange: ((Query) -> Query) -> Unit) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp),
) {
    Filter(R.string.filter_kind, query.kind, FILTER_KINDS, { stringResource(it.label()) }, enabled) { kind -> onChange { it.copy(kind = kind) } }
    Filter(
        R.string.detail_size, query.size, SizeFilter.entries, { stringResource(R.string.filter_size, sizeLabel(it)) }, enabled,
    ) { size -> onChange { it.copy(size = size) } }
    Filter(
        R.string.filter_changed, query.age, AgeFilter.entries, { pluralStringResource(R.plurals.filter_days, it.days, it.days) }, enabled,
    ) { age -> onChange { it.copy(age = age) } }
}

/** Shows the [chosen] value, or the [name] of the filter while it is off. */
@Composable
private fun <T : Any> Filter(name: Int, chosen: T?, values: List<T>, label: @Composable (T) -> String, enabled: Boolean, onChoose: (T?) -> Unit) {
    val colors = LocalClearColors.current
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            chosen != null, { open = true }, { Text(if (chosen == null) stringResource(name) else label(chosen)) }, enabled = enabled,
            trailingIcon = { Icon(painterResource(R.drawable.ic_expand), null, Modifier.size(18.dp)) },
            colors = FilterChipDefaults.filterChipColors(
                labelColor = colors.body, iconColor = colors.mark,
                selectedContainerColor = colors.tint, selectedLabelColor = colors.heading, selectedTrailingIconColor = colors.heading,
            ),
            border = FilterChipDefaults.filterChipBorder(enabled, chosen != null, borderColor = colors.mark, disabledBorderColor = colors.tint),
        )
        DropdownMenu(open, onDismissRequest = { open = false }) {
            MenuItem(R.string.filter_any, checked = chosen == null) { open = false; onChoose(null) }
            values.forEach { value -> MenuItem(label(value), checked = value == chosen) { open = false; onChoose(value) } }
        }
    }
}

/** "1 GB", where the usual formatting would give "1.0 GB". */
@Composable
private fun sizeLabel(size: SizeFilter): String {
    val measure = when (size) {
        SizeFilter.MB_10 -> Measure(10, MeasureUnit.MEGABYTE)
        SizeFilter.MB_100 -> Measure(100, MeasureUnit.MEGABYTE)
        SizeFilter.GB_1 -> Measure(1, MeasureUnit.GIGABYTE)
    }
    return MeasureFormat.getInstance(LocalConfiguration.current.locales[0], MeasureFormat.FormatWidth.SHORT).format(measure)
}

/** The title of a category. */
fun FileKind.categoryLabel(): Int = when (this) {
    FileKind.IMAGE -> R.string.category_images
    FileKind.VIDEO -> R.string.category_videos
    FileKind.AUDIO -> R.string.category_audio
    FileKind.DOCUMENT -> R.string.category_documents
    FileKind.APK -> R.string.category_apks
    else -> label()
}
