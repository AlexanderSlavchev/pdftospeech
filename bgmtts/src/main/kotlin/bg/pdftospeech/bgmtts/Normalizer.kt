package bg.pdftospeech.bgmtts

import bg.pdftospeech.bgmtts.PyRe.end
import bg.pdftospeech.bgmtts.PyRe.g
import bg.pdftospeech.bgmtts.PyRe.re
import bg.pdftospeech.bgmtts.PyRe.start

/**
 * Text normalization: numbers, dates, units, abbreviations and acronyms -> Bulgarian words.
 * A Kotlin port of the normalizer of bgmtts 0.3.2 (MIT, see resources/bgmtts/LICENSE).
 */
internal class Normalizer(private val data: BgData) {
    /** Read note and chord names (C#, Am7) and ratios (4:1) the way musicians say them. */
    @Volatile
    var musicTerms: Boolean = true

    private class Unit3(val sing: String, val plur: String, val g: Char)

    // ------------------------------------------------------------------ acronyms and Latin

    private val onsets: Set<String> = (
        "б бд бл бр в вб вг вгл вгн вгр вд вдл вж вз взр вк вкл вл вм вн вп впл впр вр вс всл всм вст вт втв втр вц вч вш " +
            "г гв гл гм гн гр д дв дж дз дл дн др ж жв жл жр з зв здр зл зм зн зр й к кв кл км кн кр кс л м мл мн мр н нр " +
            "п пл пн пр пс пт пч р с сб сбл сбр св свл свр сг сгл сгр сд сдр ск скв скл скр сл см смр сн сп спл спр ср ст " +
            "стр сф сх схв схр сц сч т тв тл тр ф фл фр х хв хвр хл хр ц цв цр ч чл чр ш шв шк шл шм шп щ щр"
        ).split(' ').toSet() + ""

    private val leadingConsonants = Regex("^[^$V]*")
    private val trailingConsonants = Regex("[^$V]*$")
    private val consonantRun = Regex("[^$V]+")
    private val vowelRun = Regex("[$V]{2,}")

    private fun readable(acr: String): Boolean {
        val w = acr.lowercase()
        if (w.length < 3 || w.none { it in V }) return false
        val first = leadingConsonants.find(w)!!.value
        if (first !in onsets || trailingConsonants.find(w)!!.value.length > 2) return false
        if (consonantRun.findAll(w.substring(first.length)).any { it.value.length > 2 }) return false
        if (vowelRun.findAll(w).any { it.value.toSet().size < it.value.length }) return false
        return !(w.length == 3 && w[0] in V && w[1] !in V && w[2] !in V)
    }

    private val threeConsonants = Regex("[^aeiouy\\p{Nd}]{3}")
    private val anyDigit = Regex("\\p{Nd}")

    private fun latinReadable(acr: String): Boolean {
        val w = acr.lowercase()
        return w.length >= 4 && w.count { it in "aeiouy" } >= 2 && !threeConsonants.containsMatchIn(w) && !anyDigit.containsMatchIn(w)
    }

    private val spellLatinRe = Regex("([A-Z]+)(\\p{Nd}*)")

    fun spellLatin(word: String): String {
        val m = spellLatinRe.matchEntire(word) ?: return word.lowercase()
        val letters = m.groupValues[1]
        val digits = m.groupValues[2]
        val names = letters.map { LATIN_LETTER.getValue(it) }.toMutableList()
        if (digits.isEmpty()) {
            val last = names.last()
            if (GRAVE !in last) {
                val v = last.indexOfLast { it in V }
                names[names.size - 1] = last.substring(0, v + 1) + GRAVE + last.substring(v + 1)
            }
        }
        return (names + (if (digits.isNotEmpty()) listOf(Numbers.cardinal(digits, 'm')) else emptyList())).joinToString(" ")
    }

    private fun spellAcronym(word: String): String {
        val names = word.map { LETTER[it] ?: it.lowercase() }.toMutableList()
        val last = names.last()
        val i = last.indexOfLast { it in V }
        if (i >= 0) names[names.size - 1] = last.substring(0, i + 1) + GRAVE + last.substring(i + 1)
        return names.joinToString(" ")
    }

    private fun isWord(w: String): Boolean = w in data.knownWords

    // ------------------------------------------------------------------ Roman numerals

    private val romanFull = Regex(ROMAN_RE)

    private fun romanValue(s: String): Int {
        val v = s.map { ROMAN.getValue(it) }
        var sum = 0
        for (i in v.indices) sum += if (i + 1 < v.size && v[i] < v[i + 1]) -v[i] else v[i]
        return sum
    }

    private fun romanGender(prev: String, next: String): String {
        val p = prev.lowercase()
        val n = next.trim().lowercase()
        if (p in ROMAN_FEM || n in ROMAN_FEM) return "f"
        if (p in ROMAN_NEUT || n in ROMAN_NEUT) return "n"
        if (n.length >= 3 && n.last() in "ая" && !n.startsWith("век")) return "f"
        return "m"
    }

