package eu.clearfiles.app.core

import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val DAY_MS = 24L * 60 * 60 * 1000

class TrashTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var root: File
    private lateinit var volume: Volume
    private lateinit var trash: Trash
    private var now = 1_800_000_000_000L

    @Before fun setUp() {
        root = temp.newFolder("root")
        volume = Volume(root, ".clearfiles-trash")
        trash = Trash(volume) { now }
    }

    private fun file(path: String, text: String = path) = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun recordOf(item: TrashedItem) = File(volume.trashDir, "${item.id}/info.properties")

    @Test fun putMovesFileAndRecordsPath() {
        val file = file("Größe/a.txt", "content")
        val put = trash.put(file)
        assertFalse(file.exists())
        val read = Trash(volume) { now }.items().single()
        assertEquals(put, read)
        assertEquals("content", read.content.readText())
        assertEquals("Größe/a.txt", read.originalPath)
        assertEquals(now, read.deletedAt)
        assertTrue(File(volume.trashDir, ".nomedia").exists())
    }

    @Test fun putKeepsTwoFilesWithTheSameName() {
        trash.put(file("a.txt", "1"))
        now++
        trash.put(file("a.txt", "2"))
        assertEquals(listOf("2", "1"), trash.items().map { it.content.readText() })
    }

    @Test fun putMovesWholeFolders() {
        file("dir/sub/a.txt", "x")
        val item = trash.put(File(root, "dir"))
        assertEquals("x", File(item.content, "sub/a.txt").readText())
    }

    @Test fun putOfMissingOrProtectedFileThrows() {
        file("Android/data/x")
        for (file in listOf(File(root, "missing"), File(root, "Android"), File(root, "Android/data/x"), root))
            assertThrows(file.path, IOException::class.java) { trash.put(file) }
        assertTrue(File(root, "Android/data/x").exists())
        assertEquals(emptyList<File>(), volume.trashDir.listFiles().orEmpty().filter { it.name !in setOf(".nomedia", "tmp") })
    }

    @Test fun purgeExpiredRemovesOnlyOldItems() {
        val start = now
        trash.put(file("old"))
        now = start + 1
        trash.put(file("young"))
        now = start + RETENTION_MS
        assertEquals("only marked", 0, trash.purgeExpired())
        now += DAY_MS - 1
        assertEquals("not a day yet", 0, trash.purgeExpired())
        now++
        assertEquals(1, trash.purgeExpired())
        assertEquals(listOf("young"), trash.items().map { it.originalPath })
    }

    @Test fun clockSetForwardForAWhilePurgesNothing() {
        val item = trash.put(file("a"))
        val start = now
        repeat(3) {
            now = start + 2 * RETENTION_MS + it * 2 * DAY_MS
            assertEquals(0, trash.purgeExpired())
            now = start + it
            assertEquals(0, trash.purgeExpired())
        }
        assertEquals(listOf(item), trash.items())
    }

    @Test fun markFromTheFutureStartsAgain() {
        trash.put(file("a"))
        now += 3 * RETENTION_MS
        trash.purgeExpired()
        now -= RETENTION_MS
        assertEquals(0, trash.purgeExpired())
        now += DAY_MS
        assertEquals(1, trash.purgeExpired())
    }

    @Test fun restoredItemLeavesNoMarkBehind() {
        val item = trash.put(file("a"))
        now += RETENTION_MS
        trash.purgeExpired()
        assertTrue(item.content.renameTo(File(root, "a")))
        trash.forget(item)
        assertFalse(recordOf(item).parentFile!!.exists())
    }

    @Test fun namesThatOnlyOtherAppsCreateAreListed() {
        val id = UUID.randomUUID().toString()
        File(volume.trashDir, "$id/content").mkdirs()
        File(volume.trashDir, "$id/content/a.txt").writeText("x")
        File(volume.trashDir, "$id/info.properties").writeText("version=1\npath=Trip\\: What?/a.txt\ndeletedAt=$now")
        assertEquals("Trip: What?/a.txt", trash.items().single().originalPath)
    }

    @Test fun putPreparesTheFolderThatPurgeNeedsOnAFullStorage() {
        trash.put(file("a"))
        assertTrue(File(volume.trashDir, "tmp").isDirectory)
    }

    @Test fun purgeExpiredKeepsItemsFromTheFuture() {
        trash.put(file("a"))
        now -= 400 * RETENTION_MS / 30
        assertEquals(0, trash.purgeExpired())
        assertEquals(1, trash.items().size)
    }

    @Test fun purgeExpiredKeepsItemsDeletedWhileTheClockWasReset() {
        now = 5_000 // 1970
        trash.put(file("a"))
        now = 1_800_000_000_000
        assertEquals(0, trash.purgeExpired())
        assertEquals(1, trash.items().size)
    }

    private fun foreignContent(): List<File> {
        fun item(name: String, info: String?): File {
            val dir = File(volume.trashDir, name)
            val content = File(dir, "content/a.txt").apply { parentFile!!.mkdirs(); writeText("x") }
            info?.let { File(dir, "info.properties").writeText(it) }
            return content
        }
        val id = { UUID.randomUUID().toString() }
        return listOf(
            item("holiday", "version=1\npath=a.txt\ndeletedAt=1767300000000"),
            item(id(), null),
            item(id(), "version=1\npath=a.txt\ndeletedAt=soon"),
            item(id(), "version=1\ndeletedAt=1767300000000"),
            item(id(), "version=2\npath=a.txt\ndeletedAt=1767300000000"),
            item(id(), "version=1\npath=../../a.txt\ndeletedAt=1767300000000"),
            item(id(), "version=1\npath=\\u00zz\ndeletedAt=1767300000000"),
            File(volume.trashDir, "loose.txt").apply { writeText("x") },
        )
    }

    @Test fun purgeExpiredIgnoresForeignContent() {
        val foreign = foreignContent()
        assertEquals(0, trash.purgeExpired())
        assertEquals(emptyList<TrashedItem>(), trash.items())
        foreign.forEach { assertTrue(it.path, it.exists()) }
    }

    @Test fun emptyRemovesOwnItemsOnly() {
        val foreign = foreignContent()
        trash.put(file("a"))
        file("dir/b")
        trash.put(File(root, "dir"))
        assertTrue(trash.empty())
        assertEquals(emptyList<TrashedItem>(), trash.items())
        foreign.forEach { assertTrue(it.path, it.exists()) }
    }

    @Test fun recordWithoutContentIsNotListedAndIsRemoved() {
        val item = trash.put(file("a"))
        item.content.delete()
        assertEquals(emptyList<TrashedItem>(), trash.items())
        assertTrue(recordOf(item).exists())
        assertEquals(0, trash.purgeExpired())
        assertFalse(recordOf(item).parentFile!!.exists())
    }

    @Test fun forgetRemovesTheRecordAfterTheContentWasMovedOut() {
        val item = trash.put(file("a"))
        assertTrue(item.content.renameTo(File(root, "a")))
        trash.forget(item)
        assertFalse(recordOf(item).parentFile!!.exists())
        assertTrue(File(root, "a").exists())
    }

    @Test fun forgetNeverRemovesContent() {
        val item = trash.put(file("a"))
        trash.forget(item)
        assertEquals(listOf(item), trash.items())
    }

    @Test fun purgeRemovesOneItem() {
        val a = trash.put(file("a"))
        val b = trash.put(file("b"))
        assertTrue(trash.purge(a))
        assertEquals(listOf(b), trash.items())
    }

    @Test fun purgeStaysInsideTheTrash() {
        val outside = file("important/content/a")
        assertFalse(trash.purge(TrashedItem("../important", outside, "a", 0)))
        assertTrue(outside.exists())
    }

    @Test fun sizeCountsNestedFiles() {
        assertEquals(0, trash.size())
        file("dir/a", "123")
        file("dir/sub/b", "45")
        trash.put(File(root, "dir"))
        trash.put(file("c", "6"))
        assertEquals(6, trash.size())
    }

    @Test fun clearTempLeavesItemsAlone() {
        val item = trash.put(file("a"))
        val part = trash.newTempFile()
        assertFalse(part.exists())
        assertNotEquals(part, trash.newTempFile())
        part.mkdir()
        File(part, "half").writeText("x")
        trash.clearTemp()
        assertFalse(part.exists())
        assertEquals(listOf(item), trash.items())
    }

    @Test fun lowSpaceHintOnlyWhenEmptyingHelps() {
        assertTrue(showLowSpaceHint(999_999_999, 1, false))
        assertFalse(showLowSpaceHint(1_000_000_000, 1, false))
        assertFalse(showLowSpaceHint(0, 0, false))
        assertFalse(showLowSpaceHint(0, 1, true))
    }

    @Test fun daysLeftCountsStartedDays() {
        assertEquals(30, daysLeft(now, now))
        assertEquals(1, daysLeft(now - RETENTION_MS + 1, now))
        assertEquals(30, daysLeft(now + 1_000, now))
        assertEquals(0, daysLeft(now - 2 * RETENTION_MS, now))
    }

    @Test fun removeIfEmptyDeletesFolder() {
        trash.purge(trash.put(file("a")))
        trash.removeIfEmpty()
        assertFalse(volume.trashDir.exists())
    }

    @Test fun removeIfEmptyKeepsItems() {
        val item = trash.put(file("a"))
        trash.removeIfEmpty()
        assertEquals(listOf(item), trash.items())
        assertTrue(File(volume.trashDir, ".nomedia").exists())
        assertTrue(File(volume.trashDir, "tmp").isDirectory)
    }

    @Test fun removeIfEmptyKeepsForeignFiles() {
        trash.purge(trash.put(file("a")))
        val loose = File(volume.trashDir, "loose.txt").apply { writeText("x") }
        trash.removeIfEmpty()
        assertEquals("x", loose.readText())
    }

    @Test fun removeIfEmptyKeepsUnfinishedWork() {
        val part = trash.newTempFile().apply { writeText("x") }
        trash.removeIfEmpty()
        assertEquals("x", part.readText())
    }

    @Test fun putWorksAfterRemoveIfEmpty() {
        trash.purge(trash.put(file("a")))
        trash.removeIfEmpty()
        val item = trash.put(file("b"))
        assertEquals(listOf(item), trash.items())
    }
}
