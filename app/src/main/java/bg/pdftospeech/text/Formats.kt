package bg.pdftospeech.text

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream

/** A paragraph or a title of a book whose file says where paragraphs are (EPUB, FB2, DOCX, plain text). */
class Block(val text: String, val heading: Boolean = false)

class ParsedBook(val title: String?, val blocks: List<Block>, val cover: ByteArray? = null)

/** Readers for the book formats that are not PDF. They only need the bytes of the file. */
object Formats {
    enum class Kind { PDF, ZIP, FB2, TEXT }

    /** [head] is the beginning of the file (a kilobyte is enough), [name] its file name if known. */
    fun detect(head: ByteArray, name: String): Kind {
        val start = String(head, 0, minOf(head.size, 1024), Charsets.ISO_8859_1)
        val extension = name.substringAfterLast('.', "").lowercase()
        return when {
            start.startsWith("%PDF") -> Kind.PDF
            start.startsWith("PK") -> Kind.ZIP // EPUB, DOCX or a zipped FB2: told apart by what is inside
            "<FictionBook" in start -> Kind.FB2
            extension == "pdf" -> Kind.PDF
            extension in setOf("epub", "docx", "zip") -> Kind.ZIP
            extension == "fb2" -> Kind.FB2
            else -> Kind.TEXT
        }
    }

    fun parse(kind: Kind, open: () -> InputStream): ParsedBook = when (kind) {
        Kind.ZIP -> zip(open)
        Kind.FB2 -> fb2(open().use { it.readBytes() })
        Kind.TEXT -> ParsedBook(null, plainText(open().use { it.readBytes() }))
        Kind.PDF -> throw IllegalArgumentException("PDF files are read elsewhere")
    }

    // ---------------------------------------------------------------- plain text

