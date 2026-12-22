package eu.clearfiles.app.core

import java.io.File

/** Path of a favorite relative to the root, with "/". Null for the root, places outside of it and locked folders. */
fun favoritePath(volume: Volume, dir: File): String? {
    if (!dir.isSameOrInside(volume.root) || volume.root.isSameOrInside(dir) || volume.isLocked(dir)) return null
    return dir.relativeTo(volume.root).invariantSeparatorsPath
}

/** The favorites after folders have [moved]: those in a moved folder go with it. */
fun followMoves(favorites: Set<String>, moved: List<Moved>, root: File): Set<String> =
    moved.fold(favorites) { paths, move ->
        val from = move.from.relativeTo(root).invariantSeparatorsPath
        val to = move.to.relativeTo(root).invariantSeparatorsPath
        paths.mapTo(LinkedHashSet()) { path ->
            if (path.equals(from, ignoreCase = true) || path.startsWith("$from/", ignoreCase = true)) to + path.substring(from.length) else path
        }
    }

/** [files] where they are after folders have [moved]. */
fun followMoves(files: List<File>, moved: List<Moved>): List<File> = files.map { file ->
    moved.fold(file) { path, move ->
        if (path.isSameOrInside(move.from)) File(move.to.path + path.path.substring(move.from.path.length)) else path
    }
}
