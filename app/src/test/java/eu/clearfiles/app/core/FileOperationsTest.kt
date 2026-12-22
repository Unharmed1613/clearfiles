package eu.clearfiles.app.core

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileOperationsTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var root: File
    private lateinit var volume: Volume
    private lateinit var trash: Trash
    private lateinit var operations: FileOperations
    private var space = Long.MAX_VALUE
    private val asked = mutableListOf<Conflict>()
    private val never = ConflictResolver { error("Must not ask: $it") }

    @Before fun setUp() {
        root = temp.newFolder("root")
        volume = Volume(root, ".clearfiles-trash")
        trash = Trash(volume)
        operations = FileOperations(volume, trash) { space }
    }

    private fun path(path: String) = File(root, path)
    private fun dir(path: String) = path(path).apply { mkdirs() }
    private fun file(path: String, text: String = path) = path(path).apply { parentFile!!.mkdirs(); writeText(text) }

    private fun always(choice: Choice, forAll: Boolean = false) = ConflictResolver { asked += it; Decision(choice, forAll) }

    /** Everything on the volume except the trash: relative path to content, null for folders. */
    private fun tree(): Map<String, String?> = root.walk().onEnter { it != volume.trashDir }.filter { it != root && it != volume.trashDir }
        .associate { it.relativeTo(root).invariantSeparatorsPath to if (it.isFile) it.readText() else null }.toSortedMap()

    private fun copy(
        vararg sources: File, to: File, resolver: ConflictResolver = never,
        isCancelled: () -> Boolean = { false }, onProgress: (Progress) -> Unit = {},
    ) = runBlocking { operations.copy(sources.toList(), to, resolver, isCancelled, onProgress) }

    private fun move(vararg sources: File, to: File, resolver: ConflictResolver = never) =
        runBlocking { operations.move(sources.toList(), to, resolver) }

    private fun Report.reasons() = failures.map { it.reason }
    private fun assertDone(count: Int, report: Report) {
        assertEquals(emptyList<Failure>(), report.failures)
        assertEquals(count, report.done)
    }
    private fun assertTempEmpty() = assertEquals(emptyList<File>(), File(volume.trashDir, "tmp").listFiles().orEmpty().toList())

    // Copy

    @Test fun copyKeepsContentDateAndNestedFolders() {
        file("src/a.txt", "a").setLastModified(1_600_000_000_000)
        file("src/sub/b.txt", "b")
        dir("src/empty")
        val progress = mutableListOf<Progress>()
        assertDone(1, copy(path("src"), to = dir("to"), onProgress = { progress += it }))
        assertEquals("a", path("to/src/a.txt").readText())
        assertEquals("b", path("to/src/sub/b.txt").readText())
        assertTrue(path("to/src/empty").isDirectory)
        assertEquals(1_600_000_000_000, path("to/src/a.txt").lastModified())
        assertEquals(2, progress.last().bytesDone)
        assertEquals(2, progress.last().bytesTotal)
        assertTrue(path("src/a.txt").exists())
        assertTempEmpty()
    }

    @Test fun copyIntoSameFolderKeepsBothWithoutAsking() {
        file("a.txt", "x")
        val report = copy(path("a.txt"), to = root)
        assertDone(1, report)
        assertEquals(mapOf("a.txt" to "x", "a (1).txt" to "x"), tree())
        assertEquals(emptyList<UndoStep>(), report.undo)
        assertEquals(listOf(path("a (1).txt")), report.changed)
    }

    @Test fun copyFolderIntoItselfFails() {
        file("a/b/c.txt")
        val before = tree()
        assertEquals(listOf(FailReason.INTO_ITSELF), copy(path("a"), to = path("a/b")).reasons())
        assertEquals(listOf(FailReason.INTO_ITSELF), copy(path("a"), to = path("a")).reasons())
        assertEquals(before, tree())
    }

    @Test fun cancelledCopyLeavesNoPartialFile() {
        path("big").writeBytes(ByteArray(2_000_000))
        dir("to")
        var chunks = 0
        val report = copy(path("big"), to = path("to"), isCancelled = { chunks >= 2 }, onProgress = { if (it.bytesDone > 0) chunks++ })
        assertTrue(report.cancelled)
        assertEquals(0, report.done)
        assertEquals(emptyList<File>(), path("to").listFiles()!!.toList())
        assertEquals(2_000_000, path("big").length())
        assertTempEmpty()
    }

    @Test fun cancelledReplaceLeavesTheTargetUntouched() {
        file("a.txt", "new")
        file("to/a.txt", "old")
        var decided = false
        val report = copy(path("a.txt"), to = path("to"), resolver = { decided = true; Decision(Choice.REPLACE) }, isCancelled = { decided })
        assertTrue(report.cancelled)
        assertEquals("old", path("to/a.txt").readText())
        assertEquals(emptyList<TrashedItem>(), trash.items())
        assertTempEmpty()
    }

    @Test fun copyWithoutSpaceFailsBeforeWriting() {
        file("a.txt", "12345")
        file("b.txt", "12345")
        space = 9
        var written = false
        val report = copy(path("a.txt"), path("b.txt"), to = dir("to"), onProgress = { if (it.bytesDone > 0) written = true })
        assertEquals(listOf(FailReason.NO_SPACE, FailReason.NO_SPACE), report.reasons())
        assertFalse(written)
        assertEquals(emptyList<File>(), path("to").listFiles()!!.toList())
    }

    @Test fun ioErrorWithNoSpaceLeftReportsNoSpace() {
        file("src/a.txt")
        file("src/b.txt")
        // The first progress makes the rest of the folder unreadable and the storage full.
        val report = copy(path("src"), to = dir("to"), onProgress = {
            if (it.bytesDone > 0) { space = 0; path("src/a.txt").delete(); path("src/b.txt").delete() }
        })
        assertEquals(listOf(FailReason.NO_SPACE), report.reasons())
        assertEquals(emptyList<File>(), path("to").listFiles()!!.toList())
        assertTempEmpty()
    }

    @Test fun copyIntoLockedOrMissingFolderFails() {
        file("a.txt")
        assertEquals(listOf(FailReason.PROTECTED), copy(path("a.txt"), to = dir("Android/data")).reasons())
        assertEquals(listOf(FailReason.PROTECTED), copy(path("a.txt"), to = dir(".clearfiles-trash-debug")).reasons())
        assertEquals(listOf(FailReason.MISSING), copy(path("a.txt"), to = path("nowhere")).reasons())
        assertFalse(path("nowhere").exists())
    }

    // Conflicts

    private fun transfer(copy: Boolean, vararg sources: File, to: File, resolver: ConflictResolver) =
        if (copy) copy(*sources, to = to, resolver = resolver) else move(*sources, to = to, resolver = resolver)

    @Test fun keepBothReplaceSkip() {
        for (copy in listOf(true, false)) for (choice in listOf(Choice.KEEP_BOTH, Choice.REPLACE, Choice.SKIP)) {
            val message = "copy=$copy $choice"
            trash.empty()
            root.listFiles()!!.filter { it != volume.trashDir }.forEach { it.deleteRecursively() }
            file("a.txt", "new")
            file("to/a.txt", "old")
            val report = transfer(copy, path("a.txt"), to = path("to"), resolver = always(choice))
            assertEquals(message, emptyList<Failure>(), report.failures)
            assertEquals(message, if (choice == Choice.SKIP) 0 else 1, report.done)
            assertEquals(message, if (choice == Choice.SKIP) 1 else 0, report.skipped)
            assertEquals(message, copy || choice == Choice.SKIP, path("a.txt").exists())
            assertEquals(message, if (choice == Choice.REPLACE) "new" else "old", path("to/a.txt").readText())
            if (choice == Choice.KEEP_BOTH) assertEquals(message, "new", path("to/a (1).txt").readText())
            assertEquals(message, if (choice == Choice.REPLACE) listOf("old") else emptyList(), trash.items().map { it.content.readText() })
        }
    }

    @Test fun replaceFolderDoesNotMerge() {
        for (copy in listOf(true, false)) {
            trash.empty()
            file("dir/new.txt")
            file("to/dir/old.txt")
            path("to/dir/new.txt").delete()
            assertDone(1, transfer(copy, path("dir"), to = path("to"), resolver = always(Choice.REPLACE)))
            assertEquals(listOf("new.txt"), path("to/dir").list()!!.toList())
            assertTrue(File(trash.items().single().content, "old.txt").exists())
        }
    }

    @Test fun forAllAsksOnlyOnce() {
        val sources = listOf("a", "b", "c").map { file("to/$it", "old"); file(it, "new") }.toTypedArray()
        assertDone(3, move(*sources, to = path("to"), resolver = always(Choice.REPLACE, forAll = true)))
        assertEquals(listOf(Conflict(sources[0], path("to/a"), 2)), asked)
        assertEquals("new", path("to/c").readText())
    }

    @Test fun withoutForAllEveryConflictIsAsked() {
        val sources = listOf("a", "b").map { file("to/$it", "old"); file(it, "new") }.toTypedArray()
        assertDone(2, copy(*sources, to = path("to"), resolver = always(Choice.KEEP_BOTH)))
        assertEquals(listOf(1, 0), asked.map { it.remaining })
    }

    @Test fun cancelKeepsWhatIsDone() {
        file("a", "new")
        file("b", "new")
        file("to/b", "old")
        val report = move(path("a"), path("b"), to = path("to"), resolver = always(Choice.CANCEL))
        assertTrue(report.cancelled)
        assertEquals(1, report.done)
        assertEquals(mapOf("b" to "new", "to" to null, "to/a" to "new", "to/b" to "old"), tree())
        assertDone(1, operations.undo(report.undo))
        assertEquals("new", path("a").readText())
    }

    @Test fun replaceOfFolderContainingTheSourceFails() {
        file("P/Q/P/x.txt")
        val before = tree()
        for (copy in listOf(true, false)) {
            val report = transfer(copy, path("P/Q/P"), to = root, resolver = always(Choice.REPLACE))
            assertEquals(listOf(FailReason.INTO_ITSELF), report.reasons())
            assertEquals(before, tree())
        }
        assertEquals(emptyList<TrashedItem>(), trash.items())
    }

    @Test fun replaceOfProtectedFolderFails() {
        file("Android/media/x")
        file("Download/Android/y")
        val before = tree()
        assertEquals(listOf(FailReason.PROTECTED), move(path("Download/Android"), to = root, resolver = always(Choice.REPLACE)).reasons())
        assertEquals(before, tree())
    }

    @Test fun conflictIgnoresCase() {
        file("A.txt", "new")
        file("to/a.txt", "old")
        assertDone(1, move(path("A.txt"), to = path("to"), resolver = always(Choice.REPLACE)))
        assertEquals("a.txt", asked.single().target.name)
        assertEquals(listOf("A.txt"), path("to").list()!!.toList())
        assertEquals("to/a.txt", trash.items().single().originalPath)
    }

    // Move, rename, delete, create

    @Test fun moveRecordsUndoAndChangedPaths() {
        file("a", "x")
        val report = move(path("a"), to = dir("to"))
        assertDone(1, report)
        assertEquals(mapOf("to" to null, "to/a" to "x"), tree())
        assertEquals(listOf(UndoStep.MoveBack(path("to/a"), path("a"))), report.undo)
        assertEquals(listOf(path("a"), path("to/a")), report.changed)
    }

    @Test fun moveIntoSameFolderDoesNothing() {
        file("a", "x")
        val report = move(path("a"), to = root)
        assertEquals(Report(done = 0, skipped = 1), report)
        assertEquals(mapOf("a" to "x"), tree())
    }

    @Test fun moveFolderIntoItselfFails() {
        file("a/b/c.txt")
        val before = tree()
        assertEquals(listOf(FailReason.INTO_ITSELF), move(path("a"), to = path("a/b")).reasons())
        assertEquals(before, tree())
    }

    @Test fun missingSourceFailsAndOthersContinue() {
        file("b", "x")
        for (report in listOf(copy(path("a"), path("b"), to = dir("to1")), move(path("a"), path("b"), to = dir("to2")))) {
            assertEquals(listOf(Failure(path("a"), FailReason.MISSING)), report.failures)
            assertEquals(1, report.done)
        }
        assertEquals("x", path("to2/b").readText())
        assertEquals(listOf(FailReason.MISSING), operations.delete(listOf(path("a"), path("to1/b"))).reasons())
        assertEquals(1, trash.items().size)
        assertEquals(listOf(FailReason.MISSING), operations.rename(path("a"), "c").reasons())
    }

    @Test fun protectedFoldersCannotBeMovedRenamedOrDeleted() {
        file("Android/data/x")
        dir(".clearfiles-trash-debug")
        dir("to")
        val before = tree()
        for (file in listOf(root, path("Android"), path("Android/data"), path("Android/data/x"), path(".clearfiles-trash-debug"))) {
            val expected = listOf(FailReason.PROTECTED)
            assertEquals(expected, move(file, to = path("to")).reasons())
            assertEquals(expected, operations.rename(file, "new").reasons())
            assertEquals(expected, operations.delete(listOf(file)).reasons())
        }
        assertEquals(before, tree())
    }

    @Test fun nothingCanTakeTheNameOfATrashFolder() {
        file("backup/.clearfiles-trash/x")
        file("a")
        val before = tree()
        root.resolve(".clearfiles-trash").deleteRecursively()
        assertEquals(listOf(FailReason.PROTECTED), move(path("backup/.clearfiles-trash"), to = root).reasons())
        assertEquals(listOf(FailReason.PROTECTED), copy(path("backup/.clearfiles-trash"), to = root).reasons())
        assertEquals(listOf(FailReason.PROTECTED), operations.rename(path("a"), ".clearfiles-trash-debug").reasons())
        assertEquals(listOf(FailReason.PROTECTED), operations.createFolder(root, ".clearfiles-trash").reasons())
        assertEquals(before, tree())
    }

    @Test fun deleteWithFullStorageReportsNoSpace() {
        file("a")
        volume.trashDir.writeText("in the way")
        space = 0
        assertEquals(listOf(FailReason.NO_SPACE), operations.delete(listOf(path("a"))).reasons())
        assertTrue(path("a").exists())
    }

    @Test fun renameChangingOnlyCaseWorks() {
        file("foto.jpg", "x")
        val report = operations.rename(path("foto.jpg"), "Foto.jpg")
        assertDone(1, report)
        assertEquals(mapOf("Foto.jpg" to "x"), tree())
        assertDone(1, operations.undo(report.undo))
        assertEquals(mapOf("foto.jpg" to "x"), tree())
    }

    @Test fun renameToExistingNameFails() {
        file("a", "1")
        file("b", "2")
        assertEquals(listOf(FailReason.EXISTS), operations.rename(path("a"), "b").reasons())
        assertEquals(listOf(FailReason.EXISTS), operations.rename(path("a"), "B").reasons())
        assertEquals(mapOf("a" to "1", "b" to "2"), tree())
    }

    @Test fun renameToSameOrInvalidNameChangesNothing() {
        file("a", "1")
        assertEquals(Report(done = 0, skipped = 1), operations.rename(path("a"), "a"))
        assertEquals(listOf(FailReason.IO), operations.rename(path("a"), "../b").reasons())
        assertEquals(mapOf("a" to "1"), tree())
    }

    @Test fun createFolder() {
        assertDone(1, operations.createFolder(root, "new"))
        assertTrue(path("new").isDirectory)
        assertEquals(listOf(FailReason.EXISTS), operations.createFolder(root, "NEW").reasons())
        assertEquals(listOf(FailReason.PROTECTED), operations.createFolder(dir("Android/data"), "x").reasons())
        assertEquals(listOf(FailReason.MISSING), operations.createFolder(path("nowhere"), "x").reasons())
        assertEquals(listOf(FailReason.IO), operations.createFolder(root, "a/b").reasons())
    }

    // Undo and restore

    @Test fun undoMoveWithReplaceBringsBothBack() {
        file("a", "new")
        file("to/a", "old")
        val before = tree()
        val report = move(path("a"), to = path("to"), resolver = always(Choice.REPLACE))
        assertTrue(operations.undo(report.undo).failures.isEmpty())
        assertEquals(before, tree())
        assertEquals(emptyList<TrashedItem>(), trash.items())
    }

    @Test fun undoRename() {
        file("a", "x")
        operations.undo(operations.rename(path("a"), "b").undo)
        assertEquals(mapOf("a" to "x"), tree())
    }

    @Test fun undoDelete() {
        file("dir/a", "x")
        file("b", "y")
        val before = tree()
        val report = operations.delete(listOf(path("dir"), path("b")))
        assertDone(2, report)
        assertEquals(emptyMap<String, String?>(), tree())
        assertDone(2, operations.undo(report.undo))
        assertEquals(before, tree())
        assertEquals(emptyList<TrashedItem>(), trash.items())
    }

    @Test fun undoWhenOriginalPlaceIsTakenUsesFreeName() {
        file("a.txt", "1")
        val deleted = operations.delete(listOf(path("a.txt")))
        file("a.txt", "2")
        assertDone(1, operations.undo(deleted.undo))
        file("b.txt", "1")
        val renamed = operations.rename(path("b.txt"), "c.txt")
        file("b.txt", "2")
        assertDone(1, operations.undo(renamed.undo))
        assertEquals(mapOf("a (1).txt" to "1", "a.txt" to "2", "b (1).txt" to "1", "b.txt" to "2"), tree())
    }

    @Test fun undoOfVanishedFileReportsMissing() {
        file("a")
        val report = move(path("a"), to = dir("to"))
        path("to/a").delete()
        assertEquals(listOf(FailReason.MISSING), operations.undo(report.undo).reasons())
    }

    private fun restore(vararg items: TrashedItem, resolver: ConflictResolver = never) = runBlocking { operations.restore(items.toList(), resolver) }

    @Test fun restoreRecreatesMissingFolder() {
        file("x/y/a", "1")
        operations.delete(listOf(path("x/y/a")))
        path("x").deleteRecursively()
        assertDone(1, restore(trash.items().single()))
        assertEquals("1", path("x/y/a").readText())
        assertEquals(emptyList<TrashedItem>(), trash.items())
    }

    @Test fun restoreAsksOnConflict() {
        file("a", "old")
        operations.delete(listOf(path("a")))
        file("a", "new")
        val item = trash.items().single()
        assertEquals(1, restore(item, resolver = always(Choice.SKIP)).skipped)
        assertEquals(listOf(item), trash.items())
        assertDone(1, restore(item, resolver = always(Choice.REPLACE)))
        assertEquals("old", path("a").readText())
        assertEquals("new", trash.items().single().content.readText())
        assertEquals(2, asked.size)
    }

    @Test fun restoreWhereAFileTookThePlaceOfTheFolderFails() {
        file("x/a", "1")
        operations.delete(listOf(path("x/a")))
        path("x").delete()
        file("x", "file")
        assertEquals(listOf(FailReason.IO), restore(trash.items().single()).reasons())
        assertEquals(1, trash.items().size)
        assertEquals("file", path("x").readText())
    }

    // What moved where

    @Test fun moveReportsMoved() {
        file("a.txt")
        assertEquals(listOf(Moved(path("a.txt"), path("to/a.txt"))), move(path("a.txt"), to = dir("to")).moved)
    }

    @Test fun renameReportsMoved() {
        dir("a")
        assertEquals(listOf(Moved(path("a"), path("b"))), operations.rename(path("a"), "b").moved)
    }

    @Test fun undoOfMoveReportsMovedBack() {
        file("a.txt")
        val report = move(path("a.txt"), to = dir("to"))
        file("a.txt", "new")
        assertEquals(listOf(Moved(path("to/a.txt"), path("a (1).txt"))), operations.undo(report.undo).moved)
    }

    @Test fun copyAndDeleteReportNothingMoved() {
        file("a.txt")
        assertEquals(emptyList<Moved>(), copy(path("a.txt"), to = dir("to")).moved)
        val deleted = operations.delete(listOf(path("a.txt")))
        assertEquals(emptyList<Moved>(), deleted.moved)
        assertEquals(emptyList<Moved>(), operations.undo(deleted.undo).moved)
    }

    // Sources from several folders, as search results give them

    @Test fun replaceForAllKeepsFilesOfTheSameSelection() {
        for (copy in listOf(true, false)) {
            file("a/x.jpg", "a")
            file("b/x.jpg", "b")
            path("c").deleteRecursively()
            file("c/x.jpg", "old")
            val report = transfer(copy, path("a/x.jpg"), path("b/x.jpg"), to = path("c"), resolver = always(Choice.REPLACE, forAll = true))
            assertDone(2, report)
            assertEquals("a", path("c/x.jpg").readText())
            assertEquals("b", path("c/x (1).jpg").readText())
        }
    }

    @Test fun replaceOfFolderWithASourceStillToComeFails() {
        file("a/docs/new.txt")
        file("c/docs/x.txt", "x")
        val report = move(path("a/docs"), path("c/docs/x.txt"), to = path("c"), resolver = always(Choice.REPLACE))
        assertEquals(listOf(FailReason.INTO_ITSELF), report.reasons())
        assertEquals("x", path("c/x.txt").readText())
        assertTrue(path("a/docs/new.txt").exists())
    }
}
