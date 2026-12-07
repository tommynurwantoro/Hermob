package app.hermob.core.markdown

/** A run of text with one set of styles. [link] is only ever an http, https or mailto address. */
data class MdSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val strike: Boolean = false,
    val link: String? = null,
)

sealed interface MdBlock {
    data class Heading(val level: Int, val spans: List<MdSpan>) : MdBlock
    data class Paragraph(val spans: List<MdSpan>) : MdBlock
    /** [code] is the exact text between the fences, so "copy" gives back what the model wrote. */
    data class CodeBlock(val language: String?, val code: String) : MdBlock
    data class Quote(val spans: List<MdSpan>) : MdBlock
    data class ListItem(val indent: Int, val marker: String, val spans: List<MdSpan>) : MdBlock
    data class Table(val header: List<List<MdSpan>>, val rows: List<List<List<MdSpan>>>) : MdBlock
    data object Rule : MdBlock
}

/**
 * A small Markdown reader for chat replies. It never produces HTML and never fetches anything:
 * raw HTML stays visible as text, images become their alt text, and only http, https and mailto
 * links are kept as links. Unfinished input (a reply that is still streaming) is fine: an open
 * code fence runs to the end, unmatched markers stay literal.
 */
object Markdown {
    private val heading = Regex("^ {0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$")
    private val rule = Regex("^ {0,3}([-*_])( *\\1){2,}\\s*$")
    private val listItem = Regex("^(\\s*)([-*+]|\\d{1,9}[.)])\\s+(.*)$")
    private val tableDivider = Regex("^\\s*\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?\\s*$")
    private val fence = Regex("^ {0,3}(`{3,}|~{3,})(.*)$")