    private val cyrillicX = re("(?<![\\w+])[ХXIV]*Х[ХXIV]*(?![\\w+])")
    private val romanRe = re("((?:[А-Яа-я]+\\s+)?)(?<![\\w+])(?=[IVX])($ROMAN_RE)(?![\\w+])(\\s+[А-Яа-я]+)?")
    private val cyrWord = Regex("[А-Яа-я]+")
    private val nameBefore = re("(?:^|[\\s„“\\\"«(])[А-Я][а-я]+\\s$")
    private val centuryAfter = re("^\\s+(?:век|в\\.)")
    private val latinAcronym = re("(?<![\\w+\\-])(?:[A-Z]{2,6}\\d{0,3}|[A-Z]\\d{1,3}|WiFi)(?![\\w+])")
    private val letterSuffix = re("(?<=[\\u0300а-я])-([A-Z])(?![\\w+])")

    private fun expandLatin(input: String): String {
        var text = cyrillicX.replace(input) { m ->
            val latin = m.value.replace('Х', 'X')
            if (romanFull.matches(latin) && m.value.length >= 2) latin else m.value
        }
        val t1 = text
        text = romanRe.replace(t1) { m ->
            val w = g(m, 2)
            if (w.isNullOrEmpty()) return@replace m.value
            val prev = g(m, 1) ?: ""
            val next = g(m, 3) ?: ""
            val last = cyrWord.findAll(prev).lastOrNull()?.value ?: ""
            val wRange = m.groups[2]!!.range
            if (w.length == 1 && !(
                    nameBefore.containsMatchIn(t1.substring(0, wRange.first)) ||
                        last.lowercase() in ROMAN_UNIT ||
                        next.trim().lowercase() in ROMAN_UNIT ||
                        centuryAfter.containsMatchIn(t1.substring(wRange.last + 1))
                    )
            ) {
                return@replace m.value
            }
            prev + Numbers.ordinal(romanValue(w).toLong(), romanGender(last, next)) + next
        }
        text = latinAcronym.replace(text) { m ->
            val w = m.value
            LATIN_ACRONYMS[w]
                ?: data.acronymsLatin[w]?.takeIf { it.isNotEmpty() }
                ?: if (w in LATIN_CAPS_WORDS || latinReadable(w)) w.lowercase() else spellLatin(w)
        }
        return letterSuffix.replace(text) { m -> " " + spellLatin(m.groupValues[1]) }
    }

    // ------------------------------------------------------------------ numbers with units

    private fun num(s: String): String = s.replace(" ", "").replace(" ", "")

    private val capitalAfter = re("^\\s+[А-ЯA-Z]")

    private fun endDot(m: MatchResult, text: String): String =
        if (m.groupValues[2].endsWith(".") && capitalAfter.containsMatchIn(text.substring(m.end))) "." else ""

    private fun frac(frac: String): String {
        val rest = frac.trimStart('0')
        val parts = MutableList(frac.length - rest.length) { "нула" }
        if (rest.isNotEmpty()) parts.add(Numbers.cardinal(rest, 'n'))
        return parts.joinToString(" ")
    }

    private fun thousands(whole: String, mark: String, frac: String): Boolean =
        mark == "." && frac.length == 3 && whole.length <= 3 && !whole.startsWith("0")

    private val moneyRe = re("(.+)[.,](\\d{2})")
    private val decimalRe = re("(\\d+)([.,])(\\d+)")
    private val dotOrComma = Regex("[.,]")

    private fun withUnit(nTxtIn: String, unit: String): String {
        var nTxt = nTxtIn
        val u = UNIT.getValue(unit)
        val mo = moneyRe.matchEntire(nTxt)
        val cents = CENTS[unit]
        if (cents != null && mo != null && mo.groupValues[2] != "00") {
            val whole = num(mo.groupValues[1])
            val c = mo.groupValues[2].toInt()
            val centsText = "${Numbers.cardinal(c.toLong(), cents.g)} ${if (c == 1) cents.sing else cents.plur}"
            val isZero = whole.all { Character.digit(it, 10) == 0 }
            val isOne = whole.trimStart('0') == "1"
            return if (isZero) centsText else "${Numbers.cardinal(whole, u.g)} ${if (isOne) u.sing else u.plur} и $centsText"
        }
        val dec = decimalRe.matchEntire(nTxt)
        if (dec != null && thousands(dec.groupValues[1], dec.groupValues[2], dec.groupValues[3])) {
            nTxt = dec.groupValues[1] + dec.groupValues[3]
        } else if (dec != null && dec.groupValues[3].trim('0').isEmpty()) {
            nTxt = dec.groupValues[1]
        } else if (',' in nTxt || '.' in nTxt) {
            val cut = dotOrComma.find(nTxt)!!.start
            return "${Numbers.cardinal(num(nTxt.substring(0, cut)), 'n')} цяло и ${frac(nTxt.substring(cut + 1))} ${u.plur}"
        }
        val n = num(nTxt)
        val isOne = n.trimStart('0') == "1"
        if (unit == "млн." || unit == "млрд.") return "${Numbers.cardinal(n, 'm')} ${if (isOne) u.sing else u.plur}"
        return "${Numbers.cardinal(n, u.g)} ${if (isOne) u.sing else u.plur}"
    }

