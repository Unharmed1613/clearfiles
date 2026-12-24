package eu.clearfiles.app

import eu.clearfiles.app.core.AgeFilter
import eu.clearfiles.app.core.FileKind
import eu.clearfiles.app.core.Query
import eu.clearfiles.app.core.SizeFilter
import eu.clearfiles.app.core.isSameOrInside
import java.io.File

sealed interface Screen {
    data object Home : Screen

    /** [entry] is where the user came in, [reveal] a file to scroll to. */
    data class Folder(val dir: File, val entry: File = dir, val reveal: File? = null) : Screen
    data class Search(val query: Query = Query()) : Screen
    data class Category(val kind: FileKind) : Screen
    data object Recent : Screen
    data object Trash : Screen
}

/** The open screen and the way back from it. Never empty. */
data class BackStack(val screens: List<Screen>) {
    val top get() = screens.last()

    fun push(screen: Screen) = BackStack(screens + screen)
    fun replaceTop(screen: Screen) = BackStack(screens.dropLast(1) + screen)

    /** Folders do not pile up: back goes up through them instead. */
    fun openFolder(dir: File): BackStack = when (val top = top) {
        is Screen.Folder -> replaceTop(Screen.Folder(dir, top.entry))
        else -> push(Screen.Folder(dir))
    }

    /** Null if back leaves the app. [rootOf] is null for a folder on a volume that is gone; that one is simply left. */
    fun back(rootOf: (File) -> File?): BackStack? {
        val top = top
        val root = (top as? Screen.Folder)?.let { rootOf(it.dir) }
        if (top is Screen.Folder && root != null && top.dir != root && top.dir != top.entry && top.dir.isSameOrInside(top.entry)) {
            return replaceTop(Screen.Folder(top.dir.parentFile ?: root, top.entry))
        }
        return if (screens.size == 1) null else BackStack(screens.dropLast(1))
    }

    /** Drops the folders on the volume with this [root]. */
    fun without(root: File) = without { it.isSameOrInside(root) }

    /** Drops the folders that are gone, and leads to the start page if nothing is left. */
    fun without(isGone: (File) -> Boolean) =
        BackStack(screens.filterNot { it is Screen.Folder && isGone(it.dir) }.ifEmpty { listOf(Screen.Home) })

    /** Only folders can take files, so results do not stay on the way back. */
    fun forTransfer(home: Screen) = BackStack(listOfNotNull(home, top as? Screen.Folder))

    fun encode(): ArrayList<String> = screens.mapTo(ArrayList()) { screen ->
        val fields = when (screen) {
            is Screen.Folder -> listOf(FOLDER, screen.dir.path, screen.entry.path, screen.reveal?.path.orEmpty())
            is Screen.Search -> with(screen.query) {
                listOf(SEARCH, text.replace(SEPARATOR, ""), kind?.name.orEmpty(), size?.name.orEmpty(), age?.name.orEmpty())
            }
            is Screen.Category -> listOf(CATEGORY, screen.kind.name)
            Screen.Home -> listOf(HOME)
            Screen.Recent -> listOf(RECENT)
            Screen.Trash -> listOf(TRASH)
        }
        fields.joinToString(SEPARATOR)
    }

    companion object {
        /** Cannot be part of a file name. */
        private const val SEPARATOR = "\u0000"
        private const val HOME = "Home"
        private const val FOLDER = "Folder"
        private const val SEARCH = "Search"
        private const val CATEGORY = "Category"
        private const val RECENT = "Recent"
        private const val TRASH = "Trash"

        /** Null if anything is unreadable. */
        fun decode(saved: List<String>): BackStack? = try {
            saved.map { decodeScreen(it.split(SEPARATOR)) }.takeIf { it.isNotEmpty() }?.let(::BackStack)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IndexOutOfBoundsException) {
            null
        }

        private fun decodeScreen(fields: List<String>): Screen = when (fields[0]) {
            HOME -> Screen.Home
            FOLDER -> Screen.Folder(File(fields[1]), File(fields[2]), fields[3].ifEmpty { null }?.let(::File))
            SEARCH -> Screen.Search(
                Query(
                    fields[1], fields[2].ifEmpty { null }?.let(FileKind::valueOf),
                    fields[3].ifEmpty { null }?.let(SizeFilter::valueOf), fields[4].ifEmpty { null }?.let(AgeFilter::valueOf),
                ),
            )
            CATEGORY -> Screen.Category(FileKind.valueOf(fields[1]))
            RECENT -> Screen.Recent
            TRASH -> Screen.Trash
            else -> throw IllegalArgumentException(fields[0])
        }
    }
}
