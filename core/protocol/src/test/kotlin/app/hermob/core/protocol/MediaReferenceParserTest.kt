package app.hermob.core.protocol

import org.junit.Test
import kotlin.test.assertEquals

class MediaReferenceParserTest {
    private fun refs(text: String) = MediaReferenceParser.parse(text).references

    @Test
    fun `takes absolute paths on their own line and removes the line`() {
        val parsed = MediaReferenceParser.parse("Done.\n\nMEDIA:/tmp/a.png\n  MEDIA: /home/user/b c.pdf  \nBye")
        assertEquals(listOf("/tmp/a.png", "/home/user/b c.pdf"), parsed.references)
        assertEquals("Done.\n\nBye", parsed.text)
    }

    @Test
    fun `deduplicates and keeps order`() {
        assertEquals(listOf("/a/1", "/a/2"), refs("MEDIA:/a/1\nMEDIA:/a/2\nMEDIA:/a/1"))
    }

    @Test
    fun `mid-line mentions stay text`() {
        val text = "Write MEDIA:/tmp/x to attach a file"
        assertEquals(MediaReferenceParser.Parsed(text, emptyList()), MediaReferenceParser.parse(text))
    }

    @Test
    fun `fenced code is never treated as an attachment`() {
        assertEquals(emptyList(), refs("```\nMEDIA:/etc/passwd\n```"))
        assertEquals(emptyList(), refs("~~~~text\nMEDIA:/etc/passwd\n~~~~"))
        assertEquals(listOf("/tmp/after"), refs("```\nMEDIA:/in/fence\n```\nMEDIA:/tmp/after"))
    }

    @Test
    fun `rejects relative, traversal, urls, control characters and directories`() {
        for (bad in listOf(
            "MEDIA:relative/file.txt",
            "MEDIA:~/file.txt",
            "MEDIA:/tmp/../etc/shadow",
            "MEDIA:/tmp/./x",
            "MEDIA:https://example.com/x.png",
            "MEDIA://",
            "MEDIA:/",
            "MEDIA:/tmp/dir/",
            "MEDIA:/tmp/a\u0000b",
            "MEDIA:/tmp/a\u001bb",
            "MEDIA:",
        )) {
            assertEquals(emptyList(), refs(bad), bad)
        }
    }

    @Test
    fun `strips one pair of wrapping backticks or quotes`() {
        assertEquals(listOf("/tmp/a.txt"), refs("MEDIA:`/tmp/a.txt`"))
        assertEquals(listOf("/tmp/a.txt"), refs("MEDIA: \"/tmp/a.txt\""))
    }

    @Test
    fun `handles crlf`() {
        assertEquals(listOf("/tmp/a.txt"), refs("ok\r\nMEDIA:/tmp/a.txt\r\n"))
    }
}