    private fun mins(mi: Int): String = if (mi == 1) " минута" else " минути"

    private fun date(d: String, m: String, y: String?): String {
        var out = "${Numbers.ordinal(d.toLong(), "m")} ${MONTHS[m.toInt() - 1]}"
        if (!y.isNullOrEmpty()) out += " ${Numbers.ordinal(y.toLong(), "f")} година"
        return out
    }

    // ------------------------------------------------------------------ phone numbers, "+"

    private val phoneRe = re("(?<![\\w+])(\\+359|0\\d{1,3})((?:[ \\u00a0\\-/]\\d{2,4}){1,4})(?![\\w])|(?<![\\w+])(0[89]\\d{8})(?!\\w)")
    private val phoneSeparator = Regex("[ \\u00a0\\-/]")

    private fun phoneGroup(group: String): String {
        val rest = group.trimStart('0')
        val parts = MutableList(group.length - rest.length) { "нула" }
        if (rest.isNotEmpty()) parts.add(Numbers.cardinal(rest, 'n'))
        return parts.joinToString(" ")
    }

    private fun phone(m: MatchResult): String {
        val whole = g(m, 3)
        val groups: List<String>
        if (!whole.isNullOrEmpty()) {
            groups = listOf(whole.substring(0, 4), whole.substring(4, 7), whole.substring(7))
        } else {
            groups = listOf(m.groupValues[1]) + m.groupValues[2].trim(' ', ' ', '-', '/').split(phoneSeparator)
            if (groups.filter { !it.startsWith("+") }.sumOf { it.length } < 8) return m.value
        }
        return groups.joinToString(", ") { part ->
            if (part.startsWith("+")) "плюс " + Numbers.cardinal(part.substring(1), 'n') else phoneGroup(part)
        }
    }

    private val backtick = Regex("`(?=[$CYR_V])")
    private val plusSign = Regex("\\+")
    private val wordOrPlus = re("[\\w+]")
    private val cyrChar = Regex("[$CYR]")

    private fun plus(input: String): String {
        val text = backtick.replace(input) { "+" }
        return plusSign.replace(text) { m ->
            val a = if (m.start > 0) text.substring(m.start - 1, m.start) else ""
            val b = if (m.end < text.length) text.substring(m.end, m.end + 1) else ""
            if (b.isNotEmpty() && b[0] in CYR_V && (a.isEmpty() || !wordOrPlus.matches(a) || cyrChar.matches(a))) {
                "+"
            } else if (cyrChar.matches(a) || cyrChar.matches(b)) {
                ""
            } else {
                " плюс "
            }
        }
    }

    // ------------------------------------------------------------------ the main pass

    private val months = MONTHS.joinToString("|")
    private val yearRe = "(1\\d{3}|20\\d{2})"
    private val unitAlt = UNIT.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
    private val aloneAlt = UNIT_ALONE.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
    private val ic = RegexOption.IGNORE_CASE

