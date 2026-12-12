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
)

/** Remembers opened books, the reading position in each, and their extracted text. */
class Library(context: Context) {
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val textDir = File(context.filesDir, "books").apply { mkdirs() }
    private val coverDir = File(context.filesDir, "covers").apply { mkdirs() }
    private val ocrRoot = File(context.filesDir, "ocr")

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
        coverFile(uri).delete()
        ocrDir(uri).deleteRecursively()
    }

    /** Where the recognized text of single pages is kept until the whole book is done. */
    fun ocrDir(uri: String): File = File(ocrRoot, hash(uri))

    /** Picture of the book's first page; exists once it has been drawn. */
    fun coverFile(uri: String): File = File(coverDir, hash(uri) + ".jpg")

    var style: SpeechStyle
        get() = SpeechStyle(
            intonation = prefs.getFloat("style_intonation", 1f),
            pauses = prefs.getFloat("style_pauses", 1f),
            energy = prefs.getFloat("style_energy", 1f),
            pitch = prefs.getFloat("style_pitch", 0f),
        )
        set(value) = prefs.edit()
            .putFloat("style_intonation", value.intonation)
            .putFloat("style_pauses", value.pauses)
            .putFloat("style_energy", value.energy)
            .putFloat("style_pitch", value.pitch)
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
                    Sentence(parts[2], parts[0].toIntOrNull() ?: 1, paragraph = 'p' in parts[1], heading = 'h' in parts[1])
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

    /** Forgets the extracted text, so it is built anew the next time the book is opened. */
    fun deleteText(uri: String) {
        textFile(uri).delete()
    }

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
                w.write('\t'.code)
                w.write(s.text.replace('\n', ' ').replace('\t', ' '))
                w.write('\n'.code)
            }
        }
        tmp.renameTo(textFile(uri))
    }

    private fun textFile(uri: String): File = File(textDir, hash(uri) + ".v2.txt")

    private fun legacyTextFile(uri: String): File = File(textDir, hash(uri) + ".txt")

    private fun hash(uri: String): String =
        MessageDigest.getInstance("SHA-1").digest(uri.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val KEY_BOOKS = "books"
        const val KEY_RATE = "rate"
        const val KEY_VOICE = "voice"
        const val KEY_FONT = "font"
        const val KEY_STRESS = "stress"
        const val KEY_THEME = "theme"
    }
}
