package eu.clearfiles.app

import eu.clearfiles.app.Screen.Category
import eu.clearfiles.app.Screen.Folder
import eu.clearfiles.app.Screen.Home
import eu.clearfiles.app.Screen.Recent
import eu.clearfiles.app.Screen.Search
import eu.clearfiles.app.Screen.Trash
import eu.clearfiles.app.core.AgeFilter
import eu.clearfiles.app.core.FileKind
import eu.clearfiles.app.core.Query
import eu.clearfiles.app.core.SizeFilter
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackStackTest {
    private val root = File("/r")
    private val a = File("/r/a")
    private val b = File("/r/a/b")

    private fun stack(vararg screens: Screen) = BackStack(screens.toList())

    /** Every stop on the way out of the app. */
    private fun wayBack(start: BackStack) = generateSequence(start) { it.back { root } }.drop(1).toList()

    @Test fun backGoesUpToWhereTheUserCameIn() =
        assertEquals(listOf(stack(Search(), Folder(a)), stack(Search())), wayBack(stack(Search(), Folder(b, entry = a))))

    @Test fun backAboveTheEntryLeavesTheFolder() =
        assertEquals(listOf(stack(Search())), wayBack(stack(Search(), Folder(root, entry = a))))

    @Test fun backInTheLastFolderGoesUpToTheRoot() =
        assertEquals(listOf(stack(Folder(root))), wayBack(stack(Folder(a, entry = root))))

    @Test fun backFromTrash() = assertEquals(stack(Folder(a)), stack(Folder(a), Trash).back { root })

    @Test fun openFolderInAFolderKeepsTheEntry() =
        assertEquals(stack(Home, Folder(b, entry = a)), stack(Home, Folder(a, reveal = File(a, "x"))).openFolder(b))

    @Test fun openFolderElsewhereAddsIt() = assertEquals(stack(Search(), Folder(a)), stack(Search()).openFolder(a))

    @Test fun choosingATargetLeavesResultsBehind() {
        assertEquals(stack(Home), stack(Home, Search(Query("x"))).forTransfer(Home))
        assertEquals(stack(Home, Folder(b, entry = a)), stack(Home, Category(FileKind.IMAGE), Folder(b, entry = a)).forTransfer(Home))
        assertEquals(stack(Home, Folder(a)), stack(Folder(root), Search(), Folder(a)).forTransfer(Home))
    }

    @Test fun decodeRestoresEveryScreen() {
        val full = stack(
            Home, Folder(File("/r/Größe, a|b"), entry = root), Folder(a, reveal = File("/r/a/line\nbreak.txt")), Search(),
            Search(Query("Größe, a|b", FileKind.IMAGE, SizeFilter.GB_1, AgeFilter.YEAR)), Category(FileKind.APK), Recent, Trash,
        )
        assertEquals(full, BackStack.decode(full.encode()))
    }

    @Test fun separatorInTheTextIsDropped() =
        assertEquals(stack(Search(Query("ab"))), BackStack.decode(stack(Search(Query("a\u0000b"))).encode()))

    @Test fun decodeRejectsWhatItDoesNotKnow() {
        assertNull(BackStack.decode(listOf("nonsense")))
        assertNull(BackStack.decode(emptyList()))
        assertNull(BackStack.decode(listOf("Category\u0000NO_KIND")))
        assertNull(BackStack.decode(listOf("Folder\u0000/r")))
    }

    @Test fun foldersOnARemovedVolumeAreDropped() {
        val card = File("/s/A")
        assertEquals(stack(Home), stack(Home, Folder(File("/s/A/x/y"), entry = card)).without(card))
        assertEquals(stack(Home, Search()), stack(Home, Folder(File("/s/A/x")), Search()).without(card))
        assertEquals(stack(Home), stack(Folder(File("/s/A/x"))).without(card))
        assertEquals(stack(Home, Folder(a)), stack(Home, Folder(a)).without(card))
    }

    @Test fun folderOnAnUnknownVolumeIsSimplyLeft() =
        assertEquals(stack(Home), stack(Home, Folder(File("/s/A/x"), entry = File("/s/A"))).back { null })
}
