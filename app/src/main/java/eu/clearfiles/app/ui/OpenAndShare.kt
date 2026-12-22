package eu.clearfiles.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.TransactionTooLargeException
import androidx.core.content.FileProvider
import eu.clearfiles.app.core.FileKind
import eu.clearfiles.app.data.kindOf
import eu.clearfiles.app.data.mimeTypeOf
import java.io.File

/** More addresses than this do not fit into one share request. */
const val MAX_SHARED_FILES = 500
private const val ANY_TYPE = "*/*"

sealed interface OpenResult {
    data object Opened : OpenResult
    data object NoApp : OpenResult
    data object Apk : OpenResult
    data object Missing : OpenResult
}

/** [choose] always asks which app to use. */
fun openFile(context: Context, file: File, choose: Boolean): OpenResult {
    if (!file.exists()) return OpenResult.Missing
    if (kindOf(file) == FileKind.APK) return OpenResult.Apk
    val view = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uriOf(context, file), mimeTypeOf(file) ?: ANY_TYPE)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return try {
        context.startActivity(if (choose) Intent.createChooser(view, null) else view)
        OpenResult.Opened
    } catch (_: ActivityNotFoundException) {
        OpenResult.NoApp
    } catch (_: SecurityException) { // an app that claims the type but does not let others in
        OpenResult.NoApp
    }
}

/** Returns false if there are too many files. */
fun shareFiles(context: Context, files: List<File>): Boolean {
    if (files.size > MAX_SHARED_FILES) return false
    val uris = files.map { uriOf(context, it) }
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.type = commonType(files.map { mimeTypeOf(it) ?: ANY_TYPE })
    // The read permission only covers addresses in the clip data.
    send.clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return try {
        context.startActivity(Intent.createChooser(send, null))
        true
    } catch (e: RuntimeException) {
        // Very long names can exceed the size of a request even with fewer files.
        if (e.cause !is TransactionTooLargeException) throw e
        false
    }
}

private fun commonType(types: List<String>): String {
    types.distinct().singleOrNull()?.let { return it }
    val group = types.map { it.substringBefore('/') }.distinct().singleOrNull() ?: return ANY_TYPE
    return "$group/*"
}

private fun uriOf(context: Context, file: File): Uri =
    FileProvider.getUriForFile(context, "${context.packageName}.files", file)
