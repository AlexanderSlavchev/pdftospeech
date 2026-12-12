package bg.pdftospeech.bgmtts

/** Bulgarian numerals in the spoken forms the voice model was trained on. */
internal object Numbers {
    private val ONES = mapOf(
        'm' to listOf("нула", "един", "два", "три", "четири", "пет", "шест", "седем", "осем", "девет"),
        'f' to listOf("нула", "една", "две", "три", "четири", "пет", "шест", "седем", "осем", "девет"),
        'n' to listOf("нула", "едно", "две", "три", "четири", "пет", "шест", "седем", "осем", "девет"),
    )
    private val TEENS = listOf(
        "десет", "единайсет", "дванайсет", "тринайсет", "четиринайсет",
        "петнайсет", "шестнайсет", "седемнайсет", "осемнайсет", "деветнайсет",
    )
    private val TENS = listOf("", "", "двайсет", "трийсет", "четирсет", "педесет", "шейсет", "седемдесет", "осемдесет", "деведесет")
    val HUNDREDS = listOf(
        "", "сто", "двеста", "триста", "четри стотин", "пет стотин",
        "шест стотин", "седем стотин", "осем стотин", "девет стотин",
    )
    private val ORD_ONES = listOf("", "първ", "втор", "трет", "четвърт", "пет", "шест", "седм", "осм", "девет")
    private val ORD_TEENS = listOf(
        "десет", "единайст", "дванайст", "тринайст", "четиринайст",
        "петнайст", "шестнайст", "седемнайст", "осемнайст", "деветнайст",
    )
    private val ORD_END = mapOf("m" to "и", "f" to "а", "n" to "о", "pl" to "и")
    private val ORD_TENS = listOf("", "", "двайсет", "трийсет", "четиридесет", "петдесет", "шейсет", "седемдесет", "осемдесет", "деветдесет")

    /** The largest number read as a quantity; longer digit strings are read digit by digit. */
    const val MAX = 999_999_999_999L

    private fun below1000(n: Int, g: Char): MutableList<String> {
        val h = n / 100
        val rest = n % 100
        val t = rest / 10
        val u = rest % 10
        val parts = mutableListOf<String>()
        if (h != 0) parts.add(HUNDREDS[h])
        if (t == 1) {
            parts.add(TEENS[u])
        } else {
            if (t != 0) parts.add(TENS[t])
            if (u != 0) parts.add(ONES.getValue(g)[u])
        }
        return parts
    }

    private fun join(parts: List<String>): String {
        val p = parts.filter { it.isNotEmpty() }.toMutableList()
        if (p.size > 1) p.add(p.size - 1, "и")
        return p.joinToString(" ")
    }

    fun digits(s: String): String = s.map { ONES.getValue('n')[Character.digit(it, 10).coerceAtLeast(0)] }.joinToString(" ")

    /** Reads a string of digits (spaces already removed) as a cardinal number. */
    fun cardinal(digits: String, g: Char = 'n'): String {
        val n = digits.toLongOrNull()
        return if (n == null || n > MAX) digits(digits) else cardinal(n, g)
    }

    fun cardinal(value: Long, g: Char = 'n'): String {
        var n = value
        if (n == 0L) return "нула"
        if (n < 0) return "минус " + cardinal(-n, g)
        if (n > MAX) return digits(n.toString())
        val groups = mutableListOf<String>()
        for ((size, one, many, gg) in SCALES) {
            val k = (n / size).toInt()
            n %= size
            if (k != 0) groups.add(if (k == 1) one else join(below1000(k, gg)) + " " + many)
        }
        val low = below1000(n.toInt(), g)
        // 1 250 000: "един милион двеста и педесет хиляди" (no second "и")
        if (low.isEmpty() && groups.size > 1 && " и " in groups.last()) return groups.joinToString(" ")
        if (groups.isNotEmpty() && low.size > 1) return (groups + join(low)).joinToString(" ")
        return join(groups + low)
    }

    private data class Scale(val size: Long, val one: String, val many: String, val gender: Char)

    private val SCALES = listOf(
        Scale(1_000_000_000L, "един милиард", "милиарда", 'm'),
        Scale(1_000_000L, "един милион", "милиона", 'm'),
        Scale(1_000L, "хиляда", "хиляди", 'f'),
    )

    private fun ordWord(stem: String, g: String): String =
        if (stem == "трет") mapOf("m" to "трети", "f" to "трета", "n" to "трето", "pl" to "трети").getValue(g)
        else stem + ORD_END.getValue(g)

    /** "90" -> "деветдесет" for forms like "90-те". */
    fun decade(n: Int): String {
        val w = cardinal(n.toLong())
        if (w.endsWith(" стотин")) {
            val before = w.removeSuffix(" стотин")
            val cut = before.lastIndexOf(' ')
            val head = if (cut >= 0) before.substring(0, cut) else ""
            var num = if (cut >= 0) before.substring(cut + 1) else before
            if (num == "четри") num = "четири"
            return (if (head.isNotEmpty()) "$head " else "") + num + "стотин"
        }
        for ((short, long) in listOf("четирсет" to "четиридесет", "педесет" to "петдесет", "деведесет" to "деветдесет")) {
            if (w.endsWith(short)) return w.removeSuffix(short) + long
        }
        return w
    }

    fun ordinal(n: Long, g: String = "m"): String {
        if (n <= 0 || n > 9999) return cardinal(n)
        val th = (n / 1000).toInt()
        val belowThousand = (n % 1000).toInt()
        val h = belowThousand / 100
        val rest = belowThousand % 100
        val t = rest / 10
        val u = rest % 10
        val head = mutableListOf<String>()
        if (th != 0) head.add(if (th == 1) "хиляда" else ONES.getValue('f')[th] + " хиляди")
        if (rest == 0 && h == 0) {
            return (if (th == 1) "" else ONES.getValue('f')[th]) +
                mapOf("m" to "хиляден", "f" to "хилядна", "n" to "хилядно", "pl" to "хилядни").getValue(g)
        }
        if (rest == 0) {
            val stem = listOf("", "стот", "двестот", "тристот", "четиристот", "петстот", "шестстот", "седемстот", "осемстот", "деветстот")[h]
            return join(head + (stem + mapOf("m" to "ен", "f" to "на", "n" to "но", "pl" to "ни").getValue(g)))
        }
        if (h != 0) head.add(HUNDREDS[h])
        val last: String
        if (t == 1) {
            last = ORD_TEENS[u] + ORD_END.getValue(g)
        } else if (u == 0) {
            last = ORD_TENS[t] + ORD_END.getValue(g)
        } else {
            if (t != 0) head.add(TENS[t])
            last = ordWord(ORD_ONES[u], g)
        }
        return join(head + last)
    }

    /** Numbers left inside other tokens ("А4", "v2"): up to 9999 as a number, longer ones digit by digit. */
    fun plainNumber(digitString: String): String {
        val trimmed = digitString.trimStart('0').ifEmpty { "0" }
        val n = trimmed.toLongOrNull()
        if (n == null || n > 9999) return digits(trimmed)
        return cardinal(n, 'n')
    }
}
