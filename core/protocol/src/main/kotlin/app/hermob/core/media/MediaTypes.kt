package app.hermob.core.media

enum class MediaKind { IMAGE, AUDIO, VIDEO, DOCUMENT }

/** File type decisions that must not depend on what a server or another app claims. */
object MediaTypes {
    private val image = setOf("png", "jpg", "jpeg", "gif", "webp")
    // The formats `/api/files/stream` serves (contract 9.2), split by what they usually hold.
    private val audio = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")
    private val video = setOf("mp4", "mkv", "mov", "webm", "avi")

    fun extension(name: String): String = name.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    fun kindOf(name: String): MediaKind = when (extension(name)) {
        in image -> MediaKind.IMAGE
        in audio -> MediaKind.AUDIO
        in video -> MediaKind.VIDEO
        else -> MediaKind.DOCUMENT
    }

    /**
     * The image type by its first bytes, or null. `image.attach_bytes` stores whatever it is
     * given as `image/png` (contract section 15), so the app checks before it sends.
     */
    fun sniffImage(head: ByteArray): String? {
        fun at(i: Int) = if (i < head.size) head[i].toInt() and 0xff else -1
        return when {
            at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4e && at(3) == 0x47 -> "image/png"
            at(0) == 0xff && at(1) == 0xd8 && at(2) == 0xff -> "image/jpeg"
            at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x38 -> "image/gif"
            at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 &&
                at(8) == 0x57 && at(9) == 0x45 && at(10) == 0x42 && at(11) == 0x50 -> "image/webp"
            else -> null
        }
    }

    /**
     * A name that is safe as a local file name and as a multipart `filename`: the last path
     * segment only, no separators, no control characters, no leading dot, bounded length.
     */
    fun safeFileName(raw: String, fallback: String = "file"): String {
        val last = raw.replace('\\', '/').substringAfterLast('/')
        val cleaned = buildString {
            for (c in last) append(if (c.code < 0x20 || c.code == 0x7f || c in "/\\:*?\"<>|") '_' else c)
        }.trim().trimStart('.')
        if (cleaned.isEmpty()) return fallback
        if (cleaned.length <= MAX_NAME) return cleaned
        val ext = cleaned.substringAfterLast('.', "").takeIf { it.length in 1..10 }
        return if (ext == null) cleaned.take(MAX_NAME) else cleaned.take(MAX_NAME - ext.length - 1) + "." + ext
    }

    private const val MAX_NAME = 120
}
