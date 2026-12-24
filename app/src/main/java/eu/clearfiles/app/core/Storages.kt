package eu.clearfiles.app.core

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What belongs to one attached volume. */
class Storage(val volume: Volume, val trash: Trash, val index: FileIndex)

/** The attached volumes. */
class Storages(private val create: (Volume) -> Storage) {
    private val _all = MutableStateFlow<List<Storage>>(emptyList())

    /** The internal storage first, then by label. */
    val all: StateFlow<List<Storage>> = _all.asStateFlow()

    data class Change(val added: List<Storage>, val removed: List<Storage>)

    /** A volume that has not changed keeps its [Storage]; any other gets a new one, with nothing read yet. */
    @Synchronized fun set(volumes: List<Volume>): Change {
        val old = _all.value
        val new = volumes.sortedWith(compareByDescending<Volume> { it.isPrimary }.thenBy { it.label })
            .map { volume -> old.find { it.volume == volume } ?: create(volume) }
        _all.value = new
        return Change(added = new - old.toSet(), removed = old - new.toSet())
    }

    /** Null if [file] is on no attached volume. */
    fun of(file: File): Storage? = _all.value.find { file.isSameOrInside(it.volume.root) }
}