    private val equals = re("\\s*=\\s*")
    private val at = re("\\s*@\\s*")
    private val hash = Regex("#")
    private val dateRe = re("\\b(\\d{1,2})\\.(\\d{1,2})\\.(\\d{4})(?:\\s?(?:г\\.|год\\.))?")
    private val romanDateRe = re("\\b(\\d{1,2})\\.([IVXХ]{1,4})\\.(\\d{4})(?:\\s?(?:г\\.|год\\.))?")
    private val dayMonthRe = re("\\b(\\d{1,2})\\s+($months)(?:\\s+(\\d{4})(?:\\s?(?:г\\.|година))?)?")
    private val yearRangeRe = re("\\b$yearRe(\\s*(?:-|–|—|и|или|до)\\s*)$yearRe\\s?(?:г\\.|год\\.)", ic)
    private val yearsRangeRe = re("\\b(годин(?:и|ите)\\s+)$yearRe(\\s*(?:-|–|—|и|или|до)\\s*)$yearRe\\b", ic)
    private val yearDotRe = re("\\b(\\d{3,4})\\s?г\\.")
    private val yearWordRe = re("\\b(\\d{3,4})(\\s+година)")
    private val wordYearRe = re("\\b(годин(?:а|ата|и|ите)\\s+)(\\d{3,4})\\b", ic)
    private val prepYearRe = re("\\b((?:през|в|във|от|до|след|преди|около|към|между)\\s+)(1\\d{3}|20\\d{2})(?=\\s*(?:[.,;:!?)\\]»“”—–]|$))", ic)
    private val prezYearRe = re(
        "\\b(през\\s+)(1\\d{3}|20\\d{2})\\b(?!-)(?!\\s*(?:%|души|човека|души|километра|метра|лв|лева|евро|долара|години|часа|дни|пъти))",
        ic,
    )
    private val decadeRe = re("\\b(\\d{2,4})-те\\b")
    private val clockRe = re("\\b(\\d{1,2}):(\\d{2})(?:\\s?ч\\.)?")
    private val timeRe = re("(?<![\\w.,])(\\d{1,2})[.,](\\d{2})(\\s?ч\\.|\\s+час(?:а|ът)\\b)")
    private val ordRe = re("\\b(\\d+)-(ният|ния|ти|ви|ри|ми|ия|ият|я|ят|ра|та|ва|ма|во|то|мо|ро|ен|на|но|ни|и|а|о)\\b")
    private val unitRe = re("(?<![\\w.,])((?:$NUM)(?:[.,]\\d+)?)\\s?($unitAlt)(?=[\\s.,;:!?)/]|$)")
    private val currencyRe = re("(?<![\\w.,])(€|\\$)\\s?((?:$NUM)(?:[.,]\\d+)?)")
    private val aloneRe = re("(?:(/)\\s?|(?<![\\w.,]))($aloneAlt)(?=[\\s.,;:!?)/]|$)")
    private val forBefore = re("(?:^|\\s)[НнЗз]а\\s+$")
    private val decRe = re("(?<![\\w.,])($NUM)([.,])(\\d+)\\b(?![.,]\\d)")
    private val onBefore = re("(?:^|\\s)на\\s+$", ic)
    private val plainNumRe = re("(?<![\\w.,])($NUM)(?![\\w])")
    private val abbreviations: List<Pair<Regex, String>> = ABBR.map { (pattern, replacement) -> re(pattern) to replacement }
    private val scaleCurrencyRe = re("\\b(милиона|милиарда|хиляди|милион|милиард|хиляда)\\s?(лв\\.|лв\\b|€|\\$)")
    private val bgAcronym = re("(?<![\\w+\\u0300\\u0301])[А-ЯЍ]{2,6}(?![\\w+\\u0300\\u0301])")

    private fun ord(n: String, g: String): String = Numbers.ordinal(n.toLongOrNull() ?: Long.MAX_VALUE, g)

