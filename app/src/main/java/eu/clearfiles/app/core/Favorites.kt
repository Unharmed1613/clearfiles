package eu.clearfiles.app.core

import java.io.File

/** Starts the path of a favorite that is not on the internal storage. No path below a root begins like this. */
private const val ID_PREFIX = "//"

/**
 * Path of a favorite relative to the root, with "/": "a/b" on the internal storage and "//<id>/a/b" elsewhere.
 * Null for the root, places outside of it, locked folders and volumes that could not be told apart later.
 */
fun favoritePath(volume: Volume, dir: File): String? {
    if (!dir.isSameOrInside(volume.root) || volume.root.isSameOrInside(dir) || volume.isLocked(dir)) return null
    return storedPath(volume, dir)
}

private fun storedPath(volume: Volume, file: File): String? {
    val path = file.relativeTo(volume.root).invariantSeparatorsPath
    return if (volume.isPrimary) path else volume.id?.let { "$ID_PREFIX$it/$path" }
}

/** Null if the volume of the favorite is not attached. */
fun favoriteDir(path: String, volumes: List<Volume>): File? {
    if (!path.startsWith(ID_PREFIX)) return volumes.find { it.isPrimary }?.let { File(it.root, path) }
    val id = path.removePrefix(ID_PREFIX).substringBefore('/')
    return volumes.find { it.id == id }?.let { File(it.root, path.removePrefix("$ID_PREFIX$id/")) }
}

/** The favorites after folders have [moved]: those in a moved folder go with it. */
fun followMoves(favorites: Set<String>, moved: List<Moved>, volumes: List<Volume>): Set<String> {
    fun stored(file: File) = volumes.find { file.isSameOrInside(it.root) }?.let { storedPath(it, file) }
    return moved.fold(favorites) { paths, move ->
        val from = stored(move.from) ?: return@fold paths
        val to = stored(move.to) ?: return@fold paths
        paths.mapTo(LinkedHashSet()) { path ->
            if (path.equals(from, ignoreCase = true) || path.startsWith("$from/", ignoreCase = true)) to + path.substring(from.length) else path
        }
    }
}

/** [files] where they are after folders have [moved]. */
fun followMoves(files: List<File>, moved: List<Moved>): List<File> = files.map { file ->
    moved.fold(file) { path, move ->
        if (path.isSameOrInside(move.from)) File(move.to.path + path.path.substring(move.from.path.length)) else path
    }
}
