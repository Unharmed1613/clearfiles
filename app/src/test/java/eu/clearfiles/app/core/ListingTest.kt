package eu.clearfiles.app.core

import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ListingTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var root: File
    private lateinit var volume: Volume

    @Before fun setUp() {
        root = temp.newFolder("root")
        volume = Volume(root, ".clearfiles-trash")
    }

    private fun names(listing: Listing) = (listing as Listing.Loaded).entries.map { it.file.name }.toSet()

    @Test fun missingFolder() = assertEquals(Listing.Missing, list(File(root, "x"), volume, false))

    @Test fun fileInsteadOfFolder() {
        val file = File(root, "x").apply { writeText("x") }
        assertEquals(Listing.Unreadable, list(file, volume, false))
    }

    @Test fun emptyFolder() = assertEquals(Listing.Loaded(emptyList()), list(root, volume, false))

    @Test fun lockedFolders() {
        File(root, "Android/data").mkdirs()
        File(root, "Android/media").mkdirs()
        assertEquals(Listing.Locked, list(File(root, "Android/data"), volume, false))
        // Android may even deny that a locked folder exists.
        assertEquals(Listing.Locked, list(File(root, "Android/obb/x"), volume, false))
        val entries = (list(File(root, "Android"), volume, false) as Listing.Loaded).entries.associateBy { it.file.name }
        assertTrue(entries.getValue("data").isLocked)
        assertFalse(entries.getValue("media").isLocked)
    }

    @Test fun hiddenFilesOnlyOnRequestAndTheOwnTrashNever() {
        File(root, ".clearfiles-trash").mkdir()
        File(root, ".x").writeText("")
        File(root, "y").writeText("abc")
        assertEquals(setOf("y"), names(list(root, volume, false)))
        assertEquals(setOf(".x", "y"), names(list(root, volume, true)))
    }

    @Test fun entriesCarrySizeAndDate() {
        File(root, "y").apply { writeText("abc"); setLastModified(1_000_000) }
        val entry = (list(root, volume, false) as Listing.Loaded).entries.single()
        assertEquals(3, entry.size)
        assertEquals(1_000_000, entry.modified)
        assertFalse(entry.isDirectory)
    }

    @Test fun contentsAreCountedWithSubfolders() {
        File(root, "a/b").mkdirs()
        File(root, "a/b/x").writeText("123")
        File(root, "y").writeText("4")
        assertEquals(Contents(files = 2, folders = 2, bytes = 4), countContents(listOf(File(root, "a"), File(root, "y"))) { true })
        assertEquals(Contents(0, 0, 0), countContents(listOf(root)) { false })
    }

    private fun entry(name: String, size: Long = 0, modified: Long = 0, dir: Boolean = false) =
        Entry(File("/x/$name"), dir, size, modified, false)

    private fun sorted(key: SortKey, descending: Boolean, vararg entries: Entry) =
        sortEntries(entries.toList(), key, descending, Locale.GERMAN).map { it.file.name }

    @Test fun namesSortNaturallyAndByLocale() {
        val entries = arrayOf(entry("Bild 10"), entry("bild 2"), entry("Äpfel"))
        assertEquals(listOf("Äpfel", "bild 2", "Bild 10"), sorted(SortKey.NAME, false, *entries))
        assertEquals(listOf("Bild 10", "bild 2", "Äpfel"), sorted(SortKey.NAME, true, *entries))
    }

    @Test fun hugeNumbersInNamesDoNotOverflow() = assertEquals(
        listOf("a2", "a99999999999999999999998", "a99999999999999999999999"),
        sorted(SortKey.NAME, false, entry("a99999999999999999999999"), entry("a2"), entry("a99999999999999999999998")),
    )

    @Test fun foldersComeFirstForEveryKey() {
        for (key in SortKey.entries) for (descending in listOf(false, true)) {
            val result = sorted(key, descending, entry("a.txt", 5, 5), entry("z", 1, 1, dir = true), entry("c.txt", 0, 0))
            assertEquals("$key $descending", "z", result.first())
        }
    }

    @Test fun equalValuesFallBackToTheNameInAscendingOrder() {
        for (key in listOf(SortKey.DATE, SortKey.SIZE)) for (descending in listOf(false, true))
            assertEquals(listOf("a", "b"), sorted(key, descending, entry("b"), entry("a")))
    }

    @Test fun dateSizeAndType() {
        assertEquals(listOf("b", "a"), sorted(SortKey.DATE, false, entry("a", modified = 2), entry("b", modified = 1)))
        assertEquals(listOf("a", "b"), sorted(SortKey.SIZE, true, entry("a", size = 2), entry("b", size = 1)))
        assertEquals(listOf("z.JPG", "b.txt", "c.txt"), sorted(SortKey.TYPE, false, entry("c.txt"), entry("b.txt"), entry("z.JPG")))
    }

    @Test fun folderOnAnUnknownVolumeIsMissing() = assertEquals(Listing.Missing, list(root, null, showHidden = false))
}
