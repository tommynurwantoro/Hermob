package app.hermob.android.data

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import app.hermob.core.media.MediaKind
import app.hermob.core.media.MediaTypes
import app.hermob.core.model.ConnectionId
import app.hermob.core.model.HermesFailure
import app.hermob.core.model.HermesResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** A file the agent produced, copied to this phone's cache. */
data class LocalMedia(val file: File, val name: String, val mime: String, val kind: MediaKind, val bytes: Long)

/**
 * Downloads of `MEDIA:` references. Each file is cached under a key made of gateway, profile,
 * session and path, so a file fetched for one chat is never shown in another.
 */
class MediaFiles(private val context: Context, private val repository: GatewayRepository) {
    private val root = File(context.cacheDir, "media")

    private fun slot(connectionId: ConnectionId, profile: String, sessionId: String, path: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("${connectionId.value}\u0000$profile\u0000$sessionId\u0000$path".toByteArray())
        return File(root, digest.take(16).joinToString("") { "%02x".format(it) })
    }

    private fun local(file: File, serverType: String? = null): LocalMedia {
        val name = file.name
        val ext = MediaTypes.extension(name)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: serverType?.substringBefore(';')?.trim()?.takeIf { it.matches(MIME) }
            ?: "application/octet-stream"
        return LocalMedia(file, name, mime, MediaTypes.kindOf(name), file.length())
    }

    suspend fun cached(connectionId: ConnectionId, profile: String, sessionId: String, path: String): LocalMedia? =
        withContext(Dispatchers.IO) {
            slot(connectionId, profile, sessionId, path).listFiles()?.firstOrNull { it.isFile && !it.name.endsWith(PART) }
                ?.also { it.setLastModified(System.currentTimeMillis()) }?.let { local(it) }
        }

    /**
     * [path] must come from a `MEDIA:` line of this same session's transcript. This class does
     * not check that. `ChatController` is the only caller and only passes such paths.
     */
    suspend fun fetch(
        connectionId: ConnectionId,
        profile: String,
        sessionId: String,
        path: String,
        maxBytes: Long = MAX_FILE_BYTES,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): HermesResult<LocalMedia> {
        cached(connectionId, profile, sessionId, path)?.let { return HermesResult.Ok(it) }
        return withContext(Dispatchers.IO) {
            val dir = slot(connectionId, profile, sessionId, path)
            val target = File(dir, MediaTypes.safeFileName(path))
            val part = File(dir, target.name + PART)
            try {
                dir.mkdirs()
                val result = part.outputStream().use { out ->
                    repository.download(connectionId, profile, sessionId, path, maxBytes, out, onProgress)
                }
                when (result) {
                    is HermesResult.Ok -> {
                        if (!part.renameTo(target)) throw IOException("rename")
                        trim()
                        HermesResult.Ok(local(target, result.value.contentType))
                    }
                    is HermesResult.Failed -> result
                }
            } catch (e: IOException) {
                HermesResult.Failed(HermesFailure.Protocol("local storage"))
            } finally {
                // Also runs when the download is cancelled: no half file is left behind.
                part.delete()
                if (dir.list()?.isEmpty() == true) dir.delete()
            }
        }
    }

    /** A `content://` address another app can read for as long as the receiving intent lives. */
    fun shareUri(media: LocalMedia): Uri = FileProvider.getUriForFile(context, context.packageName + ".files", media.file)

    fun cacheBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun clear() {
        root.deleteRecursively()
    }

    /** Least recently used files go first once the cache is over [MAX_CACHE_BYTES]. */
    private fun trim() {
        val files = root.walkTopDown().filter { it.isFile && !it.name.endsWith(PART) }.sortedBy { it.lastModified() }.toList()
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= MAX_CACHE_BYTES) break
            total -= file.length()
            file.delete()
            file.parentFile?.let { if (it.list()?.isEmpty() == true) it.delete() }
        }
    }

    companion object {
        const val MAX_FILE_BYTES = 64L shl 20
        /** Inline previews are fetched without asking, so they get a tighter limit. */
        const val MAX_PREVIEW_BYTES = 16L shl 20
        const val MAX_CACHE_BYTES = 256L shl 20
        private const val PART = ".part"
        private val MIME = Regex("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+")
    }
}
