package eu.clearfiles.app.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class StoragesTest {
    private val storages = Storages { Storage(it, Trash(it), FileIndex(it, { FileKind.OTHER })) }
    private val a = volume("/s/A", "a")
    private val ab = volume("/s/AB", "ab")

    private fun volume(path: String, id: String, label: String = id) = Volume(File(path), ".clearfiles-trash", id = id, label = label)
    private fun volumeOf(path: String) = storages.of(File(path))?.volume

    @Test fun fileBelongsToTheVolumeItIsOn() {
        storages.set(listOf(a, ab))
        assertEquals(a, volumeOf("/s/A/x"))
        assertEquals(ab, volumeOf("/s/AB/x"))
        assertEquals(a, volumeOf("/s/A"))
        assertEquals(a, volumeOf("/s/a/x"))
        assertNull(volumeOf("/s/C/x"))
    }

    @Test fun volumesThatStayKeepTheirStorage() {
        storages.set(listOf(a, ab))
        val (first, second) = storages.all.value
        val change = storages.set(listOf(a.copy()))
        assertEquals(listOf(second), change.removed)
        assertEquals(emptyList<Storage>(), change.added)
        assertSame(first, storages.all.value.single())
    }

    @Test fun changedVolumeIsANewStorage() {
        storages.set(listOf(a))
        val old = storages.all.value.single()
        val change = storages.set(listOf(a.copy(isReadOnly = true)))
        assertEquals(listOf(old), change.removed)
        assertEquals(storages.all.value, change.added)
        assertEquals(true, change.added.single().volume.isReadOnly)
    }

    @Test fun internalStorageComesFirstThenByLabel() {
        val internal = volume("/s/0", PRIMARY_ID, "Internal")
        storages.set(listOf(volume("/s/1", "1", "USB"), volume("/s/2", "2", "Card"), internal))
        assertEquals(listOf("Internal", "Card", "USB"), storages.all.value.map { it.volume.label })
    }
}
