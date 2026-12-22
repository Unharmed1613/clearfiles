package eu.clearfiles.app.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    private val now = 1_800_000_000_000
    private val day = 86_400_000L

    private fun indexed(
        name: String, kind: FileKind = FileKind.OTHER, size: Long = 0, modified: Long = now, isHidden: Boolean = false,
    ) = IndexedFile(Entry(File("/r/$name"), kind == FileKind.FOLDER, size, modified, false), kind, isHidden, searchName(name))

    private fun found(query: Query, vararg files: IndexedFile, showHidden: Boolean = false) =
        search(files.toList(), query, showHidden, now).map { it.file.name }

    @Test fun searchNameIgnoresCaseAndAccents() {
        assertEquals("apfel", searchName("Äpfel"))
        assertEquals("apfel", searchName("A\u0308pfel"))
        assertEquals("istanbul", searchName("İstanbul"))
        assertEquals(searchName("ısparta"), searchName("ISPARTA"))
    }

    @Test fun allWordsMustOccurInAnyOrder() {
        val photo = indexed("Urlaub-Foto.jpg")
        assertEquals(listOf("Urlaub-Foto.jpg"), found(Query("foto urlaub"), photo))
        assertEquals(listOf("Urlaub-Foto.jpg"), found(Query("foto  urlaub "), photo))
        assertEquals(emptyList<String>(), found(Query("foto berg"), photo))
    }

    @Test fun textIsNoPattern() {
        assertEquals(listOf("100%.txt"), found(Query("100%"), indexed("100%.txt"), indexed("1000.txt")))
        assertEquals(listOf("a.b"), found(Query("a.b"), indexed("a.b"), indexed("axb")))
    }

    @Test fun emptyQueryFindsNothing() {
        assertTrue(Query("  ").isEmpty)
        assertFalse(Query(kind = FileKind.IMAGE).isEmpty)
        assertEquals(emptyList<String>(), found(Query(), indexed("a")))
        assertEquals("only an accent", emptyList<String>(), found(Query("\u0308"), indexed("a")))
    }

    @Test fun foldersOnlyWithoutFilter() {
        val folder = indexed("a", FileKind.FOLDER)
        val file = indexed("a.txt")
        assertEquals(listOf("a", "a.txt"), found(Query("a"), folder, file))
        assertEquals(listOf("a.txt"), found(Query("a", age = AgeFilter.WEEK), folder, file))
    }

    @Test fun sizeFilterIncludesItsLimit() =
        assertEquals(listOf("b"), found(Query(size = SizeFilter.MB_10), indexed("a", size = 9_999_999), indexed("b", size = 10_000_000)))

    @Test fun ageFilterIncludesItsLimitButNotTheFuture() = assertEquals(
        listOf("limit"),
        found(
            Query(age = AgeFilter.WEEK), indexed("limit", modified = now - 7 * day), indexed("old", modified = now - 7 * day - 1),
            indexed("future", modified = now + day + 1),
        ),
    )

    @Test fun hiddenFilesOnlyOnRequest() {
        val hidden = indexed("a", isHidden = true)
        assertEquals(emptyList<String>(), found(Query("a"), hidden))
        assertEquals(listOf("a"), found(Query("a"), hidden, showHidden = true))
    }

    @Test fun allFiltersMustMatch() {
        val query = Query("a", FileKind.IMAGE, SizeFilter.MB_10, AgeFilter.WEEK)
        assertEquals(
            listOf("a1"),
            found(
                query, indexed("a1", FileKind.IMAGE, 20_000_000), indexed("a2", FileKind.VIDEO, 20_000_000), indexed("a3", FileKind.IMAGE, 1),
                indexed("a4", FileKind.IMAGE, 20_000_000, now - 8 * day), indexed("b", FileKind.IMAGE, 20_000_000),
            ),
        )
    }

    @Test fun recentShowsTheNewestFiles() {
        val files = (0..200).map { indexed("$it", modified = now - it) }.shuffled()
        assertEquals((0 until 200).map { "$it" }, recent(files, false, now).map { it.file.name })
    }

    @Test fun recentSkipsFoldersAndHiddenFiles() {
        val files = listOf(indexed("folder", FileKind.FOLDER), indexed("hidden", isHidden = true), indexed("a"))
        assertEquals(listOf("a"), recent(files, false, now).map { it.file.name })
        assertEquals(setOf("a", "hidden"), recent(files, true, now).map { it.file.name }.toSet())
    }

    @Test fun recentSkipsFarFuture() = assertEquals(
        listOf("soon"),
        recent(listOf(indexed("far", modified = now + day + 1), indexed("soon", modified = now + 3_600_000)), false, now).map { it.file.name },
    )

    @Test fun withoutNestedDropsWhatIsInAnotherFolder() {
        fun files(vararg paths: String) = paths.map(::File)
        assertEquals(files("/a", "/ab.txt"), withoutNested(files("/a", "/a/b.txt", "/ab.txt")))
        assertEquals(files("/A"), withoutNested(files("/a/b.txt", "/A")))
        assertEquals(files("/z", "/c/d", "/b"), withoutNested(files("/z", "/c/d", "/b", "/z/x/y")))
    }
}