    private fun expandBg(input: String): String {
        var text = phoneRe.replace(input) { phone(it) }
        text = plus(text)
        text = equals.replace(text) { " равно " }
        text = at.replace(text) { " кльомба " }
        text = hash.replace(text) { " диез " }
        text = dateRe.replace(text) { m ->
            if (m.groupValues[2].toInt() in 1..12) date(m.groupValues[1], m.groupValues[2], m.groupValues[3]) else m.value
        }
        text = romanDateRe.replace(text) { m ->
            val mon = m.groupValues[2].replace('Х', 'X')
            if (!romanFull.matches(mon) || romanValue(mon) !in 1..12) m.value
            else date(m.groupValues[1], romanValue(mon).toString(), m.groupValues[3])
        }
        text = dayMonthRe.replace(text) { m ->
            val year = g(m, 3)
            "${ord(m.groupValues[1], "m")} ${m.groupValues[2]}" + (if (!year.isNullOrEmpty()) " ${ord(year, "f")} година" else "")
        }
        text = yearRangeRe.replace(text) { m -> "${ord(m.groupValues[1], "f")}${m.groupValues[2]}${ord(m.groupValues[3], "f")} година" }
        text = yearsRangeRe.replace(text) { m ->
            m.groupValues[1] + ord(m.groupValues[2], "f") + m.groupValues[3] + ord(m.groupValues[4], "f")
        }
        text = yearDotRe.replace(text) { m -> "${ord(m.groupValues[1], "f")} година" }
        text = yearWordRe.replace(text) { m -> ord(m.groupValues[1], "f") + m.groupValues[2] }
        text = wordYearRe.replace(text) { m -> m.groupValues[1] + ord(m.groupValues[2], "f") }
        text = prepYearRe.replace(text) { m -> m.groupValues[1] + ord(m.groupValues[2], "f") }
        text = prezYearRe.replace(text) { m -> m.groupValues[1] + ord(m.groupValues[2], "f") }
        text = decadeRe.replace(text) { m -> Numbers.decade(m.groupValues[1].toInt()) + "те" }

        var t = text
        text = clockRe.replace(t) { m ->
            val hours = m.groupValues[1].toLong()
            val minutes = m.groupValues[2].toInt()
            val withHour = m.value.endsWith("ч.")
            Numbers.cardinal(hours, 'm') + (if (withHour) " часа" else "") +
                (if (minutes != 0) " и " + Numbers.cardinal(minutes.toLong(), 'f') + (if (withHour) mins(minutes) else "") else "") +
                (if (withHour && capitalAfter.containsMatchIn(t.substring(m.end))) "." else "")
        }
        t = text
        text = timeRe.replace(t) { m ->
            val h = m.groupValues[1].toInt()
            val mi = m.groupValues[2].toInt()
            val tail = m.groupValues[3]
            if (h > 24 || mi > 59) {
                m.value
            } else if (!tail.endsWith("ч.")) {
                Numbers.cardinal(h.toLong(), 'm') + (if (mi != 0) " и " + Numbers.cardinal(mi.toLong(), 'f') else "") + tail
            } else {
                Numbers.cardinal(h.toLong(), 'm') + " часа" +
                    (if (mi != 0) " и " + Numbers.cardinal(mi.toLong(), 'f') + mins(mi) else "") +
                    (if (capitalAfter.containsMatchIn(t.substring(m.end))) "." else "")
            }
        }
        text = ordRe.replace(text) { m ->
            val suffix = m.groupValues[2]
            val n = m.groupValues[1]
            if (suffix == "ния" || suffix == "ният") {
                ord(n, "pl") + suffix.substring(2)
            } else {
                val gender = ORD_GENDER[suffix] ?: "m"
                ord(n, gender) + when (suffix) {
                    "ия", "я" -> "я"
                    "ият", "ят" -> "ят"
                    else -> ""
                }
            }
        }
        t = text
        text = unitRe.replace(t) { m -> withUnit(m.groupValues[1], m.groupValues[2]) + endDot(m, t) }
        text = currencyRe.replace(text) { m -> withUnit(m.groupValues[2], m.groupValues[1]) }
        t = text
        text = aloneRe.replace(t) { m ->
            val (sing, plur) = UNIT_ALONE.getValue(m.groupValues[2])
            if (!g(m, 1).isNullOrEmpty()) {
                " на " + sing + endDot(m, t)
            } else {
                (if (forBefore.containsMatchIn(t.substring(0, m.start))) sing else plur) + endDot(m, t)
            }
        }
        t = text
        text = decRe.replace(t) { m ->
            val whole = m.groupValues[1]
            val mark = m.groupValues[2]
            val fraction = m.groupValues[3]
            if (mark == "." && whole.length <= 2 && fraction.length <= 2 && whole.toInt() in 1..31 && fraction.toInt() in 1..12 &&
                t.startsWith(".", m.end) && onBefore.containsMatchIn(t.substring(0, m.start))
            ) {
                m.value
            } else if (thousands(whole, mark, fraction)) {
                Numbers.cardinal(whole + fraction, 'n')
            } else {
                "${Numbers.cardinal(num(whole))} цяло и ${frac(fraction)}"
            }
        }
        text = plainNumRe.replace(text) { m -> Numbers.cardinal(num(m.groupValues[1]), 'n') }
        for ((pattern, replacement) in abbreviations) text = pattern.replace(text) { replacement }
        t = text
        text = scaleCurrencyRe.replace(t) { m ->
            val currency = m.groupValues[2]
            m.groupValues[1] + " " + (if (currency == "$") "долара" else if (currency == "€") "евро" else "лева") +
                (if (currency == "лв." && capitalAfter.containsMatchIn(t.substring(m.end))) "." else "")
        }
        text = expandLatin(text)
        text = bgAcronym.replace(text) { m ->
            val w = m.value
            data.acronymsBg[w]?.takeIf { it.isNotEmpty() }
                ?: if (w.length >= 4 && isWord(w.lowercase())) w.lowercase()
                else if (readable(w)) w.lowercase() else spellAcronym(w)
        }
        return text
    }

    // ------------------------------------------------------------------ spoken numerals, compounds

    private val spokenRe = re(
        "\\b(" + data.spoken.keys.sortedByDescending { it.length }.joinToString("|") + ")\\b",
        RegexOption.IGNORE_CASE,
    )

    private fun spokenNumbers(text: String): String = spokenRe.replace(text) { m ->
        val word = m.value
        val rep = data.spoken[word.lowercase()] ?: return@replace word
        if (word.length > 1 && isUpper(word)) rep.uppercase()
        else if (word[0].isUpperCase()) rep.substring(0, 1).uppercase() + rep.substring(1) else rep
    }

    private fun isUpper(s: String): Boolean = s.any { it.isUpperCase() } && s.none { it.isLowerCase() }

    private val compoundRe = Regex("(?<![\\u0400-\\u04ff\\u0300\\u0301+])[а-я]{7,}(?![\\u0400-\\u04ff\\u0300\\u0301+])")

    private fun twoSyllables(w: String): Boolean = w.count { it in V } >= 2

    private fun adjectiveO(a: String): Boolean =
        a.last() == 'о' && a.length >= 4 && isWord(a) &&
            isWord(if (a[a.length - 2] == 'ь') a.dropLast(2) + "я" else a.dropLast(1) + "а")

    private fun splitCompound(w: String): String {
        if (isWord(w)) return w
        for (i in w.length - 4 downTo 3) {
            val a = w.substring(0, i)
            val b = w.substring(i)
            if (a.last() !in "ое" || !twoSyllables(a) || !twoSyllables(b)) continue
            if ((b.length == 4 && a.length < 5) || b == "тата") continue
            if ((a in COMPOUND_FIRST || adjectiveO(a)) && isWord(b)) return "$a $b"
        }
        return w
    }

