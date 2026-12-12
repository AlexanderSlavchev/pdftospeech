package bg.pdftospeech.data

import android.content.Context
import bg.pdftospeech.text.Sentence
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
    }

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

    /** Cached sentences of a book, or null if it has not been extracted yet. */
    fun loadText(uri: String): List<Sentence>? {
        val file = textFile(uri)
        if (!file.exists()) return null
        return file.useLines { lines ->
            lines.mapNotNull { line ->
                val tab = line.indexOf('\t')
                if (tab <= 0) null else Sentence(line.substring(tab + 1), line.substring(0, tab).toIntOrNull() ?: 1)
            }.toList()
        }
    }

    fun saveText(uri: String, sentences: List<Sentence>) {
        val tmp = File(textDir, textFile(uri).name + ".tmp")
        tmp.bufferedWriter().use { w ->
            sentences.forEach { s ->
                w.write(s.page.toString())
                w.write('\t'.code)
                w.write(s.text.replace('\n', ' ').replace('\t', ' '))
                w.write('\n'.code)
            }
        }
        tmp.renameTo(textFile(uri))
    }

    private fun textFile(uri: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest(uri.toByteArray())
        return File(textDir, digest.joinToString("") { "%02x".format(it) } + ".txt")
    }

    private companion object {
        const val KEY_BOOKS = "books"
        const val KEY_RATE = "rate"
        const val KEY_VOICE = "voice"
    }
}
