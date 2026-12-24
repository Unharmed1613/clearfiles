package eu.clearfiles.app.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FavoritesTest {
    private val root = File("/storage/root")
    private val volume = Volume(root, ".clearfiles-trash")
    private val cardRoot = File("/storage/1234-ABCD")
    private val card = Volume(cardRoot, ".clearfiles-trash", id = "1234-ABCD")

    private fun moved(from: String, to: String) = Moved(File(root, from), File(root, to))
    private fun follow(favorites: Set<String>, vararg moved: Moved) = followMoves(favorites, moved.toList(), listOf(volume, card))

    @Test fun pathIsRelativeToTheRoot() = assertEquals("Größe/x", favoritePath(volume, File(root, "Größe/x")))

    @Test fun someFoldersCannotBeFavorites() {
        assertNull(favoritePath(volume, root))
        assertNull(favoritePath(volume, File(root, "Android/data/x")))
        assertNull(favoritePath(volume, File("/storage/other")))
        assertNull(favoritePath(volume, File("/storage/root2/x")))
    }

    @Test fun favoritesInAMovedFolderFollow() =
        assertEquals(setOf("c/a", "c/a/b", "ab"), follow(setOf("a", "a/b", "ab"), moved("a", "c/a")))

    @Test fun changeOfCaseFollows() = assertEquals(setOf("Foto"), follow(setOf("foto"), moved("foto", "Foto")))

    @Test fun caseOfThePathDoesNotMatter() = assertEquals(setOf("c/b"), follow(setOf("A/b"), moved("a", "c")))

    @Test fun movesInARowAreAllApplied() = assertEquals(setOf("c/x"), follow(setOf("a/x"), moved("a", "b"), moved("b", "c")))

    @Test fun otherMovesChangeNothing() = assertEquals(setOf("a", "b/c"), follow(setOf("a", "b/c"), moved("x", "y"), moved("b/c.txt", "z")))

    @Test fun filesFollowMovedFolders() = assertEquals(
        listOf(File(root, "c/a/x"), File(root, "ab")),
        followMoves(listOf(File(root, "a/x"), File(root, "ab")), listOf(moved("a", "c/a"))),
    )

    @Test fun pathOnACardStartsWithItsId() {
        assertEquals("//1234-ABCD/a/b", favoritePath(card, File(cardRoot, "a/b")))
        assertNull(favoritePath(card, cardRoot))
        assertNull(favoritePath(card.copy(id = null), File(cardRoot, "a")))
    }

    @Test fun pathLeadsBackToTheFolder() {
        assertEquals(File(root, "a/b"), favoriteDir("a/b", listOf(volume)))
        assertNull(favoriteDir("//1234-ABCD/a", listOf(volume)))
        assertEquals(File(cardRoot, "a"), favoriteDir("//1234-ABCD/a", listOf(volume, card)))
    }

    @Test fun favoritesFollowToAnotherVolumeAndBack() {
        val there = follow(setOf("a", "a/b"), Moved(File(root, "a"), File(cardRoot, "a")))
        assertEquals(setOf("//1234-ABCD/a", "//1234-ABCD/a/b"), there)
        assertEquals(setOf("a", "a/b"), follow(there, Moved(File(cardRoot, "a"), File(root, "a"))))
    }

    @Test fun favoritesOnVolumesThatAreNotAttachedStay() = assertEquals(
        setOf("//1234-ABCD/a"),
        followMoves(setOf("//1234-ABCD/a"), listOf(Moved(File(cardRoot, "a"), File(root, "b")), moved("a", "c")), listOf(volume)),
    )
}
