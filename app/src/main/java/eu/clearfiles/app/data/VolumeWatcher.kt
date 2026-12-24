package eu.clearfiles.app.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import eu.clearfiles.app.BuildConfig
import eu.clearfiles.app.core.Volume
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** USB drives are found here, everything else below /storage. */
const val USB_ROOT = "/mnt/media_rw"

/** FAT32 stores the size of a file in 32 bits. */
private const val FAT_MAX_BYTES = 4_294_967_295L

/** Asks Android for the attached volumes, whenever they may have changed. [onChange] is called on a thread of its own. */
class VolumeWatcher(private val context: Context, private val onChange: (List<Volume>) -> Unit) {
    private val manager = context.getSystemService(StorageManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()
    private val _hasRead = MutableStateFlow(false)

    /** False until the volumes have been read for the first time. */
    val hasRead: StateFlow<Boolean> = _hasRead.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    /** Once, for as long as the process lives. */
    fun start() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager.registerStorageVolumeCallback(executor, object : StorageManager.StorageVolumeCallback() {
                override fun onStateChanged(volume: StorageVolume) = read()
            })
        } else {
            val media = IntentFilter().apply {
                addAction(Intent.ACTION_MEDIA_MOUNTED)
                addAction(Intent.ACTION_MEDIA_EJECT)
                addAction(Intent.ACTION_MEDIA_UNMOUNTED)
                addAction(Intent.ACTION_MEDIA_REMOVED)
                addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
                addDataScheme("file")
            }
            context.registerReceiver(receiver, media)
        }
        context.registerReceiver(receiver, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED))
        refresh()
    }

    /** Reads the volumes again. */
    fun refresh() = executor.execute(::read)

    private fun read() {
        val mounts = try {
            File("/proc/self/mounts").readText()
        } catch (_: IOException) {
            "" // Then a file that is too large is only noticed while it is written.
        }
        onChange(withDistinctLabels(manager.storageVolumes.mapNotNull { volumeOf(it, mounts) }))
        _hasRead.value = true
    }

    /** Null while Android has not mounted it. */
    private fun volumeOf(volume: StorageVolume, mounts: String): Volume? {
        if (volume.isPrimary) return internalVolume()
        val root = volume.directory ?: return null
        val isReadOnly = volume.state == Environment.MEDIA_MOUNTED_READ_ONLY
        if (volume.state != Environment.MEDIA_MOUNTED && !isReadOnly) return null
        val id = volume.uuid
        return Volume(
            root, BuildConfig.TRASH_NAME, id, volume.getDescription(context), isReadOnly,
            isReadable = root.listFiles() != null,
            hasLockedFolders = !isUsb(root),
            maxFileSize = if (id != null && isFat(mounts, id)) FAT_MAX_BYTES else Long.MAX_VALUE,
        )
    }
}

/** Always there, and without a label: its name depends on the language of the app. */
fun internalVolume() = Volume(Environment.getExternalStorageDirectory(), BuildConfig.TRASH_NAME)

fun isUsb(file: File) = file.path.startsWith("$USB_ROOT/")

/** Whether [mounts], the content of /proc/self/mounts, names FAT32 for the volume. */
internal fun isFat(mounts: String, id: String): Boolean =
    mounts.lineSequence().map { it.split(' ') }.any { it.size > 2 && it[1] == "$USB_ROOT/$id" && it[2] == "vfat" }

internal fun withDistinctLabels(volumes: List<Volume>): List<Volume> {
    val count = volumes.groupingBy { it.label }.eachCount()
    return volumes.map { if (count.getValue(it.label) > 1 && it.id != null) it.copy(label = "${it.label} (${it.id})") else it }
}
