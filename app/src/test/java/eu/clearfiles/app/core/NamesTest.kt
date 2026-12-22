package eu.clearfiles.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {
    @Test fun emptyNameIsRejected() = assertEquals(NameProblem.EMPTY, checkName(""))

    @Test fun dotNamesAreReserved() {
        assertEquals(NameProblem.RESERVED, checkName("."))
        assertEquals(NameProblem.RESERVED, checkName(".."))
    }

    @Test fun forbiddenCharactersAreRejected() {
        for (c in "\"*/:<>?\\|\u0000\u001f\u007f") assertEquals("$c", NameProblem.INVALID_CHARACTER, checkName("a${c}b"))
    }

    @Test fun lengthIsCountedInUtf8Bytes() {
        assertEquals(NameProblem.TOO_LONG, checkName("ä".repeat(128)))
        assertNull(checkName("ä".repeat(127) + "a"))
    }

    @Test fun ordinaryNamesAreFine() {
        assertNull(checkName(".nomedia"))
        assertNull(checkName("Größe 1.txt"))
    }

    @Test fun freeNameCountsUpBeforeTheExtension() {
        assertEquals("a.txt", freeName("a.txt", false) { false })
        assertEquals("foto (1).jpg", freeName("foto.jpg", false) { it == "foto.jpg" })
        assertEquals("foto (2).jpg", freeName("foto (1).jpg", false) { it == "foto (1).jpg" })
        assertEquals("foto (3).jpg", freeName("foto.jpg", false) { it in setOf("foto.jpg", "foto (1).jpg", "foto (2).jpg") })
        assertEquals(".nomedia (1)", freeName(".nomedia", false) { it == ".nomedia" })
    }

    @Test fun folderNamesHaveNoExtension() = assertEquals("v1.2 (1)", freeName("v1.2", true) { it == "v1.2" })

    @Test fun longNamesAreShortenedAtACharacterBoundary() {
        val name = "a" + "😀".repeat(62) + "ab.jpg" // 255 bytes
        assertEquals(255, name.toByteArray().size)
        val free = freeName(name, false) { it == name }
        assertTrue(free.toByteArray().size <= 255)
        assertTrue(free, free.endsWith(" (1).jpg"))
        assertEquals(free, String(free.toByteArray()))
    }

    @Test fun overlongExtensionStillGivesAValidName() {
        val name = "a." + "x".repeat(253)
        assertNull(checkName(freeName(name, false) { it == name }))
    }
}
