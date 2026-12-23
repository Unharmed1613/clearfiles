package eu.clearfiles.app.ui

import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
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
import eu.clearfiles.app.Favorite
import eu.clearfiles.app.FilesViewModel
import eu.clearfiles.app.R
import eu.clearfiles.app.Screen
import eu.clearfiles.app.core.FileKind
import eu.clearfiles.app.ui.theme.LocalClearColors
import java.io.File

private const val DISABLED_ALPHA = 0.38f

@Composable
fun HomeScreen(viewModel: FilesViewModel) {
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val transfer by viewModel.transfer.collectAsStateWithLifecycle()
    val space by viewModel.space.collectAsStateWithLifecycle()
    val trash by viewModel.trashContent.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val colors = LocalClearColors.current
    val root = viewModel.volume.root
    // While a place for other files is being chosen, only folders are of use.
    val browsing = transfer == null
    var info by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = !browsing) { viewModel.endTransfer() }

    Column(Modifier.fillMaxSize()) {
        TopBar(stringResource(R.string.app_name)) { Menu { close -> MenuItem(R.string.info) { close(); info = true } } }
        LazyVerticalGrid(
            // With large text two wide tiles in a row keep words whole.
            GridCells.Adaptive(104.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)), Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            wide("search") {
                Row(
                    Modifier.fillMaxWidth().alpha(if (browsing) 1f else DISABLED_ALPHA).clip(CircleShape).background(colors.raised)
                        .clickable(browsing, role = Role.Button) { viewModel.openSearch() }.heightIn(min = 56.dp).padding(horizontal = 16.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Icon(painterResource(R.drawable.ic_search), null, Modifier.size(24.dp), tint = colors.mark)
                    Text(stringResource(R.string.search_field), color = colors.body, fontSize = 16.sp)
                }
            }
            wide("categories") { Heading(R.string.home_categories) }
            listOf(FileKind.IMAGE, FileKind.VIDEO, FileKind.AUDIO, FileKind.DOCUMENT).forEach { kind ->
                item(kind) { Tile(kind.icon(), kind.categoryLabel(), browsing) { viewModel.open(Screen.Category(kind)) } }
            }
            item("downloads") {
                Tile(R.drawable.ic_download, R.string.category_downloads) { viewModel.open(File(root, Environment.DIRECTORY_DOWNLOADS)) }
            }
            item(FileKind.APK) { Tile(FileKind.APK.icon(), R.string.category_apks, browsing) { viewModel.open(Screen.Category(FileKind.APK)) } }
            item("recent") { Tile(R.drawable.ic_recent, R.string.recent, browsing) { viewModel.open(Screen.Recent) } }

            wide("favorites") { Heading(R.string.home_favorites) }
            if (favorites.isEmpty()) wide("no favorites") {
                Text(stringResource(R.string.home_no_favorites), Modifier.padding(horizontal = 4.dp), color = colors.body, fontSize = 14.sp, lineHeight = 20.sp)
            }
            items(favorites, key = { it.dir.path }, span = { GridItemSpan(maxLineSpan) }) { favorite ->
                FavoriteRow(
                    favorite, favorite.dir.parentFile!!.path.drop(root.path.length + 1), browsing,
                    onOpen = { viewModel.open(favorite.dir) }, onRemove = { viewModel.toggleFavorite(favorite.dir) },
                )
            }

            wide("storage") { Heading(R.string.home_storage) }
            wide("internal storage") {
                PlaceRow(R.drawable.ic_storage, stringResource(R.string.internal_storage), onClick = { viewModel.open(root) }) {
                    space?.let { Detail(stringResource(R.string.home_space, formatSize(context, it.free), formatSize(context, it.total))) }
                }
            }
            wide("trash") {
                PlaceRow(R.drawable.ic_delete, stringResource(R.string.trash), enabled = browsing, onClick = { viewModel.open(Screen.Trash) }) {
                    trash?.let { Detail(if (it.items.isEmpty()) stringResource(R.string.trash_is_empty) else formatSize(context, it.bytes)) }
                }
            }
        }
        transfer?.let { TransferBar(it, enabled = false, viewModel::endTransfer, viewModel::transferHere) }
    }
    if (info) InfoDialog { info = false }
}

/** An item across the whole width. */
private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) = item(key, span = { GridItemSpan(maxLineSpan) }) { content() }

@Composable
private fun Heading(text: Int) = Text(
    stringResource(text), Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp).semantics { heading() },
    color = LocalClearColors.current.heading, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
)

@Composable
private fun Detail(text: String) = Text(text, color = LocalClearColors.current.body, fontSize = 13.sp)

@Composable
private fun Tile(@DrawableRes icon: Int, label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = LocalClearColors.current
    Column(
        Modifier.fillMaxWidth().alpha(if (enabled) 1f else DISABLED_ALPHA).clip(RoundedCornerShape(12.dp)).background(colors.raised)
            .clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 96.dp).padding(horizontal = 6.dp, vertical = 12.dp),
        Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(icon), null, Modifier.size(28.dp), tint = colors.mark)
        Text(
            stringResource(label), color = colors.heading, fontSize = 14.sp, lineHeight = 18.sp, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PlaceRow(
    @DrawableRes icon: Int, title: String, onClick: () -> Unit, enabled: Boolean = true, dimmed: Boolean = !enabled,
    onLongClick: (() -> Unit)? = null, details: @Composable () -> Unit,
) {
    val colors = LocalClearColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                enabled, role = Role.Button, onClick = onClick, onLongClick = onLongClick,
                onLongClickLabel = if (onLongClick == null) null else stringResource(R.string.menu),
            )
            .alpha(if (dimmed) DISABLED_ALPHA else 1f).heightIn(min = 64.dp).padding(horizontal = 4.dp, vertical = 8.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(colors.soft), Alignment.Center) {
            Icon(painterResource(icon), null, Modifier.size(24.dp), tint = colors.mark)
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.heading, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            details()
        }
    }
}

/** A long press offers to remove it; a missing folder has nothing else to offer. */
@Composable
private fun FavoriteRow(favorite: Favorite, parent: String, browsing: Boolean, onOpen: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        PlaceRow(
            if (favorite.exists) R.drawable.ic_star_filled else R.drawable.ic_star, favorite.dir.name,
            onClick = { if (favorite.exists) onOpen() else menu = true },
            enabled = favorite.exists || browsing, dimmed = !favorite.exists, onLongClick = if (browsing) ({ menu = true }) else null,
        ) { if (favorite.exists) FolderName(parent) else Detail(stringResource(R.string.fail_missing)) }
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            MenuItem(R.string.favorite_remove) { menu = false; onRemove() }
        }
    }
}
