package eu.clearfiles.app

import android.app.Application
import android.os.Environment
import eu.clearfiles.app.core.FileIndex
import eu.clearfiles.app.core.FileOperations
import eu.clearfiles.app.core.Trash
import eu.clearfiles.app.core.Volume
import eu.clearfiles.app.data.FavoriteStore
import eu.clearfiles.app.data.Thumbnails
import eu.clearfiles.app.data.ViewSettings
import eu.clearfiles.app.data.kindOf
import eu.clearfiles.app.work.OperationRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Holds what the screens and background work share. */
class ClearFilesApp : Application() {
    /** For work that goes on when the screen is closed. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val volume by lazy { Volume(Environment.getExternalStorageDirectory(), BuildConfig.TRASH_NAME) }
    val trash by lazy { Trash(volume) }
    val runner by lazy { OperationRunner(this, FileOperations({ trash }), trash, scope) }
    val index by lazy { FileIndex(volume, { kindOf(it) }) }
    val viewSettings by lazy { ViewSettings(this) }
    val favorites by lazy { FavoriteStore(this) }
    val thumbnails by lazy { Thumbnails() }

    /** Holds until the app is started again. */
    var lowSpaceDismissed = false
}
