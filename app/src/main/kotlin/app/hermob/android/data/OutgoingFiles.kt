package app.hermob.android.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import app.hermob.core.media.MediaTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * A file the user chose to send, already copied into the app's cache. The gateway never sees an
 * Android `content://` address, only bytes read from this copy.
 */
data class OutgoingFile(
    val id: String,
    val file: File,
    val name: String,
    val mime: String,
    val bytes: Long,
    /** Set when the first bytes are a png, jpeg, gif or webp. Only then is it sent as an image. */
    val imageMime: String?,
)

class OutgoingFiles(private val context: Context) {
    private val root = File(context.cacheDir, "outgoing")

    sealed interface Staged {
        data class Ok(val file: OutgoingFile) : Staged
        data class TooLarge(val limitBytes: Long) : Staged
        data object Unreadable : Staged
    }

    /** Copies what [uri] points at, stopping as soon as it is over the limit. */
    suspend fun stage(uri: Uri): Staged = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var displayName: String? = null
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) displayName = c.getString(0)
            }
        } catch (e: RuntimeException) {
            // Some providers do not answer the query. The copy below still works.
        }
        val declared = try { resolver.getType(uri) } catch (e: RuntimeException) { null }
        val ext = declared?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        val name = MediaTypes.safeFileName(displayName ?: ("file" + (ext?.let { ".$it" } ?: "")))
        val dir = File(root, UUID.randomUUID().toString())
        val target = File(dir, name)
        try {
            dir.mkdirs()
            val input = resolver.openInputStream(uri) ?: return@withContext Staged.Unreadable.also { dir.deleteRecursively() }
            var total = 0L
            input.use { src ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = src.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > HARD_COPY_LIMIT) {
                            dir.deleteRecursively()
                            return@withContext Staged.TooLarge(FILE_LIMIT)
                        }
                        out.write(buffer, 0, n)
                    }
                }
            }
            finish(target, declared)
        } catch (e: IOException) {
            dir.deleteRecursively()
            Staged.Unreadable
        } catch (e: SecurityException) {
            dir.deleteRecursively()
            Staged.Unreadable
        }
    }

    /** A new empty file for the camera or the recorder to write into, plus its `content://` address. */
    fun newCapture(extension: String): Pair<File, Uri> {
        val dir = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
        val file = File(dir, "hermob-${System.currentTimeMillis()}.$extension")
        return file to FileProvider.getUriForFile(context, context.packageName + ".files", file)
    }

    /** Takes over a file written by the camera or the recorder into a [newCapture] target. */
    suspend fun adopt(file: File, mime: String?): Staged = withContext(Dispatchers.IO) {
        if (!file.isFile || file.length() == 0L) {
            file.parentFile?.deleteRecursively()
            Staged.Unreadable
        } else try {
            finish(file, mime)
        } catch (e: IOException) {
            file.parentFile?.deleteRecursively()
            Staged.Unreadable
        }
    }

    private fun finish(source: File, declaredMime: String?): Staged {
        var file = source
        val head = ByteArray(16)
        val read = file.inputStream().use { it.read(head) }
        var imageMime = MediaTypes.sniffImage(if (read > 0) head.copyOf(read) else ByteArray(0))
        // Big photos are scaled down: the frame that carries an image is one WebSocket message.
        if ((imageMime == "image/jpeg" || imageMime == "image/png") && file.length() > SHRINK_ABOVE) {
            shrink(file)?.let {
                file = it
                imageMime = "image/jpeg"
            }
        }
        val limit = if (imageMime != null) IMAGE_LIMIT else FILE_LIMIT
        if (file.length() > limit) {
            file.parentFile?.deleteRecursively()
            return Staged.TooLarge(limit)
        }
        val mime = imageMime
            ?: declaredMime?.takeIf { it.contains('/') && !it.startsWith("image/") }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(MediaTypes.extension(file.name))?.takeIf { !it.startsWith("image/") }
            ?: "application/octet-stream"
        return Staged.Ok(OutgoingFile(file.parentFile!!.name, file, file.name, mime, file.length(), imageMime))
    }

    private fun shrink(file: File): File? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_EDGE) sample *= 2
        val bitmap = try {
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (e: OutOfMemoryError) {
            null
        } ?: return null
        val degrees = try {
            when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (e: IOException) {
            0f
        }
        val upright = if (degrees == 0f) bitmap else
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
        val out = File(file.parentFile, file.nameWithoutExtension + ".jpg").let { if (it == file) File(file.parentFile, file.nameWithoutExtension + "-s.jpg") else it }
        out.outputStream().use { upright.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        file.delete()
        return out
    }

    fun discard(file: OutgoingFile) {
        file.file.parentFile?.deleteRecursively()
    }

    fun clear() {
        root.deleteRecursively()
    }

    companion object {
        /** PRD 4.5 product defaults, both under the server caps (25 MiB image, 16 MiB file upload). */
        const val IMAGE_LIMIT = 10L shl 20
        const val FILE_LIMIT = 16L shl 20
        const val MAX_ATTACHMENTS = 5
        private const val HARD_COPY_LIMIT = 64L shl 20
        private const val SHRINK_ABOVE = 3L shl 20
        private const val MAX_EDGE = 2560
    }
}
