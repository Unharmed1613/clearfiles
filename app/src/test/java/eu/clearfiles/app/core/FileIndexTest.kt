package eu.clearfiles.app.core

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileIndexTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var root: File
    private lateinit var index: FileIndex
    private var time = 0L

    /** Runs for every file the scan comes across. */
    @Volatile private var onFile: (File) -> Unit = {}

    @Before fun setUp() {
        root = temp.newFolder("root")
        index = FileIndex(Volume(root, ".clearfiles-trash"), { onFile(it); FileKind.OTHER }) { time }
    }

    private fun path(path: String) = File(root, path)
    private fun file(path: String) = path(path).apply { parentFile!!.mkdirs(); writeText(path) }
    private fun refresh(maxAgeMs: Long = 0) = runBlocking { index.refresh(maxAgeMs) }
    private fun update(vararg changed: File) = runBlocking { index.update(changed.toList()) }

    /** Sorted, so that an entry listed twice is noticed. */
    private fun paths() = index.files.value!!.map { it.entry.file.relativeTo(root).invariantSeparatorsPath }.sorted()

    @Test fun scanFindsNestedFilesAndFolders() {
        file("a/b/c.txt")
        file("Größe.txt")
        assertNull(index.files.value)
        refresh()
        assertEquals(listOf("Größe.txt", "a", "a/b", "a/b/c.txt"), paths())
        val found = index.files.value!!.associateBy { it.entry.file.name }
        assertEquals(FileKind.FOLDER, found.getValue("a").kind)
        assertEquals(FileKind.OTHER, found.getValue("c.txt").kind)
        assertEquals(9L, found.getValue("c.txt").entry.size)
        assertEquals(path("a/b/c.txt").lastModified(), found.getValue("c.txt").entry.modified)
        assertEquals("große.txt", found.getValue("Größe.txt").searchName)
        assertFalse(index.isScanning.value)
    }

    @Test fun scanSkipsLockedFoldersAndBothTrashes() {
        listOf("Android/data/x/a", "Android/obb/a", ".clearfiles-trash/a", ".clearfiles-trash-debug/a", "Android/media/a").forEach(::file)
        refresh()
        assertEquals(listOf("Android", "Android/media", "Android/media/a"), paths())
    }

    @Test fun filesInHiddenFolderAreHidden() {
        listOf(".x/y/a.txt", "b/.c", "b/d").forEach(::file)
        refresh()
        val hidden = { index.files.value!!.filter { it.isHidden }.map { it.entry.file.name }.toSet() }
        assertEquals(setOf(".x", "y", "a.txt", ".c"), hidden())
        file(".x/y/new.txt")
        update(path(".x/y/new.txt"))
        assertEquals(setOf(".x", "y", "a.txt", ".c", "new.txt"), hidden())
    }

    @Test fun scanDoesNotFollowLinks() {
        file("a/b.txt")
        val linked = try {
            Files.createSymbolicLink(path("a/up").toPath(), root.toPath())
            true
        } catch (_: Exception) {
            false
        }
        assumeTrue(linked)
        refresh()
        assertEquals(listOf("a", "a/b.txt"), paths())
    }

    @Test fun oldListStaysWhileScanning() {
        file("a")
        refresh()
        file("b")
        var during: List<IndexedFile>? = null
        var scanning = false
        onFile = { during = index.files.value; scanning = index.isScanning.value }
        refresh()
        assertNotNull(during)
        assertEquals(1, during!!.size)
        assertEquals(true, scanning)
        assertEquals(listOf("a", "b"), paths())
    }

    @Test fun cancelledScanKeepsOldList() {
        file("a")
        refresh()
        file("b")
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        onFile = { reached.countDown(); release.await() }
        runBlocking {
            val scan = launch(Dispatchers.IO) { index.refresh() }
            reached.await()
            scan.cancel()
            release.countDown()
            scan.cancelAndJoin()
        }
        assertEquals(listOf("a"), paths())
        assertFalse(index.isScanning.value)
    }

    @Test fun refreshRespectsMaxAge() {
        time = 1_000
        refresh(60)
        file("a")
        time = 1_059
        refresh(60)
        assertEquals(emptyList<String>(), paths())
        time = 1_060
        refresh(60)
        assertEquals(listOf("a"), paths())
    }

    @Test fun refreshAfterClockWasSetBack() {
        time = 1_000
        refresh(60)
        file("a")
        time = 0
        refresh(60)
        assertEquals(listOf("a"), paths())
    }

    @Test fun updateRemovesDeletedFolderWithContents() {
        listOf("a/b/c.txt", "ab.txt").forEach(::file)
        refresh()
        path("a").deleteRecursively()
        update(path("a"))
        assertEquals(listOf("ab.txt"), paths())
    }

    @Test fun updateAddsMovedFolderWithContents() {
        file("a/b/c.txt")
        refresh()
        path("x/y").mkdirs()
        path("a").renameTo(path("x/y/a"))
        update(path("a"), path("x/y/a"))
        assertEquals(listOf("x", "x/y", "x/y/a", "x/y/a/b", "x/y/a/b/c.txt"), paths())
    }

    @Test fun updateWithFolderAndFileInItListsBothOnce() {
        file("a/b.txt")
        refresh()
        update(path("a/b.txt"), path("a"))
        assertEquals(listOf("a", "a/b.txt"), paths())
    }

    @Test fun updateIgnoresPlacesThatAreNotIndexed() {
        refresh()
        update(file(".clearfiles-trash/a"), file("Android/data/a"))
        assertEquals(emptyList<String>(), paths())
    }

    @Test fun updateIgnoresCase() {
        file("foto.jpg")
        refresh()
        path("foto.jpg").renameTo(path("Foto.jpg"))
        update(path("foto.jpg"), path("Foto.jpg"))
        assertEquals(listOf("Foto.jpg"), paths())
    }

    @Test fun updateDuringScanWins() {
        file("a")
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        onFile = { reached.countDown(); release.await() }
        runBlocking {
            launch(Dispatchers.IO) { index.refresh() }
            reached.await()
            path("a").delete()
            val update = launch(Dispatchers.IO) { index.update(listOf(path("a"))) }
            release.countDown()
            update.join()
        }
        assertEquals(emptyList<String>(), paths())
    }

    @Test fun updateBeforeFirstScanDoesNothing() {
        update(file("a"))
        assertNull(index.files.value)
    }

    @Test fun updateDuringScanShowsAtOnce() {
        listOf("a", "b").forEach(::file)
        refresh()
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        onFile = { reached.countDown(); release.await() }
        runBlocking {
            val scan = launch(Dispatchers.IO) { index.refresh() }
            reached.await()
            path("a").delete()
            val update = launch(Dispatchers.IO) { index.update(listOf(path("a"))) }
            val inTime = withTimeoutOrNull(5_000) { update.join() } != null
            val during = paths()
            release.countDown()
            scan.join()
            assertEquals(true, inTime)
            assertEquals(listOf("b"), during)
        }
        assertEquals(listOf("b"), paths())
    }
}
