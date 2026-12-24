package eu.clearfiles.app

import android.app.Application
import eu.clearfiles.app.core.FileIndex
import eu.clearfiles.app.core.FileOperations
import eu.clearfiles.app.core.Storage
import eu.clearfiles.app.core.Storages
import eu.clearfiles.app.core.Trash
import eu.clearfiles.app.core.Volume
import eu.clearfiles.app.data.FavoriteStore
import eu.clearfiles.app.data.Thumbnails
import eu.clearfiles.app.data.ViewSettings
import eu.clearfiles.app.data.VolumeWatcher
import eu.clearfiles.app.data.internalVolume
import eu.clearfiles.app.data.kindOf
import eu.clearfiles.app.work.OperationRunner
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Holds what the screens and background work share. */
class ClearFilesApp : Application() {
    /** For work that goes on when the screen is closed. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val storages = Storages { volume -> Storage(volume, Trash(volume), FileIndex(volume, { kindOf(it) })) }
    val runner by lazy { OperationRunner(this, FileOperations({ storages.of(it)?.trash }), storages, scope) }
    val volumeWatcher by lazy { VolumeWatcher(this, ::volumesChanged) }
    val viewSettings by lazy { ViewSettings(this) }
    val favorites by lazy { FavoriteStore(this) }
    val thumbnails by lazy { Thumbnails() }

    val volume get() = storages.all.value.first().volume
    val trash get() = storages.all.value.first().trash
    val index get() = storages.all.value.first().index

    /** Holds until the app is started again. */
    var lowSpaceDismissed = false

    /** Running or finished scans. Null until the app is opened: background work needs no list of all files. */
    private var scans: MutableMap<Storage, Job>? = null

    override fun onCreate() {
        super.onCreate()
        volumesChanged(listOf(internalVolume()))
        volumeWatcher.start()
    }

    private fun volumesChanged(volumes: List<Volume>) {
        val change = storages.set(volumes)
        val roots = volumes.map { it.root }
        change.removed.forEach { storage ->
            synchronized(this) { scans?.remove(storage)?.cancel() }
            // A new name or state is a new storage too, but nothing has been pulled out.
            if (storage.volume.root !in roots) runner.volumeRemoved(storage.volume.root)
        }
        change.added.forEach(runner::volumeAdded)
        if (change.added.isNotEmpty() && scans != null) readFiles(Long.MAX_VALUE)
    }

    /** Brings the lists of all files up to date that are older than [maxAgeMs]. */
    @Synchronized fun readFiles(maxAgeMs: Long) {
        val running = scans ?: HashMap<Storage, Job>().also { scans = it }
        for (storage in storages.all.value) {
            if (!storage.volume.isReadable || running[storage]?.isActive == true) continue
            running[storage] = scope.launch(Dispatchers.IO) { storage.index.refresh(maxAgeMs) }
        }
    }

    /** Reads just the [changed] paths again. */
    fun filesChanged(changed: List<File>) {
        scope.launch(Dispatchers.IO) {
            changed.groupBy(storages::of).forEach { (storage, files) -> storage?.index?.update(files) }
        }
    }
}
