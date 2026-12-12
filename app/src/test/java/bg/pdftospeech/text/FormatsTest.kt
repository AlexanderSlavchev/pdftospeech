package bg.pdftospeech.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FormatsTest {
    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun parse(bytes: ByteArray, name: String): ParsedBook {
        val kind = Formats.detect(bytes.copyOf(minOf(bytes.size, 1024)), name)
        return Formats.parse(kind) { bytes.inputStream() }
    }

    @Test
    fun readsEpubInSpineOrder() {
        val opf = """<?xml version="1.0"?><package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata>
            <dc:title>Под игото &amp; други</dc:title><meta name="cover" content="img"/></metadata>
            <manifest><item id="c2" href="Text/ch%202.xhtml" media-type="application/xhtml+xml"/>
            <item id="c1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
            <item id="img" href="Images/cover.jpg" media-type="image/jpeg"/></manifest>
            <spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>"""
        val ch1 = """<html><head><title>не се чете</title><style>p{}</style></head><body><h1>Глава първа</h1>
            <p>Имало едно време&nbsp;цар. Той бил <b>добър</b>.</p><p>Втори абзац &#8212; с тире.</p></body></html>"""
        val ch2 = "<html><body><h2>Гост</h2><div>Минали години.<br/>Много години.</div><script>x<y</script></body></html>"
        val book = parse(
            zip(
                "mimetype" to "application/epub+zip".toByteArray(),
                "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray(),
                "OEBPS/content.opf" to opf.toByteArray(),
                "OEBPS/Text/ch 2.xhtml" to ch2.toByteArray(),
                "OEBPS/Text/ch1.xhtml" to ch1.toByteArray(),
                "OEBPS/Images/cover.jpg" to byteArrayOf(1, 2, 3),
            ),
            "kniga.epub",
        )
        assertEquals("Под игото & други", book.title)
        assertEquals(
            listOf("Глава първа", "Имало едно време цар. Той бил добър.", "Втори абзац — с тире.", "Гост", "Минали години. Много години."),
            book.blocks.map { it.text },
        )
        assertEquals(listOf(true, false, false, true, false), book.blocks.map { it.heading })
        assertEquals(listOf<Byte>(1, 2, 3), book.cover?.toList())
        val sentences = BookTextBuilder.fromBlocks(book.blocks)
        assertEquals(7, sentences.size)
        assertEquals(listOf(true, true, false, true, true, true, false), sentences.map { it.paragraph })
    }

    @Test
    fun readsFb2InWindows1251AndZipped() {
        val xml = """<?xml version="1.0" encoding="windows-1251"?><FictionBook><description><title-info>
            <book-title>Тютюн</book-title><annotation><p>Не се чете.</p></annotation></title-info></description>
            <body><section><title><p>Първа част</p></title><p>Гроздоберът беше към края си.</p><empty-line/>
            <p>Ирина вървеше бавно.</p><poem><stanza><v>Стих едно</v><v>Стих две</v></stanza></poem></section></body>
            <binary id="c.jpg">QUJDREVGRw==</binary></FictionBook>"""
        val bytes = xml.toByteArray(Charset.forName("windows-1251"))
        for (book in listOf(parse(bytes, "tutun.fb2"), parse(zip("tutun.fb2" to bytes), "tutun.fb2.zip"))) {
            assertEquals("Тютюн", book.title)
            assertEquals(
                listOf("Първа част", "Гроздоберът беше към края си.", "Ирина вървеше бавно.", "Стих едно", "Стих две"),
                book.blocks.map { it.text },
            )
            assertTrue(book.blocks[0].heading)
            assertFalse(book.blocks[1].heading)
        }
    }

    @Test
    fun readsDocx() {
        val document = """<w:document><w:body>
            <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Увод в темата</w:t></w:r></w:p>
            <w:p><w:r><w:t xml:space="preserve">Първо </w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>изречение</w:t></w:r><w:r><w:tab/><w:t>&amp; още.</w:t></w:r></w:p>
            <w:p><w:pPr/></w:p><w:p><w:r><w:t>Втори абзац.</w:t></w:r></w:p></w:body></w:document>"""
        val book = parse(zip("[Content_Types].xml" to "<Types/>".toByteArray(), "word/document.xml" to document.toByteArray()), "doc.docx")
        assertEquals(listOf("Увод в темата", "Първо изречение & още.", "Втори абзац."), book.blocks.map { it.text })
        assertEquals(listOf(true, false, false), book.blocks.map { it.heading })
    }

    @Test
    fun readsPlainTextInBothCommonEncodings() {
        val text = "Глава първа\n\nИмало едно време един цар, който\nживеел в голям дво-\nрец.\n\nВтори абзац.\n"
        for (charset in listOf(Charsets.UTF_8, Charset.forName("windows-1251"))) {
            val blocks = parse(text.toByteArray(charset), "kniga.txt").blocks
            assertEquals(listOf("Глава първа", "Имало едно време един цар, който живеел в голям дворец.", "Втори абзац."), blocks.map { it.text })
        }
        val perLine = parse("Първи абзац на един дълъг ред.\nВтори абзац.\nТрети.".toByteArray(), "a.txt").blocks
        assertEquals(3, perLine.size)
        val sentences = BookTextBuilder.fromBlocks(parse(text.toByteArray(), "kniga.txt").blocks)
        assertTrue(sentences[0].heading)
    }

    @Test
    fun tellsFormatsApart() {
        assertEquals(Formats.Kind.PDF, Formats.detect("%PDF-1.7".toByteArray(), "file"))
        assertEquals(Formats.Kind.ZIP, Formats.detect("PK\u0003\u0004".toByteArray(), "document"))
        assertEquals(Formats.Kind.FB2, Formats.detect("<?xml version=\"1.0\"?>\n<FictionBook>".toByteArray(), "x"))
        assertEquals(Formats.Kind.TEXT, Formats.detect("Здравей".toByteArray(), "x.txt"))
        assertEquals("OEBPS/Text/a b.xhtml", Formats.resolve("OEBPS/Styles/", "../Text/a%20b.xhtml#p3"))
    }

    @Test
    fun refusesBinaryFilesGivenAsText() {
        try {
            Formats.plainText(ByteArray(3000) { (it % 7).toByte() })
            assertTrue("expected a refusal", false)
        } catch (e: java.io.IOException) {
            // expected
        }
    }

    @Test
    fun findsChaptersAndMovesByTime() {
        val s = listOf(
            Sentence("Увод без заглавие.", 1),
            Sentence("ГЛАВА ПЪРВА", 1, true, true), Sentence("ГОСТ", 1, true, true), Sentence("Едно.", 1), Sentence("Две.", 2),
            Sentence("Глава втора", 3, true, true), Sentence("Три.", 3),
        )
        val chapters = Chapters.of(s)
        assertEquals(listOf("ГЛАВА ПЪРВА. ГОСТ" to 1, "Глава втора" to 5), chapters.map { it.title to it.start })
        assertEquals(-1, Chapters.indexAt(chapters, 0))
        assertEquals(0, Chapters.indexAt(chapters, 4))
        assertEquals(1, Chapters.indexAt(chapters, 5))
        assertEquals(5, Chapters.endOf(chapters, 3, s.size))
        assertEquals(7, Chapters.endOf(chapters, 6, s.size))

        val long = List(100) { Sentence("x".repeat(132), 1) } // 10 seconds each at normal speed
        assertEquals(47, Timing.shifted(long, 50, 30f, 1f))
        assertEquals(53, Timing.shifted(long, 50, -30f, 1f))
        assertEquals(44, Timing.shifted(long, 50, 30f, 2f))
        assertEquals(0, Timing.shifted(long, 1, 30f, 1f))
        assertEquals(99, Timing.shifted(long, 98, -30f, 1f))
        assertEquals(100f, Timing.duration(long, 0, 10, 1f), 0.01f)
    }

    @Test
    fun replacesWordsAndSearches() {
        val fixes = mapOf("nvidia" to "енвидия", "г-н" to "x", "др" to "доктор")
        assertEquals("Акциите на енвидия и доктор Петров, др.", Replacements.apply("Акциите на NVIDIA и др Петров, др.", fixes).replace("доктор.", "др."))
        assertEquals("друг", Replacements.apply("друг", fixes))
        val s = listOf(Sentence("Имало едно време цар.", 1), Sentence("ЦАРЯТ бил добър.", 1), Sentence("Край.", 1))
        assertEquals(listOf(0, 1), Search.find(s, "цар"))
        assertEquals(emptyList<Int>(), Search.find(s, "ц"))
    }
}
