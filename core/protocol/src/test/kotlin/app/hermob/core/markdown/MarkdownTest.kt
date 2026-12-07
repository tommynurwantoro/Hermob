package app.hermob.core.markdown

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MarkdownTest {
    private fun plain(spans: List<MdSpan>) = spans.joinToString("") { it.text }

    @Test
    fun `code block keeps its exact text for copy`() {
        val code = "fun main() {\n    println(\"*not bold* `x`\")\n\n}"
        val blocks = Markdown.parse("Here:\n\n```kotlin\n$code\n```\nafter")
        assertEquals(3, blocks.size)
        val block = assertIs<MdBlock.CodeBlock>(blocks[1])
        assertEquals("kotlin", block.language)
        assertEquals(code, block.code)
        assertEquals("after", plain((blocks[2] as MdBlock.Paragraph).spans))
    }

    @Test
    fun `an unfinished fence while streaming runs to the end`() {
        val blocks = Markdown.parse("text\n```py\nprint(1)\nprint(2")
        val block = assertIs<MdBlock.CodeBlock>(blocks.last())
        assertEquals("print(1)\nprint(2", block.code)
    }

    @Test
    fun `inline styles`() {
        val spans = Markdown.inline("a **bold** and *it* and `co*de` and ~~gone~~ end")
        assertEquals("a bold and it and co*de and gone end", plain(spans))
        assertTrue(spans.first { it.text == "bold" }.bold)
        assertTrue(spans.first { it.text == "it" }.italic)
        assertTrue(spans.first { it.text == "co*de" }.code)
        assertTrue(spans.first { it.text == "gone" }.strike)
    }

    @Test
    fun `unmatched markers and snake case stay literal`() {
        assertEquals("2 * 3 and my_var_name and **open", plain(Markdown.inline("2 * 3 and my_var_name and **open")))
        assertTrue(Markdown.inline("my_var_name").none { it.italic })
        assertEquals("a*b", plain(Markdown.inline("a\\*b")))
    }

    @Test
    fun `unicode and emoji pass through untouched`() {
        val text = "Halo 😀 dunia, 日本語 عربي"
        assertEquals(text, plain((Markdown.parse(text).single() as MdBlock.Paragraph).spans))
    }

    @Test
    fun `only web and mail links become links`() {
        val ok = Markdown.inline("see [the docs](https://example.com/a_b?x=1) now")
        assertEquals("https://example.com/a_b?x=1", ok.first { it.text == "the docs" }.link)
        for (bad in listOf("javascript:alert(1)", "intent://x#Intent;end", "file:///etc/passwd", "content://a/b", "data:text/html,x")) {
            val spans = Markdown.inline("[click]($bad)")
            assertTrue(spans.all { it.link == null }, bad)
            assertTrue(plain(spans).contains(bad), "the raw text must stay visible for $bad")
        }
    }

    @Test
    fun `bare urls are linked without trailing punctuation`() {
        val spans = Markdown.inline("Go to https://example.com/path(1). Then stop")
        assertEquals("https://example.com/path(1)", spans.single { it.link != null }.link)
        assertNull(Markdown.inline("nothttps://x.y").firstOrNull { it.link != null })
    }

    @Test
    fun `images are not fetched and show their alt text`() {
        val spans = Markdown.inline("![a cat](https://example.com/cat.png)")
        assertEquals("a cat", plain(spans))
    }

    @Test
    fun `raw html is shown as text`() {
        val text = "<script>alert(1)</script> <b>x</b>"
        assertEquals(text, plain((Markdown.parse(text).single() as MdBlock.Paragraph).spans))
    }

    @Test
    fun `headings lists quotes and rules`() {
        val blocks = Markdown.parse("# Title\n\n- one\n  - nested\n2. two\n\n> quoted\n> more\n\n---\n")
        assertEquals(1, (blocks[0] as MdBlock.Heading).level)
        val items = blocks.filterIsInstance<MdBlock.ListItem>()
        assertEquals(listOf("•", "•", "2."), items.map { it.marker })
        assertEquals(listOf(0, 1, 0), items.map { it.indent })
        assertEquals("quoted\nmore", plain(blocks.filterIsInstance<MdBlock.Quote>().single().spans))
        assertTrue(blocks.last() is MdBlock.Rule)
    }

    @Test
    fun `table is rectangular even when rows are ragged`() {
        val table = Markdown.parse("| a | b |\n|---|:-:|\n| 1 | 2 | 3 |\n| only |\n\nafter").first() as MdBlock.Table
        assertEquals(listOf("a", "b"), table.header.map(::plain))
        assertEquals(listOf(listOf("1", "2"), listOf("only", "")), table.rows.map { it.map(::plain) })
    }

    @Test
    fun `a line with a pipe but no divider is a paragraph`() {
        assertIs<MdBlock.Paragraph>(Markdown.parse("a | b\nc").single())
    }
}
