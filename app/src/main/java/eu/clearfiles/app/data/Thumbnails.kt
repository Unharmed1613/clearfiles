package eu.clearfiles.app.data

import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import eu.clearfiles.app.core.Entry
import eu.clearfiles.app.core.FileKind
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Previews of images and videos, kept in memory only. */
class Thumbnails {
    private val workers = Dispatchers.IO.limitedParallelism(4)
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun cached(entry: Entry, sizePx: Int): Bitmap? = cache.get(key(entry, sizePx))

    /** Null if there is no preview. */
    suspend fun load(entry: Entry, sizePx: Int): Bitmap? {
        val kind = kindOf(entry)
        if (kind != FileKind.IMAGE && kind != FileKind.VIDEO) return null
        cached(entry, sizePx)?.let { return it }
        return withContext(workers) {
            suspendCancellableCoroutine { continuation ->
                val signal = CancellationSignal()
                continuation.invokeOnCancellation { signal.cancel() }
                val size = Size(sizePx, sizePx)
                val bitmap = try {
                    if (kind == FileKind.IMAGE) ThumbnailUtils.createImageThumbnail(entry.file, size, signal)
                    else ThumbnailUtils.createVideoThumbnail(entry.file, size, signal)
                } catch (_: Exception) {
                    null // Damaged or unknown content: decoders throw more than IOException here.
                }
                if (bitmap != null) cache.put(key(entry, sizePx), bitmap)
                continuation.resume(bitmap)
            }
        }
    }

    private fun key(entry: Entry, sizePx: Int) = "$sizePx/${entry.modified}/${entry.size}${entry.file.path}"
}
