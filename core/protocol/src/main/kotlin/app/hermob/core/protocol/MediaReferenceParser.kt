package app.hermob.core.protocol

/**
 * Finds the `MEDIA:/absolute/path` lines an agent writes into reply text (contract 9.2).
 *
 * Only the output of this parser, taken from a transcript of the same scope, may ever be
 * passed to a download route. The parser is deliberately strict: anything odd stays text.
 */
object MediaReferenceParser {
    data class Parsed(val text: String, val references: List<String>)

    private const val PREFIX = "MEDIA:"
    private const val MAX_PATH = 4096

    fun parse(reply: String): Parsed {
        val kept = ArrayList<String>()
        val refs = LinkedHashSet<String>()
        var fence: String? = null
        for (line in reply.split('\n')) {
            val trimmed = line.trim()
            val marker = fenceMarker(trimmed)
            if (fence == null && marker != null) {
                fence = marker
            } else if (fence != null && marker != null && marker.first() == fence.first() && marker.length >= fence.length &&
                trimmed.length == marker.length
            ) {
                fence = null
            } else if (fence == null && trimmed.startsWith(PREFIX)) {
                val path = cleanPath(trimmed.substring(PREFIX.length))
                if (path != null) {
                    refs += path
                    continue
                }
            }
            kept += line
        }
        return Parsed(kept.joinToString("\n").trimEnd(), refs.toList())
    }

    private fun fenceMarker(trimmed: String): String? {
        val c = trimmed.firstOrNull() ?: return null
        if (c != '`' && c != '~') return null
        val run = trimmed.takeWhile { it == c }
        return if (run.length >= 3) run else null
    }

    private fun cleanPath(raw: String): String? {
        var path = raw.trim()
        if (path.length >= 2 && (path.first() == '`' && path.last() == '`' || path.first() == '"' && path.last() == '"')) {
            path = path.substring(1, path.length - 1).trim()
        }
        if (path.length < 2 || path.length > MAX_PATH || path[0] != '/') return null
        if (path.any { it.code < 0x20 || it.code == 0x7f }) return null
        val segments = path.split('/')
        if (segments.any { it == ".." || it == "." }) return null
        if (path.endsWith("/")) return null
        return path
    }
}
