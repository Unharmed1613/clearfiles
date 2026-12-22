package eu.clearfiles.app.core

import java.io.File

/** The trash folders of the store version and the debug version. Neither may touch the other's. */
private val TRASH_NAMES = listOf(".clearfiles-trash", ".clearfiles-trash-debug")

class Volume(val root: File, val trashName: String) {
    val trashDir = File(root, trashName)
    private val androidDir = File(root, "Android")
    private val lockedDirs = listOf(File(androidDir, "data"), File(androidDir, "obb"))
    private val trashDirs = (TRASH_NAMES + trashName).distinct().map { File(root, it) }

    /** Folders that Android closes to every file manager. */
    fun isLocked(file: File): Boolean = lockedDirs.any { file.isSameOrInside(it) }

    fun isTrash(file: File): Boolean = trashDirs.any { file.isSameOrInside(it) }

    /** Places that must not be moved, renamed, replaced or deleted. */
    fun isProtected(file: File): Boolean =
        root.isSameOrInside(file) || !file.isSameOrInside(root) || androidDir.isSameOrInside(file) ||
            isLocked(file) || isTrash(file)
}

/** Compares paths, ignoring case like Android's storage does. */
fun File.isSameOrInside(dir: File): Boolean {
    val own = absoluteFile.normalize().toPath()
    val other = dir.absoluteFile.normalize().toPath()
    return own.nameCount >= other.nameCount &&
        (0 until other.nameCount).all { own.getName(it).toString().equals(other.getName(it).toString(), ignoreCase = true) }
}
