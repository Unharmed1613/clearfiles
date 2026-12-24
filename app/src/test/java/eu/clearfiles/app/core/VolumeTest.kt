package eu.clearfiles.app.core

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeTest {
    private val root = File("/storage/emulated/0")
    private val volume = Volume(root, ".clearfiles-trash-debug")

    @Test fun appFoldersAreLocked() {
        assertTrue(volume.isLocked(File(root, "Android/data")))
        assertTrue(volume.isLocked(File(root, "Android/obb/x/y")))
        assertTrue(volume.isLocked(File(root, "android/DATA/x")))
        assertFalse(volume.isLocked(File(root, "Android/media")))
        assertFalse(volume.isLocked(File(root, "Android/database")))
        assertFalse(volume.isLocked(File(root, "Download/Android/data")))
    }

    @Test fun rootAndroidAndBothTrashFoldersAreProtected() {
        for (path in listOf("Android", "ANDROID", "Android/data/x", ".clearfiles-trash", ".clearfiles-trash-debug/x"))
            assertTrue(path, volume.isProtected(File(root, path)))
        assertTrue(volume.isProtected(root))
        assertFalse(volume.isProtected(File(root, "Download")))
        assertFalse(volume.isProtected(File(root, "Android/media/x")))
    }

    @Test fun foldersAroundTheVolumeAreProtected() {
        assertTrue(volume.isProtected(File("/storage")))
        assertTrue(volume.isProtected(File(root, "Download/../Android")))
    }

    @Test fun sameOrInsideComparesWholeNames() {
        assertFalse(File("/a/bc").isSameOrInside(File("/a/b")))
        assertTrue(File("/a/B/c").isSameOrInside(File("/a/b")))
        assertTrue(File("/a/b").isSameOrInside(File("/a/b")))
        assertFalse(File("/a").isSameOrInside(File("/a/b")))
    }

    @Test fun usbDrivesHaveNoLockedFolders() {
        val usb = Volume(root, ".clearfiles-trash", id = "1234-ABCD", hasLockedFolders = false)
        for (path in listOf("Android", "Android/data", "Android/data/x")) {
            assertFalse(path, usb.isLocked(File(root, path)))
            assertFalse(path, usb.isProtected(File(root, path)))
        }
        assertTrue(usb.isProtected(root))
        assertTrue(usb.isProtected(File(root, ".clearfiles-trash")))
        assertTrue(usb.isProtected(File(root, ".clearfiles-trash-debug/x")))
    }

    @Test fun withoutIdItIsTheInternalStorage() {
        assertTrue(volume.isPrimary)
        assertFalse(Volume(root, "x", id = "1234-ABCD").isPrimary)
        assertFalse(Volume(root, "x", id = null).isPrimary)
    }
}
