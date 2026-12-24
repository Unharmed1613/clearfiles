package eu.clearfiles.app.data

import eu.clearfiles.app.core.PRIMARY_ID
import eu.clearfiles.app.core.Volume
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeWatcherTest {
    private val mounts = """
        /dev/block/dm-8 /data f2fs rw,seclabel 0 0
        /dev/block/vold/public:8,97 /mnt/media_rw/1234-ABCD vfat rw,dirsync 0 0
        /dev/block/vold/public:8,98 /mnt/media_rw/5678-EF01 exfat rw 0 0
        /dev/fuse /storage/1234-ABCD fuse rw 0 0
    """.trimIndent()

    @Test fun onlyFatHasTheLimit() {
        assertTrue(isFat(mounts, "1234-ABCD"))
        assertFalse(isFat(mounts, "5678-EF01"))
        assertFalse(isFat(mounts, "1234"))
        assertFalse(isFat("", "1234-ABCD"))
    }

    @Test fun sameNamesAreToldApartByTheirId() {
        fun volume(id: String?, label: String) = Volume(File("/s/$id$label"), "t", id = id, label = label)
        val volumes = listOf(volume(PRIMARY_ID, ""), volume("1", "SD card"), volume("2", "USB"), volume("3", "SD card"), volume(null, "SD card"))
        assertEquals(listOf("", "SD card (1)", "USB", "SD card (3)", "SD card"), withDistinctLabels(volumes).map { it.label })
    }
}
