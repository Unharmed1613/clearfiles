package eu.clearfiles.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.clearfiles.app.R
import eu.clearfiles.app.core.Entry
import eu.clearfiles.app.core.FileKind
import eu.clearfiles.app.core.Volume
import eu.clearfiles.app.data.Thumbnails
import eu.clearfiles.app.data.kindOf
import eu.clearfiles.app.ui.theme.LocalClearColors
import java.io.File

fun FileKind.icon(): Int = when (this) {
    FileKind.FOLDER -> R.drawable.ic_folder
    FileKind.IMAGE -> R.drawable.ic_image
    FileKind.VIDEO -> R.drawable.ic_video
    FileKind.AUDIO -> R.drawable.ic_audio
    FileKind.DOCUMENT -> R.drawable.ic_document
    FileKind.ARCHIVE -> R.drawable.ic_archive
    FileKind.APK -> R.drawable.ic_apk
    FileKind.OTHER -> R.drawable.ic_file
}

fun FileKind.label(): Int = when (this) {
    FileKind.FOLDER -> R.string.kind_folder
    FileKind.IMAGE -> R.string.kind_image
    FileKind.VIDEO -> R.string.kind_video
    FileKind.AUDIO -> R.string.kind_audio
    FileKind.DOCUMENT -> R.string.kind_document
    FileKind.ARCHIVE -> R.string.kind_archive
    FileKind.APK -> R.string.kind_apk
    FileKind.OTHER -> R.string.kind_other
}

fun formatSize(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

fun formatDate(context: Context, time: Long, withTime: Boolean = false): String {
    val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH
    return DateUtils.formatDateTime(context, time, if (withTime) flags or DateUtils.FORMAT_SHOW_TIME else flags)
}

/** With [volumeOf], rows also name the folder of each entry. [reveal] is scrolled to once. */
@Composable
fun EntryList(
    entries: List<Entry>, grid: Boolean, sortedBy: String, thumbnails: Thumbnails, selection: Set<File>,
    onClick: (Entry) -> Unit, onLongClick: (Entry) -> Unit, modifier: Modifier = Modifier,
    volumeOf: ((File) -> Volume?)? = null, reveal: File? = null, onRevealed: () -> Unit = {},
) {
    if (grid) {
        val state = rememberLazyGridState()
        TopAfterSort(sortedBy) { state.scrollToItem(0) }
        Reveal(entries, reveal, onRevealed) { state.scrollToItem(it) }
        LazyVerticalGrid(
            GridCells.Adaptive(104.dp), modifier, state, contentPadding = PaddingValues(8.dp),
        ) {
            items(entries, key = { it.file.path }, contentType = { 0 }) { entry ->
                EntryTile(entry, thumbnails, entry.file in selection, { onClick(entry) }, { onLongClick(entry) })
            }
        }
    } else {
        val state = rememberLazyListState()
        TopAfterSort(sortedBy) { state.scrollToItem(0) }
        Reveal(entries, reveal, onRevealed) { state.scrollToItem(it) }
        LazyColumn(modifier, state, contentPadding = PaddingValues(vertical = 4.dp)) {
            items(entries, key = { it.file.path }, contentType = { 0 }) { entry ->
                EntryRow(entry, volumeOf, thumbnails, entry.file in selection, { onClick(entry) }, { onLongClick(entry) })
            }
        }
    }
}

/** A new order starts at the top; the kept position would show some random part of it. */
@Composable
private fun TopAfterSort(sortedBy: String, scrollToTop: suspend () -> Unit) {
    var last by rememberSaveable { mutableStateOf(sortedBy) }
    LaunchedEffect(sortedBy) {
        if (last != sortedBy) scrollToTop()
        last = sortedBy
    }
}

@Composable
private fun Reveal(entries: List<Entry>, file: File?, onRevealed: () -> Unit, scrollTo: suspend (Int) -> Unit) {
    LaunchedEffect(entries, file) {
        val index = if (file == null) -1 else entries.indexOfFirst { it.file == file }
        if (index < 0) return@LaunchedEffect
        scrollTo(index)
        onRevealed()
    }
}

@Composable
fun Volume.name(): String = if (isPrimary) stringResource(R.string.internal_storage) else label

/** The path of [dir] below the root of [volume]. */
fun pathOn(volume: Volume, dir: File): String = dir.path.drop(volume.root.path.length + 1)

/** A folder by its [path] below the root of [volume]. The end says more than the beginning. */
@Composable
fun FolderName(volume: Volume, path: String) = Text(
    when {
        path.isEmpty() -> volume.name()
        volume.isPrimary -> path
        else -> "${volume.label}/$path"
    },
    color = LocalClearColors.current.body, fontSize = 13.sp,
    maxLines = 1, overflow = TextOverflow.StartEllipsis,
    style = if (path.isEmpty()) TextStyle.Default else TextStyle(textDirection = TextDirection.Ltr),
)

@Composable
private fun EntryRow(entry: Entry, volumeOf: ((File) -> Volume?)?, thumbnails: Thumbnails, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val colors = LocalClearColors.current
    val context = LocalContext.current
    val details = if (entry.isLocked) stringResource(R.string.entry_locked) else remember(entry) {
        val date = formatDate(context, entry.modified)
        if (entry.isDirectory) date else "$date · ${formatSize(context, entry.size)}"
    }
    Row(
        Modifier.fillMaxWidth()
            .background(if (selected) colors.tint else colors.page)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .semantics { this.selected = selected }
            .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Preview(entry, thumbnails, selected, 44.dp, 24.dp, Modifier.size(44.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.file.name, color = colors.heading, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val volume = remember(entry, volumeOf) { volumeOf?.invoke(entry.file) }
            if (volume != null) FolderName(volume, pathOn(volume, entry.file.parentFile!!))
            Text(details, color = colors.body, fontSize = 13.sp)
        }
    }
}

@Composable
private fun EntryTile(entry: Entry, thumbnails: Thumbnails, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val colors = LocalClearColors.current
    Column(
        Modifier.clip(RoundedCornerShape(12.dp))
            .background(if (selected) colors.tint else colors.page)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .semantics { this.selected = selected }
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Preview(entry, thumbnails, selected, 120.dp, 40.dp, Modifier.fillMaxWidth().aspectRatio(1f))
        Text(
            entry.file.name, Modifier.padding(top = 6.dp), color = colors.heading, fontSize = 13.sp, lineHeight = 17.sp,
            textAlign = TextAlign.Center, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The thumbnail, or the icon of the file's kind while there is none. */
@Composable
private fun Preview(entry: Entry, thumbnails: Thumbnails, selected: Boolean, size: Dp, iconSize: Dp, modifier: Modifier) {
    val colors = LocalClearColors.current
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    var bitmap: Bitmap? by remember(entry, sizePx) { mutableStateOf(thumbnails.cached(entry, sizePx)) }
    LaunchedEffect(entry, sizePx) { if (bitmap == null) bitmap = thumbnails.load(entry, sizePx) }
    val kind = kindOf(entry)
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(colors.soft), Alignment.Center) {
        val shown = bitmap
        if (shown != null) {
            Image(shown.asImageBitmap(), stringResource(kind.label()), Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(
                painterResource(if (entry.isLocked) R.drawable.ic_lock else kind.icon()), stringResource(kind.label()),
                Modifier.size(iconSize), tint = colors.mark,
            )
        }
        if (selected) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(colors.action), Alignment.Center) {
                Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), tint = colors.onAction)
            }
        }
    }
}
