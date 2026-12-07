package app.hermob.core.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class MediaTypesTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun `image type comes from the bytes, not the name`() {
        assertEquals("image/png", MediaTypes.sniffImage(bytes(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a)))
        assertEquals("image/jpeg", MediaTypes.sniffImage(bytes(0xff, 0xd8, 0xff, 0xe0)))
        assertEquals("image/gif", MediaTypes.sniffImage("GIF89a".toByteArray()))
        assertEquals("image/webp", MediaTypes.sniffImage("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)))
        // The 12 bytes of text the real gateway accepted as a png in V8.
        assertNull(MediaTypes.sniffImage("hello world!".toByteArray()))
        assertNull(MediaTypes.sniffImage(ByteArray(0)))
        assertNull(MediaTypes.sniffImage("RIFF\u0000\u0000\u0000\u0000WAVEfmt ".toByteArray(Charsets.ISO_8859_1)))
    }

    @Test
    fun `kind by extension`() {
        assertEquals(MediaKind.IMAGE, MediaTypes.kindOf("/tmp/a/Chart.PNG"))
        assertEquals(MediaKind.AUDIO, MediaTypes.kindOf("/tmp/voice.ogg"))
        assertEquals(MediaKind.VIDEO, MediaTypes.kindOf("clip.mp4"))
        assertEquals(MediaKind.DOCUMENT, MediaTypes.kindOf("/tmp/report.pdf"))
        assertEquals(MediaKind.DOCUMENT, MediaTypes.kindOf("/tmp/noext"))
        assertEquals(MediaKind.DOCUMENT, MediaTypes.kindOf("/tmp/app.apk"))
    }

    @Test
    fun `file names cannot escape a directory`() {
        assertEquals("passwd", MediaTypes.safeFileName("../../etc/passwd"))
        assertEquals("evil.txt", MediaTypes.safeFileName("C:\\Users\\x\\evil.txt"))
        assertEquals("hidden", MediaTypes.safeFileName(".hidden"))
        assertEquals("file", MediaTypes.safeFileName("/"))
        assertEquals("file", MediaTypes.safeFileName(".."))
        assertEquals("a_b_c.txt", MediaTypes.safeFileName("a\nb:c.txt"))
        val long = MediaTypes.safeFileName("x".repeat(500) + ".pdf")
        assertEquals(120, long.length)
        assertEquals("pdf", long.substringAfterLast('.'))
        assertFalse(MediaTypes.safeFileName("laporan akhir \u2014 2026.pdf").contains('/'))
    }
}