    fun parse(text: String): List<MdBlock> {
        val lines = text.replace("\r\n", "\n").split('\n')
        val out = ArrayList<MdBlock>()
        val paragraph = ArrayList<String>()

        fun flush() {
            if (paragraph.isNotEmpty()) {
                out += MdBlock.Paragraph(inline(paragraph.joinToString("\n")))
                paragraph.clear()
            }
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val open = fence.find(line)
            if (open != null) {
                flush()
                val marker = open.groupValues[1]
                val language = open.groupValues[2].trim().takeIf { it.isNotEmpty() && !it.contains('`') }
                val body = ArrayList<String>()
                i++
                while (i < lines.size && !isClosingFence(lines[i], marker)) body += lines[i++]
                i++ // the closing fence, or one past the end while the block is still streaming
                out += MdBlock.CodeBlock(language, body.joinToString("\n"))
                continue
            }
            if (line.isBlank()) {
                flush()
                i++
                continue
            }
            val h = heading.find(line)
            if (h != null) {
                flush()
                out += MdBlock.Heading(h.groupValues[1].length, inline(h.groupValues[2]))
                i++
                continue
            }
            if (rule.matches(line)) {
                flush()
                out += MdBlock.Rule
                i++
                continue
            }
            if (line.trimStart().startsWith(">")) {
                flush()
                val body = ArrayList<String>()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                    body += lines[i].trimStart().removePrefix(">").removePrefix(" ")
                    i++
                }
                out += MdBlock.Quote(inline(body.joinToString("\n")))
                continue
            }
            val item = listItem.find(line)
            if (item != null) {
                flush()
                val indent = item.groupValues[1].replace("\t", "    ").length / 2
                val raw = item.groupValues[2]
                val marker = if (raw.first().isDigit()) raw.dropLast(1) + "." else "•"
                val body = StringBuilder(item.groupValues[3])
                i++
                // Wrapped lines of the same item are indented and start no block of their own.
                while (i < lines.size && lines[i].isNotBlank() && lines[i].startsWith(" ") &&
                    listItem.find(lines[i]) == null && fence.find(lines[i]) == null
                ) {
                    body.append('\n').append(lines[i].trim())
                    i++
                }
                out += MdBlock.ListItem(indent.coerceAtMost(6), marker, inline(body.toString()))
                continue
            }
            if (line.contains('|') && i + 1 < lines.size && lines[i + 1].contains('-') && tableDivider.matches(lines[i + 1])) {
                val header = cells(line)
                if (header.size == cells(lines[i + 1]).size) {
                    flush()
                    i += 2
                    val rows = ArrayList<List<List<MdSpan>>>()
                    while (i < lines.size && lines[i].isNotBlank() && lines[i].contains('|')) {
                        val row = cells(lines[i]).map { inline(it) }
                        // Every row gets exactly the header's width, so the grid stays rectangular.
                        rows += List(header.size) { c -> row.getOrElse(c) { emptyList() } }
                        i++
                    }
                    out += MdBlock.Table(header.map { inline(it) }, rows)
                    continue
                }
            }
            paragraph += line
            i++
        }
        flush()
        return out
    }

    private fun isClosingFence(line: String, marker: String): Boolean {
        val t = line.trim()
        return t.length >= marker.length && t.all { it == marker[0] }
    }

    private fun cells(line: String): List<String> {
        val t = line.trim().removePrefix("|").let { if (it.endsWith("|") && !it.endsWith("\\|")) it.dropLast(1) else it }
        val out = ArrayList<String>()
        val current = StringBuilder()
        var k = 0
        while (k < t.length) {
            val c = t[k]
            when {
                c == '\\' && k + 1 < t.length && t[k + 1] == '|' -> { current.append('|'); k++ }
                c == '|' -> { out += current.toString().trim(); current.clear() }
                else -> current.append(c)
            }
            k++
        }
        out += current.toString().trim()
        return out
    }

    fun inline(text: String): List<MdSpan> {
        val out = ArrayList<MdSpan>()
        inlineInto(text, MdSpan(""), out)
        return merge(out)
    }

    private fun merge(spans: List<MdSpan>): List<MdSpan> {
        val out = ArrayList<MdSpan>()
        for (s in spans) {
            if (s.text.isEmpty()) continue
            val last = out.lastOrNull()
            if (last != null && last.copy(text = "") == s.copy(text = "")) out[out.lastIndex] = last.copy(text = last.text + s.text)
            else out += s
        }
        return out
    }

    private fun inlineInto(s: String, style: MdSpan, out: MutableList<MdSpan>) {
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) {
                out += style.copy(text = plain.toString())
                plain.clear()
            }
        }

        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length && s[i + 1] in ESCAPABLE -> {
                    plain.append(s[i + 1])
                    i += 2
                }
                c == '`' -> {
                    var n = 1
                    while (i + n < s.length && s[i + n] == '`') n++
                    val close = findBackticks(s, i + n, n)
                    if (close < 0) {
                        plain.append(s, i, i + n)
                        i += n
                    } else {
                        flush()
                        var code = s.substring(i + n, close)
                        if (code.length > 2 && code.startsWith(" ") && code.endsWith(" ") && code.isNotBlank()) code = code.substring(1, code.length - 1)
                        out += style.copy(text = code, code = true)
                        i = close + n
                    }
                }
                c == '!' && i + 1 < s.length && s[i + 1] == '[' -> {
                    val link = linkAt(s, i + 1)
                    if (link == null) {
                        plain.append(c)
                        i++
                    } else {
                        // Images are never fetched. The alt text stays, as a link the user may open.
                        flush()
                        out += style.copy(text = link.label.ifEmpty { link.url }, link = safeUrl(link.url) ?: style.link)
                        i = link.end
                    }
                }
                c == '[' -> {
                    val link = linkAt(s, i)
                    val url = link?.let { safeUrl(it.url) }
                    when {
                        link == null -> { plain.append(c); i++ }
                        url == null -> { plain.append(s, i, link.end); i = link.end }
                        else -> {
                            flush()
                            inlineInto(link.label, style.copy(link = url), out)
                            i = link.end
                        }
                    }
                }
                (c == '*' || c == '_' || c == '~') -> {
                    val run = if (i + 1 < s.length && s[i + 1] == c) 2 else 1
                    val size = if (c == '~') 2 else run
                    val close = if (run < size) -1 else findEmphasisClose(s, i, c, size)
                    if (close < 0 && size == 2 && c != '~') {
                        // "**" that never closes may still be an opening "*".
                        val single = findEmphasisClose(s, i, c, 1)
                        if (single < 0) { plain.append(c); i++ } else {
                            flush()
                            inlineInto(s.substring(i + 1, single), style.copy(italic = true), out)
                            i = single + 1
                        }
                    } else if (close < 0) {
                        plain.append(c)
                        i++
                    } else {
                        flush()
                        val inner = s.substring(i + size, close)
                        val next = when {
                            c == '~' -> style.copy(strike = true)
                            size == 2 -> style.copy(bold = true)
                            else -> style.copy(italic = true)
                        }
                        inlineInto(inner, next, out)
                        i = close + size
                    }
                }
                (c == 'h') && style.link == null && (s.startsWith("https://", i) || s.startsWith("http://", i)) &&
                    (i == 0 || !s[i - 1].isLetterOrDigit()) -> {
                    var end = i
                    while (end < s.length && !s[end].isWhitespace() && s[end] != '<' && s[end] != '>' && s[end] != '"') end++
                    while (end > i && s[end - 1] in TRAILING) end--
                    if (end > i && s[end - 1] == ')' && s.substring(i, end).count { it == '(' } < s.substring(i, end).count { it == ')' }) end--
                    val url = s.substring(i, end)
                    val safe = safeUrl(url)
                    if (safe == null) { plain.append(c); i++ } else {
                        flush()
                        out += style.copy(text = url, link = safe)
                        i = end
                    }
                }
                else -> {
                    plain.append(c)
                    i++
                }
            }
        }
        flush()
    }

    private fun findBackticks(s: String, from: Int, n: Int): Int {
        var i = from
        while (i < s.length) {
            if (s[i] == '`') {
                var m = 1
                while (i + m < s.length && s[i + m] == '`') m++
                if (m == n) return i
                i += m
            } else i++
        }
        return -1
    }

    /** Index of the closing marker run, or -1 when [at] is not a real opening marker. */
    private fun findEmphasisClose(s: String, at: Int, c: Char, size: Int): Int {
        val start = at + size
        if (start >= s.length || s[start].isWhitespace()) return -1
        // snake_case and 2*3*4 are not emphasis.
        if (c == '_' && at > 0 && s[at - 1].isLetterOrDigit()) return -1
        var i = start
        while (i < s.length) {
            when {
                s[i] == '\\' -> i += 2
                s[i] == '`' -> {
                    var n = 1
                    while (i + n < s.length && s[i + n] == '`') n++
                    val close = findBackticks(s, i + n, n)
                    i = if (close < 0) i + n else close + n
                }
                s[i] == c -> {
                    var n = 1
                    while (i + n < s.length && s[i + n] == c) n++
                    val beforeOk = i > start && !s[i - 1].isWhitespace()
                    val afterOk = c != '_' || i + n >= s.length || !s[i + n].isLetterOrDigit()
                    if (n >= size && beforeOk && afterOk && (size == 2 || n == 1 || n == 3)) return i + (n - size)
                    i += n
                }
                else -> i++
            }
        }
        return -1
    }

    private class Link(val label: String, val url: String, val end: Int)

    /** Parses `[label](url "title")` starting at the `[` at [at]. */
    private fun linkAt(s: String, at: Int): Link? {
        var depth = 0
        var i = at
        var closeLabel = -1
        while (i < s.length) {
            when (s[i]) {
                '\\' -> i++
                '[' -> depth++
                ']' -> { depth--; if (depth == 0) { closeLabel = i; break } }
                '\n' -> if (i + 1 < s.length && s[i + 1] == '\n') return null
            }
            i++
        }
        if (closeLabel < 0 || closeLabel + 1 >= s.length || s[closeLabel + 1] != '(') return null
        var paren = 1
        var j = closeLabel + 2
        while (j < s.length && paren > 0) {
            when (s[j]) {
                '(' -> paren++
                ')' -> paren--
                '\n' -> return null
            }
            j++
        }
        if (paren != 0) return null
        val target = s.substring(closeLabel + 2, j - 1).trim()
        val url = target.substringBefore(' ').removePrefix("<").removeSuffix(">")
        return Link(s.substring(at + 1, closeLabel), url, j)
    }

    /** Only addresses the user can safely be offered. Everything else (javascript:, intent:, file:, content:) is dropped. */
    fun safeUrl(url: String): String? {
        val t = url.trim()
        if (t.any { it.isWhitespace() || it.code < 0x20 }) return null
        val lower = t.lowercase()
        return if (lower.startsWith("https://") || lower.startsWith("http://") || lower.startsWith("mailto:")) t else null
    }

    private const val ESCAPABLE = "\\`*_{}[]()#+-.!|~>"
    private const val TRAILING = ".,;:!?'*_~"
}