    // ------------------------------------------------------------------ public API

    private val alnum = Regex("[\\p{L}\\p{N}]")
    private val symbolToken = re("\\.\\.\\.|\\S")

    /** A text that is only symbols or one letter is read by the names of the symbols; null for ordinary text. */
    fun aloneText(text: String): String? {
        val s = text.trim { PyRe.isSpace(it) }
        if (s.isEmpty()) return null
        if (!alnum.containsMatchIn(s)) {
            val names = symbolToken.findAll(s).mapNotNull { SYMBOL_NAME[it.value] }.toList()
            return if (names.isNotEmpty()) names.joinToString(" ") else null
        }
        val core = s.trim { it in ".,!?…:;\"'„“”«»()[] " }
        if (core.length == 1 && core[0].isLetter()) {
            val up = core.uppercase()
            if (up.length == 1) {
                LETTER[up[0]]?.let { return it }
                LATIN_LETTER[up[0]]?.let { return it }
            }
        }
        return null
    }

    private val enTag = Regex("\\[en\\].*?\\[/en\\]", RegexOption.DOT_MATCHES_ALL)

    /** Expands everything that is not a plain word; text inside [en]…[/en] is left alone. */
    fun expand(text: String): String {
        val out = StringBuilder()
        var last = 0
        for (m in enTag.findAll(text)) {
            out.append(expandPart(text.substring(last, m.start)))
            out.append(m.value)
            last = m.end
        }
        out.append(expandPart(text.substring(last)))
        return out.toString()
    }

    private fun expandPart(p: String): String {
        if (p.startsWith("[en]")) return p
        val terms = AudioTerms.expand(p, musicTerms)
        return spokenNumbers(expandBg(compoundRe.replace(terms) { splitCompound(it.value) }))
    }

