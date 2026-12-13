package bg.pdftospeech.data

import android.content.Context
import bg.pdftospeech.text.Sentence
import bg.pdftospeech.tts.SpeechStyle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class Book(
    val uri: String,
    val title: String,
    val position: Int = 0,
    val sentenceCount: Int = 0,
    val lastOpened: Long = 0,
    /** "pdf", "scan", "epub"…; empty for books added before formats other than PDF existed. */
    val format: String = "",
    /** Number of the chapter the reader is in (0 before the first title) and how many the book has. */
    val chapter: Int = 0,
    val chapters: Int = 0,
)

/** A place in a book the reader wants to find again. [text] is the sentence there, to find it after the text changes. */
data class Bookmark(val index: Int, val text: String, val note: String = "")

/** Remembers opened books, the reading position in each, and their extracted text. */
class Library(context: Context) {
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val textDir = File(context.filesDir, "books").apply { mkdirs() }
    private val coverDir = File(context.filesDir, "covers").apply { mkdirs() }
    private val ocrRoot = File(context.filesDir, "ocr")
    private val figureRoot = File(context.filesDir, "figures")

    fun books(): List<Book> {
        val array = JSONArray(prefs.getString(KEY_BOOKS, "[]"))
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            Book(
                uri = o.getString("uri"),
                title = o.getString("title"),
                position = o.optInt("position"),
                sentenceCount = o.optInt("count"),
                lastOpened = o.optLong("opened"),
                format = o.optString("format"),
                chapter = o.optInt("chapter"),
                chapters = o.optInt("chapters"),
            )
        }.sortedByDescending { it.lastOpened }
    }

    fun find(uri: String): Book? = books().firstOrNull { it.uri == uri }

    fun save(book: Book) {
        val others = books().filter { it.uri != book.uri }
        write(others + book)
    }

    fun remove(uri: String) {
        write(books().filter { it.uri != uri })
        textFile(uri).delete()
        legacyTextFile(uri).delete()
        oldTextFile(uri).delete()
        prefs.edit().remove(KEY_BOOKMARKS + hash(uri)).apply()
        coverFile(uri).delete()
        ocrDir(uri).deleteRecursively()
        figureDir(uri).deleteRecursively()
    }

    /** Where the recognized text of single pages is kept until the whole book is done. */
    fun ocrDir(uri: String): File = File(ocrRoot, hash(uri))

    /** The illustrations, diagrams and tables of a book, as pictures named in its sentences. */
    fun figureDir(uri: String): File = File(figureRoot, hash(uri))

    /** Picture of the book's first page; exists once it has been drawn. */
    fun coverFile(uri: String): File = File(coverDir, hash(uri) + ".jpg")

    var style: SpeechStyle
        get() = SpeechStyle(
            intonation = prefs.getFloat("style_intonation", 1f),
            pauses = prefs.getFloat("style_pauses", 1f),
            energy = prefs.getFloat("style_energy", 1f),
            pitch = prefs.getFloat("style_pitch", 0f),
            depth = prefs.getFloat("style_depth", 0f),
            tempo = prefs.getFloat("style_tempo", 1f),
        )
        set(value) = prefs.edit()
            .putFloat("style_intonation", value.intonation)
            .putFloat("style_pauses", value.pauses)
            .putFloat("style_energy", value.energy)
            .putFloat("style_pitch", value.pitch)
            .putFloat("style_depth", value.depth)
            .putFloat("style_tempo", value.tempo)
            .apply()

    /** Stress corrections: lower-case word -> position of the stressed vowel in it. */
    var stress: Map<String, Int>
        get() {
            val o = JSONObject(prefs.getString(KEY_STRESS, "{}") ?: "{}")
            return o.keys().asSequence().associateWith { o.getInt(it) }
        }
        set(value) = prefs.edit().putString(KEY_STRESS, JSONObject(value).toString()).apply()

    private fun write(books: List<Book>) {
        val array = JSONArray()
        books.forEach { b ->
            array.put(
                JSONObject()
                    .put("uri", b.uri)
                    .put("title", b.title)
                    .put("position", b.position)
                    .put("count", b.sentenceCount)
                    .put("opened", b.lastOpened)
                    .put("format", b.format)
                    .put("chapter", b.chapter)
                    .put("chapters", b.chapters)
            )
        }
        prefs.edit().putString(KEY_BOOKS, array.toString()).apply()
    }

    var speechRate: Float
        get() = prefs.getFloat(KEY_RATE, 1.0f)
        set(value) = prefs.edit().putFloat(KEY_RATE, value).apply()

    var voiceName: String?
        get() = prefs.getString(KEY_VOICE, null)
        set(value) = prefs.edit().putString(KEY_VOICE, value).apply()

    /** Text size in the reader, in sp. */
    var fontSize: Int
        get() = prefs.getInt(KEY_FONT, 18)
        set(value) = prefs.edit().putInt(KEY_FONT, value).apply()

    /** "system", "light", "dark" or "sepia". */
    var theme: String
        get() = prefs.getString(KEY_THEME, null) ?: "system"
        set(value) = prefs.edit().putString(KEY_THEME, value).apply()

    /** Cached sentences of a book, or null if it has not been extracted yet. One per line: page, flags, text. */
    fun loadText(uri: String): List<Sentence>? {
        val file = textFile(uri)
        if (!file.exists()) return null
        return file.useLines { lines ->
            lines.mapNotNull { line ->
                val parts = line.split('\t', limit = 3)
                if (parts.size < 3) {
                    null
                } else {
                    val flags = parts[1].substringBefore(';')
                    val figures = parts[1].substringAfter(';', "").split(',').filter { it.isNotEmpty() }
                    Sentence(parts[2], parts[0].toIntOrNull() ?: 1, paragraph = 'p' in flags, heading = 'h' in flags, figures = figures, level = flags.firstOrNull { it.isDigit() }?.digitToInt() ?: 0)
                }
            }.toList()
        }
    }

    /**
     * Sentences of a book as versions before 0.4 stored them (without paragraphs and headings), or null.
     * Used to find the reader's place again after the text is extracted anew.
     */
    fun loadLegacyText(uri: String): List<String>? {
        val file = legacyTextFile(uri)
        if (!file.exists()) return null
        return file.useLines { lines ->
            lines.mapNotNull { line -> line.indexOf('\t').takeIf { it > 0 }?.let { line.substring(it + 1) } }.toList()
        }
    }

    /**
     * Forgets the extracted text, so it is built anew the next time the book is opened. The old text is
     * kept aside until then, to find the reader's place and bookmarks in the new one.
     */
    fun deleteText(uri: String) {
        val file = textFile(uri)
        if (file.exists()) file.renameTo(oldTextFile(uri))
    }

    /** Sentences of the text set aside by [deleteText], or null. */
    fun loadOldText(uri: String): List<String>? {
        val file = oldTextFile(uri)
        if (!file.exists()) return null
        return file.useLines { lines -> lines.mapNotNull { it.split('\t', limit = 3).getOrNull(2) }.toList() }
    }

    fun deleteOldText(uri: String) {
        oldTextFile(uri).delete()
    }

    fun bookmarks(uri: String): List<Bookmark> {
        val array = JSONArray(prefs.getString(KEY_BOOKMARKS + hash(uri), "[]"))
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            Bookmark(o.getInt("i"), o.optString("t"), o.optString("n"))
        }.sortedBy { it.index }
    }

    fun saveBookmarks(uri: String, bookmarks: List<Bookmark>) {
        val array = JSONArray()
        bookmarks.forEach { array.put(JSONObject().put("i", it.index).put("t", it.text).put("n", it.note)) }
        prefs.edit().putString(KEY_BOOKMARKS + hash(uri), array.toString()).apply()
    }

    /** "Read X as Y": lower-case word -> what the voice should say instead. */
    var replacements: Map<String, String>
        get() {
            val o = JSONObject(prefs.getString(KEY_REPLACEMENTS, "{}") ?: "{}")
            return o.keys().asSequence().associateWith { o.getString(it) }
        }
        set(value) = prefs.edit().putString(KEY_REPLACEMENTS, JSONObject(value).toString()).apply()

    /** The tips shown at the first start have been seen. */
    var introShown: Boolean
        get() = prefs.getBoolean(KEY_INTRO, false)
        set(value) = prefs.edit().putBoolean(KEY_INTRO, value).apply()

    /** Read titles, speech, lists, notes and captions each in its own way, with the pauses a person would make. */
    var smartReading: Boolean
        get() = prefs.getBoolean("smart_reading", true)
        set(value) = prefs.edit().putBoolean("smart_reading", value).apply()

    /** Read note and chord names (C#, Am7) and ratios (4:1) the way musicians say them. */
    var musicTerms: Boolean
        get() = prefs.getBoolean("music_terms", true)
        set(value) = prefs.edit().putBoolean("music_terms", value).apply()

    fun deleteLegacyText(uri: String) {
        legacyTextFile(uri).delete()
    }

    fun saveText(uri: String, sentences: List<Sentence>) {
        val tmp = File(textDir, textFile(uri).name + ".tmp")
        tmp.bufferedWriter().use { w ->
            sentences.forEach { s ->
                w.write(s.page.toString())
                w.write('\t'.code)
                if (s.paragraph) w.write('p'.code)
                if (s.heading) w.write('h'.code)
                if (s.level in 1..9) w.write('0'.code + s.level)
                if (s.figures.isNotEmpty()) w.write(";" + s.figures.joinToString(","))
                w.write('\t'.code)
                w.write(s.text.replace('\n', ' ').replace('\t', ' '))
                w.write('\n'.code)
            }
        }
        tmp.renameTo(textFile(uri))
    }

    private fun textFile(uri: String): File = File(textDir, hash(uri) + ".v2.txt")

    private fun legacyTextFile(uri: String): File = File(textDir, hash(uri) + ".txt")

    private fun oldTextFile(uri: String): File = File(textDir, hash(uri) + ".old.txt")

    private fun hash(uri: String): String =
        MessageDigest.getInstance("SHA-1").digest(uri.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val KEY_BOOKS = "books"
        const val KEY_RATE = "rate"
        const val KEY_VOICE = "voice"
        const val KEY_FONT = "font"
        const val KEY_STRESS = "stress"
        const val KEY_THEME = "theme"
        const val KEY_BOOKMARKS = "bookmarks_"
        const val KEY_REPLACEMENTS = "replacements"
        const val KEY_INTRO = "intro_shown"
    }
}
