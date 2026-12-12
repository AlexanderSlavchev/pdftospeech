package bg.pdftospeech.bgmtts

/**
 * Regular-expression helpers that give Python's Unicode meaning of `\w`, `\d`, `\s` and `\b`
 * on both the JVM and Android, whose own defaults differ from each other.
 */
internal object PyRe {
    private const val W = "\\p{L}\\p{N}_"
    private const val D = "\\p{Nd}"
    private const val S = " \\t\\n\\u000B\\f\\r\\u001C-\\u001F\\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000"
    private const val BOUNDARY = "(?:(?<=[$W])(?![$W])|(?<![$W])(?=[$W]))"

    /** Compiles a Python-style pattern. */
    fun re(pattern: String, vararg options: RegexOption): Regex = Regex(translate(pattern), options.toSet())

    fun translate(p: String): String {
        val out = StringBuilder(p.length + 32)
        var inClass = false
        var i = 0
        while (i < p.length) {
            val c = p[i]
            if (c == '\\' && i + 1 < p.length) {
                val n = p[i + 1]
                when (n) {
                    'w' -> out.append(if (inClass) W else "[$W]")
                    'W' -> out.append(if (inClass) error("\\W inside a class is not supported") else "[^$W]")
                    'd' -> out.append(if (inClass) D else "[$D]")
                    's' -> out.append(if (inClass) S else "[$S]")
                    'S' -> out.append(if (inClass) error("\\S inside a class is not supported") else "[^$S]")
                    'b' -> out.append(if (inClass) "\\x08" else BOUNDARY)
                    else -> out.append(c).append(n)
                }
                i += 2
                continue
            }
            if (c == '[' && !inClass) {
                inClass = true
            } else if (c == ']' && inClass) {
                inClass = false
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private val whitespace = re("\\s+")

    /** Python's `str.split()`: split on runs of whitespace, no empty strings. */
    fun splitWhitespace(s: String): List<String> = s.split(whitespace).filter { it.isNotEmpty() }

    /** Python's `' '.join(s.split())`. */
    fun collapseWhitespace(s: String): String = splitWhitespace(s).joinToString(" ")

    fun isSpace(c: Char): Boolean = whitespaceChar.matches(c.toString())
    private val whitespaceChar = re("\\s")

    /** Text of [m] group [i], or null when the group did not take part in the match. */
    fun g(m: MatchResult, i: Int): String? = m.groups[i]?.value

    val MatchResult.start: Int get() = range.first
    val MatchResult.end: Int get() = range.last + 1
}