    fun decode(bytes: ByteArray, declared: String? = null): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() || bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())) {
            return String(bytes, Charsets.UTF_16)
        }
        if (declared != null && !declared.equals("utf-8", ignoreCase = true)) {
            try {
                return String(bytes, Charset.forName(declared))
            } catch (e: Exception) {
                // An unknown name: guess below.
            }
        }
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1251")) // the usual encoding of older Bulgarian text files
        }
    }

    fun plainText(bytes: ByteArray): List<Block> {
        val text = decode(bytes)
        val sample = text.take(4000)
        if (sample.count { it < ' ' && it != '\n' && it != '\r' && it != '\t' } > sample.length / 20) {
            throw IOException("този вид файл не се поддържа")
        }
        val lines = text.lines().map { TextCleaner.normalize(it) }
        val filled = lines.filter { it.isNotEmpty() }
        if (filled.isEmpty()) return emptyList()
        val blank = lines.size - filled.size
        val median = filled.map { it.length }.sorted()[filled.size / 2]
        // Text wrapped at a fixed width has its paragraphs separated by empty lines; otherwise a line is a paragraph.
        val wrapped = median < 90 && blank * 12 >= lines.size
        if (!wrapped) return filled.map { Block(it) }
        val blocks = ArrayList<Block>()
        val current = StringBuilder()
        for (line in lines) {
            if (line.isEmpty()) {
                if (current.isNotEmpty()) blocks.add(Block(current.toString()))
                current.setLength(0)
            } else {
                TextCleaner.appendFragment(current, line)
            }
        }
        if (current.isNotEmpty()) blocks.add(Block(current.toString()))
        return blocks
    }

    // ---------------------------------------------------------------- markup (FB2, the XHTML inside EPUB)

    private val entities = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "ndash" to "–", "mdash" to "—",
        "hellip" to "…", "laquo" to "«", "raquo" to "»", "bdquo" to "„", "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘",
        "rsquo" to "’", "shy" to "", "copy" to "©", "deg" to "°",
    )
    private val entity = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")

    fun unescape(s: String): String {
        if ('&' !in s) return s
        return entity.replace(s) { m ->
            val name = m.groupValues[1]
            try {
                when {
                    name.startsWith("#x") || name.startsWith("#X") -> String(Character.toChars(name.substring(2).toInt(16)))
                    name.startsWith("#") -> String(Character.toChars(name.substring(1).toInt()))
                    else -> entities[name] ?: ""
                }
            } catch (e: IllegalArgumentException) {
                ""
            }
        }
    }

    /**
     * Walks through XML or HTML without insisting that it is well formed: text between tags is collected,
     * a tag in [blockTags] ends the paragraph, text inside [headingTags] is a title, [skipTags] are left out whole.
     */
    internal fun markupBlocks(s: String, blockTags: Set<String>, headingTags: Set<String>, skipTags: Set<String>): List<Block> {
        val blocks = ArrayList<Block>()
        val text = StringBuilder()
        var headingDepth = 0
        var wasHeading = false
        fun flush() {
            val t = TextCleaner.normalize(unescape(text.toString()).replace('\n', ' ').replace('\r', ' '))
            if (t.isNotEmpty()) blocks.add(Block(t, heading = wasHeading && t.length <= 200))
            text.setLength(0)
        }
        var i = 0
        while (i < s.length) {
            val lt = s.indexOf('<', i)
            if (lt < 0) {
                text.append(s, i, s.length)
                break
            }
            if (lt > i) {
                if (text.isEmpty()) wasHeading = headingDepth > 0
                text.append(s, i, lt)
            }
            if (s.startsWith("<!--", lt)) {
                i = s.indexOf("-->", lt).let { if (it < 0) s.length else it + 3 }
                continue
            }
            if (s.startsWith("<![CDATA[", lt)) {
                val end = s.indexOf("]]>", lt).let { if (it < 0) s.length else it }
                text.append(s.substring(lt + 9, end).replace("&", "&amp;"))
                i = minOf(s.length, end + 3)
                continue
            }
            val gt = s.indexOf('>', lt)
            if (gt < 0) break
            i = gt + 1
            if (s[lt + 1] == '?' || s[lt + 1] == '!') continue
            val closing = s[lt + 1] == '/'
            var nameEnd = lt + if (closing) 2 else 1
            val nameStart = nameEnd
            while (nameEnd < gt && (s[nameEnd].isLetterOrDigit() || s[nameEnd] == '-' || s[nameEnd] == ':')) nameEnd++
            val name = s.substring(nameStart, nameEnd).lowercase().substringAfterLast(':')
            val selfClosing = s[gt - 1] == '/'
            when {
                name in skipTags && !closing && !selfClosing -> {
                    val end = s.indexOf("</", i).let { from ->
                        var at = from
                        while (at >= 0 && !s.regionMatches(at + 2, name, 0, name.length, ignoreCase = true) &&
                            !s.substring(at + 2, minOf(s.length, at + 40)).substringBefore('>').lowercase().endsWith(":$name")
                        ) {
                            at = s.indexOf("</", at + 2)
                        }
                        at
                    }
                    i = if (end < 0) s.length else s.indexOf('>', end).let { if (it < 0) s.length else it + 1 }
                }
                name in headingTags -> {
                    flush()
                    if (!selfClosing) headingDepth = maxOf(0, headingDepth + if (closing) -1 else 1)
                }
                name in blockTags -> flush()
                name == "br" -> text.append(' ')
            }
        }
        flush()
        return blocks
    }

    private val fb2Blocks = setOf("p", "v", "section", "empty-line", "epigraph", "text-author", "stanza", "cite", "poem", "body", "annotation")
    private val fb2Headings = setOf("title", "subtitle")
    private val fb2Skip = setOf("binary", "description", "stylesheet")
    private val xmlEncoding = Regex("""<\?xml[^>]*encoding\s*=\s*["']([^"']+)["']""")
    private val fb2Title = Regex("""<book-title[^>]*>(.*?)</book-title>""", RegexOption.DOT_MATCHES_ALL)

    fun fb2(bytes: ByteArray): ParsedBook {
        val prolog = String(bytes, 0, minOf(bytes.size, 300), Charsets.ISO_8859_1)
        val text = decode(bytes, xmlEncoding.find(prolog)?.groupValues?.get(1))
        val title = fb2Title.find(text)?.groupValues?.get(1)?.let { TextCleaner.normalize(unescape(it)) }?.takeIf { it.isNotEmpty() }
        return ParsedBook(title, markupBlocks(text, fb2Blocks, fb2Headings, fb2Skip))
    }

    private val htmlBlocks = setOf(
        "p", "div", "li", "blockquote", "tr", "section", "article", "body", "pre", "dt", "dd", "figcaption", "hr", "table", "ul", "ol",
    )
    private val htmlHeadings = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val htmlSkip = setOf("head", "script", "style", "svg", "nav")

    fun html(text: String): List<Block> = markupBlocks(text, htmlBlocks, htmlHeadings, htmlSkip)

    // ---------------------------------------------------------------- zip containers: EPUB, DOCX, zipped FB2

    private const val MAX_ENTRY = 60 * 1024 * 1024
    private val textEntries = setOf("xml", "opf", "xhtml", "html", "htm", "fb2")

    private fun readEntry(zip: ZipInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val n = zip.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > MAX_ENTRY) throw IOException("файлът е твърде голям")
        }
        return out.toByteArray()
    }

    private fun zip(open: () -> InputStream): ParsedBook {
        val files = HashMap<String, ByteArray>()
        ZipInputStream(open().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory && entry.name.substringAfterLast('.', "").lowercase() in textEntries) files[entry.name] = readEntry(zip)
            }
        }
        files["META-INF/container.xml"]?.let { return epub(files, String(it, Charsets.UTF_8), open) }
        files["word/document.xml"]?.let { return ParsedBook(null, docx(String(it, Charsets.UTF_8))) }
        files.entries.firstOrNull { it.key.endsWith(".fb2", ignoreCase = true) }?.let { return fb2(it.value) }
        throw IOException("този вид файл не се поддържа")
    }

    private val attribute = Regex("""([\w:-]+)\s*=\s*("([^"]*)"|'([^']*)')""")
    private fun attributes(tag: String): Map<String, String> =
        attribute.findAll(tag).associate { it.groupValues[1].lowercase() to unescape(it.groupValues[3].ifEmpty { it.groupValues[4] }) }

    private val rootFile = Regex("""<rootfile\b[^>]*>""")
    private val manifestItem = Regex("""<(?:\w+:)?item\b[^>]*>""")
    private val spineItem = Regex("""<(?:\w+:)?itemref\b[^>]*>""")
    private val metaTag = Regex("""<(?:\w+:)?meta\b[^>]*>""")
    private val dcTitle = Regex("""<dc:title[^>]*>(.*?)</dc:title>""", RegexOption.DOT_MATCHES_ALL)

    /** "OEBPS/" + "../Text/a%20b.xhtml#x" -> "Text/a b.xhtml" */
    internal fun resolve(base: String, href: String): String {
        val path = try {
            URLDecoder.decode(href.substringBefore('#').replace("+", "%2B"), "UTF-8")
        } catch (e: IllegalArgumentException) {
            href.substringBefore('#')
        }
        val parts = ArrayList<String>()
        for (part in (base + path).split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts.add(part)
            }
        }
        return parts.joinToString("/")
    }

    private fun epub(files: Map<String, ByteArray>, container: String, open: () -> InputStream): ParsedBook {
        val opfPath = rootFile.find(container)?.let { attributes(it.value)["full-path"] } ?: throw IOException("повреден EPUB файл")
        val opf = files[opfPath]?.let { decode(it) } ?: throw IOException("повреден EPUB файл")
        val base = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val items = manifestItem.findAll(opf).map { attributes(it.value) }.filter { "id" in it && "href" in it }.toList()
        val byId = items.associateBy { it.getValue("id") }
        val blocks = ArrayList<Block>()
        for (ref in spineItem.findAll(opf)) {
            val item = byId[attributes(ref.value)["idref"]] ?: continue
            val bytes = files[resolve(base, item.getValue("href"))] ?: continue
            val prolog = String(bytes, 0, minOf(bytes.size, 300), Charsets.ISO_8859_1)
            blocks.addAll(html(decode(bytes, xmlEncoding.find(prolog)?.groupValues?.get(1))))
        }
        val title = dcTitle.find(opf)?.groupValues?.get(1)?.let { TextCleaner.normalize(unescape(it)) }?.takeIf { it.isNotEmpty() }
        val coverId = metaTag.findAll(opf).map { attributes(it.value) }.firstOrNull { it["name"] == "cover" }?.get("content")
        val coverItem = items.firstOrNull { "cover-image" in it["properties"].orEmpty() } ?: byId[coverId]
        val cover = coverItem?.get("href")?.let { href ->
            val wanted = resolve(base, href)
            try {
                ZipInputStream(open().buffered()).use { zip ->
                    var found: ByteArray? = null
                    while (found == null) {
                        val entry = zip.nextEntry ?: break
                        if (entry.name == wanted) found = readEntry(zip)
                    }
                    found
                }
            } catch (e: IOException) {
                null
            }
        }
        return ParsedBook(title, blocks, cover)
    }

    private val docxParagraph = Regex("""<w:p[ >].*?</w:p>""", RegexOption.DOT_MATCHES_ALL)
    private val docxStyle = Regex("""<w:pStyle\b[^>]*w:val="([^"]+)"""")
    private val docxRun = Regex("""<w:t(?:\s[^>]*)?>(.*?)</w:t>|<w:tab\b[^>]*/>|<w:br\b[^>]*/>|<w:cr\b[^>]*/>""", RegexOption.DOT_MATCHES_ALL)
    private val docxHeadingStyle = Regex("""^(heading|title|subtitle|заглавие)""", RegexOption.IGNORE_CASE)

    fun docx(document: String): List<Block> {
        val blocks = ArrayList<Block>()
        for (p in docxParagraph.findAll(document)) {
            val text = StringBuilder()
            for (run in docxRun.findAll(p.value)) {
                if (run.value.startsWith("<w:t") && !run.value.startsWith("<w:tab")) text.append(unescape(run.groupValues[1])) else text.append(' ')
            }
            val clean = TextCleaner.normalize(text.toString())
            if (clean.isEmpty()) continue
            val style = docxStyle.find(p.value)?.groupValues?.get(1).orEmpty()
            blocks.add(Block(clean, heading = docxHeadingStyle.containsMatchIn(style) && clean.length <= 200))
        }
        return blocks
    }
}
