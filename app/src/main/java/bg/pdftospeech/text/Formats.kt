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
/** [level]: for a [heading], its rank as the file gives it (smaller is higher); 0 when the file does not say. */
class Block(val text: String, val heading: Boolean = false, val image: String? = null, val level: Int = 0)

/** Receives the pictures of a book as they are read from its file; a [Block] names the picture shown at its place. */
typealias ImageSink = (name: String, bytes: ByteArray) -> Unit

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

    fun parse(kind: Kind, onImage: ImageSink? = null, open: () -> InputStream): ParsedBook = when (kind) {
        Kind.ZIP -> zip(open, onImage)
        Kind.FB2 -> fb2(open().use { it.readBytes() }, onImage)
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
    internal fun markupBlocks(
        s: String,
        blockTags: Set<String>,
        headingTags: Set<String>,
        skipTags: Set<String>,
        image: ((attributes: Map<String, String>) -> String?)? = null,
    ): List<Block> {
        val blocks = ArrayList<Block>()
        val text = StringBuilder()
        var headingDepth = 0
        var wasHeading = false
        // How deep in nested <section>s we are (FB2), and the rank of the title being read.
        var sections = 0
        var headingLevel = 0
        var wasLevel = 0
        fun flush() {
            val t = TextCleaner.normalize(unescape(text.toString()).replace('\n', ' ').replace('\r', ' '))
            val heading = wasHeading && t.length <= 200
            if (t.isNotEmpty()) blocks.add(Block(t, heading = heading, level = if (heading) wasLevel else 0))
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
                if (text.isEmpty()) {
                    wasHeading = headingDepth > 0
                    wasLevel = headingLevel
                }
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
                    if (!closing && !selfClosing) {
                        headingLevel = when {
                            name.length == 2 && name[0] == 'h' && name[1].isDigit() -> name[1].digitToInt()
                            name == "subtitle" -> sections + 2
                            else -> sections + 1
                        }
                    }
                }
                name == "section" && !selfClosing -> {
                    flush()
                    sections = maxOf(0, sections + if (closing) -1 else 1)
                }
                name in blockTags -> flush()
                name == "br" -> text.append(' ')
                (name == "img" || name == "image") && !closing && image != null -> image(attributes(s.substring(lt, gt + 1)))?.let {
                    flush()
                    blocks.add(Block("", image = it))
                }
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

    private val fb2Binary = Regex("""<binary\b([^>]*)>(.*?)</binary>""", RegexOption.DOT_MATCHES_ALL)
    private val fb2Cover = Regex("""<coverpage>.*?<image\b([^>]*)>""", RegexOption.DOT_MATCHES_ALL)

    /** Hands out names for the pictures a book refers to: "img1.jpg", "img2.png"… in the order they are first met. */
    private class ImageNames {
        val byReference = LinkedHashMap<String, String>()
        fun nameOf(reference: String, extension: String): String = byReference.getOrPut(reference) {
            val ext = extension.lowercase().filter { it.isLetterOrDigit() }.take(4).ifEmpty { "jpg" }
            "img${byReference.size + 1}.$ext"
        }
    }

    private fun href(attributes: Map<String, String>): String? =
        attributes.entries.firstOrNull { it.key == "href" || it.key.endsWith(":href") }?.value

    fun fb2(bytes: ByteArray, onImage: ImageSink? = null): ParsedBook {
        val prolog = String(bytes, 0, minOf(bytes.size, 300), Charsets.ISO_8859_1)
        val text = decode(bytes, xmlEncoding.find(prolog)?.groupValues?.get(1))
        val title = fb2Title.find(text)?.groupValues?.get(1)?.let { TextCleaner.normalize(unescape(it)) }?.takeIf { it.isNotEmpty() }
        // The pictures stand at the end of the file, each under a name the text refers to.
        val types = HashMap<String, String>()
        val binaries = fb2Binary.findAll(text).associate { m ->
            val attributes = attributes("<binary " + m.groupValues[1] + ">")
            val id = attributes["id"].orEmpty()
            types[id] = attributes["content-type"].orEmpty().substringAfter('/', "jpg").replace("jpeg", "jpg")
            id to m.groups[2]!!.range
        }
        fun decodeBinary(id: String): ByteArray? = binaries[id]?.let { range ->
            try {
                java.util.Base64.getMimeDecoder().decode(text.substring(range.first, range.last + 1))
            } catch (e: IllegalArgumentException) {
                null
            }
        }
        val names = ImageNames()
        val blocks = markupBlocks(text, fb2Blocks, fb2Headings, fb2Skip) { attributes ->
            val id = href(attributes)?.removePrefix("#")
            if (onImage == null || id == null || id !in binaries) null else names.nameOf(id, types[id].orEmpty())
        }
        if (onImage != null) for ((id, name) in names.byReference) decodeBinary(id)?.let { onImage(name, it) }
        val cover = fb2Cover.find(text)?.let { href(attributes("<image " + it.groupValues[1] + ">")) }?.removePrefix("#")?.let(::decodeBinary)
        return ParsedBook(title, blocks, cover)
    }

    private val htmlBlocks = setOf(
        "p", "div", "li", "blockquote", "tr", "section", "article", "body", "pre", "dt", "dd", "figcaption", "hr", "table", "ul", "ol",
    )
    private val htmlHeadings = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val htmlSkip = setOf("head", "script", "style", "svg", "nav")

    /** [image] turns the address of a picture in the page into the name it is kept under, or null to leave it out. */
    fun html(text: String, image: ((src: String) -> String?)? = null): List<Block> =
        markupBlocks(text, htmlBlocks, htmlHeadings, htmlSkip, image?.let { f -> { attributes -> attributes["src"]?.let(f) } })

    // ---------------------------------------------------------------- zip containers: EPUB, DOCX, zipped FB2

    private const val MAX_ENTRY = 60 * 1024 * 1024
    private val textEntries = setOf("xml", "opf", "xhtml", "html", "htm", "fb2", "rels")
    private val imageEntries = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")

    /** Reads the files named in [wanted] from the archive, which is gone through once more for them. */
    private fun readEntries(open: () -> InputStream, wanted: Set<String>, each: (name: String, bytes: ByteArray) -> Unit) {
        if (wanted.isEmpty()) return
        try {
            ZipInputStream(open().buffered()).use { zip ->
                var left = wanted.size
                while (left > 0) {
                    val entry = zip.nextEntry ?: break
                    if (entry.name in wanted) {
                        each(entry.name, readEntry(zip))
                        left--
                    }
                }
            }
        } catch (e: IOException) {
            // The text is there; the book is shown without the pictures that could not be read.
        }
    }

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

    private fun zip(open: () -> InputStream, onImage: ImageSink?): ParsedBook {
        val files = HashMap<String, ByteArray>()
        ZipInputStream(open().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory && entry.name.substringAfterLast('.', "").lowercase() in textEntries) files[entry.name] = readEntry(zip)
            }
        }
        files["META-INF/container.xml"]?.let { return epub(files, String(it, Charsets.UTF_8), open, onImage) }
        files["word/document.xml"]?.let { document ->
            val targets = files["word/_rels/document.xml.rels"]?.let { rels ->
                relationship.findAll(String(rels, Charsets.UTF_8)).map { attributes(it.value) }
                    .filter { "id" in it && "target" in it }.associate { it.getValue("id") to resolve("word/", it.getValue("target").removePrefix("/word/")) }
            }.orEmpty()
            val names = ImageNames()
            val blocks = docx(String(document, Charsets.UTF_8)) { id ->
                val target = targets[id]
                val extension = target?.substringAfterLast('.', "").orEmpty().lowercase()
                if (onImage == null || target == null || extension !in imageEntries) null else names.nameOf(target, extension)
            }
            if (onImage != null) readEntries(open, names.byReference.keys) { entry, bytes -> onImage(names.byReference.getValue(entry), bytes) }
            return ParsedBook(null, blocks)
        }
        files.entries.firstOrNull { it.key.endsWith(".fb2", ignoreCase = true) }?.let { return fb2(it.value, onImage) }
        throw IOException("този вид файл не се поддържа")
    }

    private val attribute = Regex("""([\w:-]+)\s*=\s*("([^"]*)"|'([^']*)')""")
    private fun attributes(tag: String): Map<String, String> =
        attribute.findAll(tag).associate { it.groupValues[1].lowercase() to unescape(it.groupValues[3].ifEmpty { it.groupValues[4] }) }

    private val relationship = Regex("""<Relationship\b[^>]*>""")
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

    private fun epub(files: Map<String, ByteArray>, container: String, open: () -> InputStream, onImage: ImageSink?): ParsedBook {
        val opfPath = rootFile.find(container)?.let { attributes(it.value)["full-path"] } ?: throw IOException("повреден EPUB файл")
        val opf = files[opfPath]?.let { decode(it) } ?: throw IOException("повреден EPUB файл")
        val base = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val items = manifestItem.findAll(opf).map { attributes(it.value) }.filter { "id" in it && "href" in it }.toList()
        val byId = items.associateBy { it.getValue("id") }
        val blocks = ArrayList<Block>()
        val names = ImageNames()
        for (ref in spineItem.findAll(opf)) {
            val item = byId[attributes(ref.value)["idref"]] ?: continue
            val path = resolve(base, item.getValue("href"))
            val bytes = files[path] ?: continue
            val folder = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            val prolog = String(bytes, 0, minOf(bytes.size, 300), Charsets.ISO_8859_1)
            blocks.addAll(
                html(decode(bytes, xmlEncoding.find(prolog)?.groupValues?.get(1))) { src ->
                    val extension = src.substringBefore('#').substringBefore('?').substringAfterLast('.', "").lowercase()
                    if (onImage == null || extension !in imageEntries || src.startsWith("data:") || "://" in src) null
                    else names.nameOf(resolve(folder, src), extension)
                }
            )
        }
        val title = dcTitle.find(opf)?.groupValues?.get(1)?.let { TextCleaner.normalize(unescape(it)) }?.takeIf { it.isNotEmpty() }
        val coverId = metaTag.findAll(opf).map { attributes(it.value) }.firstOrNull { it["name"] == "cover" }?.get("content")
        val coverItem = items.firstOrNull { "cover-image" in it["properties"].orEmpty() } ?: byId[coverId]
        val coverPath = coverItem?.get("href")?.let { resolve(base, it) }
        var cover: ByteArray? = null
        readEntries(open, names.byReference.keys + listOfNotNull(coverPath)) { entry, bytes ->
            if (entry == coverPath) cover = bytes
            names.byReference[entry]?.let { onImage?.invoke(it, bytes) }
        }
        return ParsedBook(title, blocks, cover)
    }

    private val docxParagraph = Regex("""<w:p[ >].*?</w:p>""", RegexOption.DOT_MATCHES_ALL)
    private val docxStyle = Regex("""<w:pStyle\b[^>]*w:val="([^"]+)"""")
    private val docxRun = Regex("""<w:t(?:\s[^>]*)?>(.*?)</w:t>|<w:tab\b[^>]*/>|<w:br\b[^>]*/>|<w:cr\b[^>]*/>""", RegexOption.DOT_MATCHES_ALL)
    private val docxHeadingStyle = Regex("""^(heading|title|subtitle|заглавие)""", RegexOption.IGNORE_CASE)

    private val docxPicture = Regex("""\br:embed="([^"]+)"""")

    /** [image] turns the relationship id of a picture into the name it is kept under, or null to leave it out. */
    fun docx(document: String, image: ((id: String) -> String?)? = null): List<Block> {
        val blocks = ArrayList<Block>()
        for (p in docxParagraph.findAll(document)) {
            val text = StringBuilder()
            for (run in docxRun.findAll(p.value)) {
                if (run.value.startsWith("<w:t") && !run.value.startsWith("<w:tab")) text.append(unescape(run.groupValues[1])) else text.append(' ')
            }
            val clean = TextCleaner.normalize(text.toString())
            if (clean.isNotEmpty()) {
                val style = docxStyle.find(p.value)?.groupValues?.get(1).orEmpty()
                val heading = docxHeadingStyle.containsMatchIn(style) && clean.length <= 200
                // "Heading2", "Заглавие 3": the digit is the rank; "Title" stands above them all, "Subtitle" just under it.
                val level = when {
                    !heading -> 0
                    style.startsWith("subtitle", ignoreCase = true) -> 2
                    style.startsWith("title", ignoreCase = true) -> 1
                    else -> (style.lastOrNull { it.isDigit() }?.digitToInt() ?: 1) + 2
                }
                blocks.add(Block(clean, heading = heading, level = level))
            }
            if (image != null) for (picture in docxPicture.findAll(p.value)) image(picture.groupValues[1])?.let { blocks.add(Block("", image = it)) }
        }
        return blocks
    }
}