    companion object {
        const val GRAVE = '̀'
        private const val V = "аеиоуъюя"
        private const val CYR = "А-Яа-яЀ-ЏѐѝЍ"
        private const val CYR_V = "аеиоуъюяАЕИОУЪЮЯ"
        private const val ROMAN_RE = "X{0,3}(?:IX|IV|V?I{0,3})"
        private const val NUM = "\\d{1,3}(?:[ \\u00a0]\\d{3})+|\\d+"

        val LETTER: Map<Char, String> = mapOf(
            'А' to "а", 'Б' to "бе", 'В' to "ве", 'Г' to "ге", 'Д' to "де", 'Е' to "е", 'Ж' to "же", 'З' to "зе", 'И' to "и",
            'Й' to "й", 'К' to "ка", 'Л' to "ле", 'М' to "ме", 'Н' to "не", 'О' to "о", 'П' to "пе", 'Р' to "ре", 'С' to "се",
            'Т' to "те", 'У' to "у", 'Ф' to "фе", 'Х' to "ха", 'Ц' to "це", 'Ч' to "че", 'Ш' to "ше", 'Щ' to "ще", 'Ъ' to "ъ",
            'Ю' to "ю", 'Я' to "я",
        )
        val LATIN_LETTER: Map<Char, String> = mapOf(
            'A' to "ей", 'B' to "би", 'C' to "си", 'D' to "ди", 'E' to "и", 'F' to "еф", 'G' to "джи", 'H' to "ейч", 'I' to "ай",
            'J' to "джей", 'K' to "кей", 'L' to "ел", 'M' to "ем", 'N' to "ен", 'O' to "о", 'P' to "пи", 'Q' to "кю", 'R' to "ар",
            'S' to "ес", 'T' to "ти", 'U' to "ю", 'V' to "ви", 'W' to "да̀бълю", 'X' to "екс", 'Y' to "уа̀й", 'Z' to "зет",
        )
        private val LATIN_ACRONYMS = mapOf(
            "OK" to "окѐй",
            // Read as words by the people who use them, not letter by letter.
            "WAV" to "уе\u0300йв", "FLAC" to "флак", "DAW" to "да\u0300у", "LUFS" to "луфс", "AIFF" to "ейф", "OGG" to "ог",
            "DAC" to "дак", "MIDI" to "ми\u0300ди", "DJ" to "дидже\u0300й", "MP3" to "ем пе три", "MP4" to "ем пе че\u0300тири",
            "FX" to "ефе\u0300кти", "ASIO" to "а\u0300зио", "SMPTE" to "си\u0300мпти",
        )
        private val LATIN_CAPS_WORDS = setOf(
            "STOP", "SALE", "HELP", "WOW", "LOVE", "GAME", "OVER", "FREE", "OPEN", "CLOSED", "EXIT", "BOSS", "PUSH", "PULL",
            "YES", "NEW", "HELLO", "THE", "END", "SORRY", "PLEASE", "POLICE", "TAXI", "HOTEL",
        )
        private val ROMAN = mapOf('I' to 1, 'V' to 5, 'X' to 10)
        private val ROMAN_FEM = setOf("глава", "част", "книга", "серия", "песен", "сцена", "картина", "точка", "година", "световна", "олимпиада")
        private val ROMAN_NEUT = setOf("действие", "издание", "поле", "ниво", "място")
        private val ROMAN_UNIT = setOf("глава", "част", "том", "книга", "клас", "действие", "песен", "раздел")

        private val ABBR: List<Pair<String, String>> = listOf(
            "\\bт\\.\\s?е\\." to "тоест", "\\bт\\.\\s?нар\\." to "така наречен", "\\bи\\s?т\\.\\s?н\\." to "и така нататък",
            "\\bи\\s?др\\." to "и други", "\\bпр\\.\\s?н\\.\\s?е\\." to "преди новата ера", "\\bсл\\.\\s?Хр\\." to "след Христа",
            "\\bпр\\.\\s?Хр\\." to "преди Христа", "\\b[дД]-р\\b" to "доктор", "\\bпроф\\." to "професор", "\\bдоц\\." to "доцент",
            "\\bинж\\." to "инженер", "\\bул\\." to "улица", "\\bбул\\." to "булевард", "\\bгр\\." to "град",
            "\\bс\\.(?=\\s+[А-Я])" to "село", "\\bобл\\." to "област", "\\bмлн\\." to "милиона", "\\bмлрд\\." to "милиарда",
            "\\bхил\\." to "хиляди", "\\bвкл\\." to "включително", "\\bнапр\\." to "например", "\\bстр\\." to "страница",
            "\\bчл\\." to "член", "\\bал\\." to "алинея", "\\bет\\.(?=\\s)" to "етаж", "\\bап\\.(?=\\s)" to "апартамент",
            "\\bбл\\.(?=\\s)" to "блок", "\\bвх\\.(?=\\s)" to "вход", "№\\s?" to "номер ",
        )

        private val M2 = Unit3("квадратен метър", "квадратни метра", 'm')
        private val KM2 = Unit3("квадратен километър", "квадратни километра", 'm')
        private val CM2 = Unit3("квадратен сантиметър", "квадратни сантиметра", 'm')
        private val M3 = Unit3("кубичен метър", "кубични метра", 'm')
        private val CM3 = Unit3("кубичен сантиметър", "кубични сантиметра", 'm')
        private val KMH = Unit3("километър в час", "километра в час", 'm')
        private val HZ = Unit3("херц", "херца", 'm')
        private val KHZ = Unit3("килохерц", "килохерца", 'm')
        private val DB = Unit3("децибел", "децибела", 'm')
        private val MSEC = Unit3("милисекунда", "милисекунди", 'f')
        private val MS = Unit3("метър в секунда", "метра в секунда", 'm')
        private val GR = Unit3("грам", "грама", 'm')
        private val KW = Unit3("киловат", "киловата", 'm')
        private val KWH = Unit3("киловатчас", "киловатчаса", 'm')

        /** Insertion order matters: units of equal length are tried in this order. */
        private val UNIT: Map<String, Unit3> = linkedMapOf(
            "%" to Unit3("процент", "процента", 'm'), "лв." to Unit3("лев", "лева", 'm'), "лв" to Unit3("лев", "лева", 'm'),
            "€" to Unit3("евро", "евро", 'n'), "евро" to Unit3("евро", "евро", 'n'), "$" to Unit3("долар", "долара", 'm'),
            "км" to Unit3("километър", "километра", 'm'), "кг" to Unit3("килограм", "килограма", 'm'),
            "м" to Unit3("метър", "метра", 'm'), "см" to Unit3("сантиметър", "сантиметра", 'm'),
            "мм" to Unit3("милиметър", "милиметра", 'm'), "г." to Unit3("година", "години", 'f'),
            "ч." to Unit3("часа", "часа", 'm'), "мин." to Unit3("минута", "минути", 'f'),
            "°C" to Unit3("градус", "градуса", 'm'), "°" to Unit3("градус", "градуса", 'm'),
            "млн." to Unit3("милион", "милиона", 'm'), "млрд." to Unit3("милиард", "милиарда", 'm'),
            "м²" to M2, "м2" to M2, "кв. м." to M2, "кв.м." to M2, "кв. м" to M2, "кв.м" to M2,
            "км²" to KM2, "км2" to KM2, "кв. км" to KM2, "кв.км" to KM2, "см²" to CM2, "см2" to CM2,
            "м³" to M3, "м3" to M3, "куб. м" to M3, "куб.м" to M3, "см³" to CM3, "см3" to CM3,
            "км/ч" to KMH, "km/h" to KMH, "м/с" to MS, "м/сек" to MS,
            "л" to Unit3("литър", "литра", 'm'), "мл" to Unit3("милилитър", "милилитра", 'm'),
            "гр." to GR, "гр" to GR, "мг" to Unit3("милиграм", "милиграма", 'm'),
            "ха" to Unit3("хектар", "хектара", 'm'), "дка" to Unit3("декар", "декара", 'm'),
            "кВт" to KW, "kW" to KW, "кВтч" to KWH, "kWh" to KWH, "сек." to Unit3("секунда", "секунди", 'f'),
            // Sound: AudioTerms brings every spelling of these to the one written here.
            "Hz" to HZ, "kHz" to KHZ, "MHz" to Unit3("мегахерц", "мегахерца", 'm'), "GHz" to Unit3("гигахерц", "гигахерца", 'm'),
            "dB" to DB, "dBFS" to Unit3("децибел фул скейл", "децибела фул скейл", 'm'),
            "dBTP" to Unit3("децибел тру пийк", "децибела тру пийк", 'm'),
            "dBu" to Unit3("ди би ю", "ди би ю", 'n'), "dBV" to Unit3("ди би ви", "ди би ви", 'n'),
            "dBA" to Unit3("децибел А", "децибела А", 'm'), "LUFS" to Unit3("луфс", "луфс", 'm'),
            "BPM" to Unit3("удар в минута", "удара в минута", 'm'), "ms" to MSEC, "bit" to Unit3("бит", "бита", 'm'),
            "kbps" to Unit3("килобит в секунда", "килобита в секунда", 'm'),
            "Mbps" to Unit3("мегабит в секунда", "мегабита в секунда", 'm'),
            "Ω" to Unit3("ом", "ома", 'm'), "kΩ" to Unit3("килоом", "килоома", 'm'),
            "mV" to Unit3("миливолт", "миливолта", 'm'), "mW" to Unit3("миливат", "миливата", 'm'),
        )

        /** Unit written without a number -> (singular, plural). */
        private val UNIT_ALONE: Map<String, Pair<String, String>> = linkedMapOf<String, Pair<String, String>>().apply {
            val groups = listOf(
                "квадратни метри" to listOf("м²", "м2", "кв. м.", "кв.м.", "кв. м", "кв.м"),
                "квадратни километри" to listOf("км²", "км2", "кв. км", "кв.км"),
                "квадратни сантиметри" to listOf("см²", "см2"),
                "кубични метри" to listOf("м³", "м3", "куб. м", "куб.м"),
                "кубични сантиметри" to listOf("см³", "см3"),
                "километри в час" to listOf("км/ч", "km/h"),
                "метри в секунда" to listOf("м/с", "м/сек"),
                "киловати" to listOf("кВт", "kW"),
                "киловатчаса" to listOf("кВтч", "kWh"),
                "херци" to listOf("Hz"), "килохерци" to listOf("kHz"), "децибели" to listOf("dB"), "милисекунди" to listOf("ms"),
            )
            for ((plural, units) in groups) for (u in units) put(u, UNIT.getValue(u).sing to plural)
        }

        private val CENTS: Map<String, Unit3> = mapOf(
            "лв." to Unit3("стотинка", "стотинки", 'f'), "лв" to Unit3("стотинка", "стотинки", 'f'),
            "€" to Unit3("цент", "цента", 'm'), "евро" to Unit3("цент", "цента", 'm'), "$" to Unit3("цент", "цента", 'm'),
        )

        private val MONTHS = listOf(
            "януари", "февруари", "март", "април", "май", "юни", "юли", "август", "септември", "октомври", "ноември", "декември",
        )

        private val ORD_GENDER = mapOf(
            "ра" to "f", "та" to "f", "ва" to "f", "ма" to "f", "а" to "f", "на" to "f",
            "во" to "n", "то" to "n", "мо" to "n", "ро" to "n", "о" to "n", "но" to "n", "ни" to "pl",
        )

        private val COMPOUND_FIRST: Set<String> = (
            "много малко няколко добре после радио видео аудио фото кино авто био еко евро аеро гео термо теле турбо техно " +
                "вице хидро електро микро макро нано мото моно стерео метео агро ретро псевдо крипто"
            ).split(' ').toSet()

        private val SYMBOL_NAME: Map<String, String> = mapOf(
            "..." to "многоточие", "…" to "многоточие", "." to "точка", "," to "запетая", ":" to "двоеточие",
            ";" to "точка и запетая", "!" to "удивителна", "?" to "въпросителна", "-" to "тире", "–" to "тире", "—" to "тире",
            "(" to "отваряща скоба", ")" to "затваряща скоба", "[" to "отваряща квадратна скоба",
            "]" to "затваряща квадратна скоба", "{" to "отваряща фигурна скоба", "}" to "затваряща фигурна скоба",
            "\"" to "кавички", "„" to "кавички", "“" to "кавички", "”" to "кавички", "«" to "кавички", "»" to "кавички",
            "'" to "апостроф", "/" to "наклонена черта", "\\" to "обратна наклонена черта", "|" to "вертикална черта",
            "*" to "звездичка", "&" to "амперсанд", "%" to "процент", "+" to "плюс", "=" to "равно", "#" to "диез",
            "@" to "кльомба", "_" to "долна черта", "~" to "тилда", "$" to "долар", "€" to "евро", "<" to "по-малко",
            ">" to "по-голямо", "§" to "параграф", "№" to "номер", "°" to "градус",
        )
    }
}
