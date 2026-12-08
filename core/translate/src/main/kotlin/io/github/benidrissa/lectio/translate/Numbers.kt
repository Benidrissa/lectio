package io.github.benidrissa.lectio.translate

/**
 * The numbers of a text, by value, so that two languages that write the same number differently are found equal: "3,5" and "3.5",
 * "1 000" and "1,000", "XIXe siècle" and "19th century", "le 2e étage" and "the second floor", "vingt-deux" and "22", "3 p.m." and
 * "15 h". What cannot be told stays a doubt (see [Verdict]) rather than a failure.
 */
internal class Num(
    /** The values this number may be written as: one, or two when the text does not say (a "3 p.m." is 15 or 3 on a 12-hour clock). */
    val alts: Set<String>,
    /** True when it was spelled out in words ("trois", "second"), not written in figures. */
    val word: Boolean,
)

/** What comparing the numbers of a source and of its translation comes to. */
internal enum class NumberVerdict { SAME, DOUBT, DIFFERENT }

internal object Numbers {
    // ---- Roman numerals, times --------------------------------------------------------------------------------------------

    private val romanValues = mapOf("I" to 1, "II" to 2, "III" to 3, "IV" to 4, "V" to 5, "VI" to 6, "VII" to 7, "VIII" to 8, "IX" to 9, "X" to 10, "XI" to 11, "XII" to 12, "XIII" to 13, "XIV" to 14, "XV" to 15, "XVI" to 16, "XVII" to 17, "XVIII" to 18, "XIX" to 19, "XX" to 20, "XXI" to 21)

    /** A Roman numeral with an ordinal suffix ("XIXe", "Ier", "XXth"), or in front of "siècle" / "century" ("XIX siècle"). */
    private val roman =
        Regex("""\b(XXI|XX|XIX|XVIII|XVII|XVI|XV|XIV|XIII|XII|XI|X|IX|VIII|VII|VI|V|IV|III|II|I)(?:(?:e|er|re|ère|ème|th|st|nd|rd)\b|(?=\s+(?:siècles?|centur(?:y|ies))\b))""")

    /** "3 p.m.", "10:30 am", "9 a.m.". */
    private val twelveHour = Regex("""\b(\d{1,2})(?::(\d{2}))?\s?(a\.m\.|p\.m\.|am\b|pm\b)""", RegexOption.IGNORE_CASE)

    // ---- numbers in figures -----------------------------------------------------------------------------------------------

    private val spaces = setOf(' ', '\u00a0', '\u202f', '\u2009', '\'')

    /** A number written in figures: groups of thousands ("1 000", "1,000", "1.000.000", "1 234,5"), or a plain number with a decimal mark. */
    private val figure = Regex("""\d{1,3}(?:[\u00a0\u202f\u2009 ']\d{3})+(?!\d)(?:[.,]\d+)?|\d{1,3}(?:,\d{3})+(?:\.\d+)?|\d{1,3}(?:\.\d{3})+(?:,\d+)?|\d+(?:[.,]\d+)*""")

    /**
     * The canonical form of a number written in figures, so that the two languages' ways of writing it meet. A group of exactly three
     * digits after a single mark is taken for thousands, in both languages alike ("1,234" and "1.234" are "1234": what is compared is
     * the figures, and the languages write the mark the other way round). With both marks, the last is the decimal one ("1,234.5" and
     * "1.234,5" are "1234.5"). Otherwise a mark is a decimal one ("3,5" and "3.5" are "3.5").
     */
    private fun canonical(token: String): String {
        val grouped = token.any { it in spaces }
        val flat = token.filterNot { it in spaces }
        val lastMark = flat.lastIndexOfAny(charArrayOf('.', ','))
        if (lastMark < 0) return flat
        val hasBoth = flat.contains('.') && flat.contains(',')
        val marks = flat.count { it == '.' || it == ',' }
        val groups = flat.split('.', ',')
        val thousands = !grouped && !hasBoth && groups.drop(1).all { it.length == 3 } && groups.first().length <= 3
        if (thousands) return groups.joinToString("")
        if (!hasBoth && marks > 1) return groups.joinToString(".")
        val whole = flat.substring(0, lastMark).filter { it.isDigit() }
        val fraction = flat.substring(lastMark + 1).trimEnd('0')
        return if (fraction.isEmpty()) whole else "$whole.$fraction"
    }

    // ---- numbers in words ------------------------------------------------------------------------------------------------

    private enum class Kind { UNIT, TEEN, TENS, HUNDRED, THOUSAND, MILLION }

    private class Word(val kind: Kind, val value: Int, val ordinal: Boolean = false)

    private val words: Map<String, Word> =
        buildMap {
            fun put(kind: Kind, value: Int, ordinal: Boolean, vararg names: String) = names.forEach { put(it, Word(kind, value, ordinal)) }
            // Cardinals, English.
            put(Kind.UNIT, 0, false, "zero")
            put(Kind.UNIT, 1, false, "one")
            put(Kind.UNIT, 2, false, "two")
            put(Kind.UNIT, 3, false, "three")
            put(Kind.UNIT, 4, false, "four")
            put(Kind.UNIT, 5, false, "five")
            put(Kind.UNIT, 6, false, "six")
            put(Kind.UNIT, 7, false, "seven")
            put(Kind.UNIT, 8, false, "eight")
            put(Kind.UNIT, 9, false, "nine")
            put(Kind.TEEN, 10, false, "ten")
            put(Kind.TEEN, 11, false, "eleven")
            put(Kind.TEEN, 12, false, "twelve")
            put(Kind.TEEN, 13, false, "thirteen")
            put(Kind.TEEN, 14, false, "fourteen")
            put(Kind.TEEN, 15, false, "fifteen")
            put(Kind.TEEN, 16, false, "sixteen")
            put(Kind.TEEN, 17, false, "seventeen")
            put(Kind.TEEN, 18, false, "eighteen")
            put(Kind.TEEN, 19, false, "nineteen")
            put(Kind.TENS, 20, false, "twenty")
            put(Kind.TENS, 30, false, "thirty")
            put(Kind.TENS, 40, false, "forty")
            put(Kind.TENS, 50, false, "fifty")
            put(Kind.TENS, 60, false, "sixty")
            put(Kind.TENS, 70, false, "seventy")
            put(Kind.TENS, 80, false, "eighty")
            put(Kind.TENS, 90, false, "ninety")
            put(Kind.HUNDRED, 100, false, "hundred", "hundreds")
            put(Kind.THOUSAND, 1000, false, "thousand", "thousands")
            put(Kind.MILLION, 1_000_000, false, "million", "millions")
            put(Kind.UNIT, 2, false, "twice")
            // Cardinals, French.
            put(Kind.UNIT, 0, false, "zéro")
            put(Kind.UNIT, 1, false, "un", "une")
            put(Kind.UNIT, 2, false, "deux")
            put(Kind.UNIT, 3, false, "trois")
            put(Kind.UNIT, 4, false, "quatre")
            put(Kind.UNIT, 5, false, "cinq")
            put(Kind.UNIT, 6, false, "six")
            put(Kind.UNIT, 7, false, "sept")
            put(Kind.UNIT, 8, false, "huit")
            put(Kind.UNIT, 9, false, "neuf")
            put(Kind.TEEN, 10, false, "dix")
            put(Kind.TEEN, 11, false, "onze")
            put(Kind.TEEN, 12, false, "douze")
            put(Kind.TEEN, 13, false, "treize")
            put(Kind.TEEN, 14, false, "quatorze")
            put(Kind.TEEN, 15, false, "quinze")
            put(Kind.TEEN, 16, false, "seize")
            put(Kind.TENS, 20, false, "vingt", "vingts")
            put(Kind.TENS, 30, false, "trente")
            put(Kind.TENS, 40, false, "quarante")
            put(Kind.TENS, 50, false, "cinquante")
            put(Kind.TENS, 60, false, "soixante")
            put(Kind.HUNDRED, 100, false, "cent", "cents")
            put(Kind.THOUSAND, 1000, false, "mille", "milles")
            // Ordinals, English.
            put(Kind.UNIT, 1, true, "first")
            put(Kind.UNIT, 2, true, "second")
            put(Kind.UNIT, 3, true, "third")
            put(Kind.UNIT, 4, true, "fourth")
            put(Kind.UNIT, 5, true, "fifth")
            put(Kind.UNIT, 6, true, "sixth")
            put(Kind.UNIT, 7, true, "seventh")
            put(Kind.UNIT, 8, true, "eighth")
            put(Kind.UNIT, 9, true, "ninth")
            put(Kind.TEEN, 10, true, "tenth")
            put(Kind.TEEN, 11, true, "eleventh")
            put(Kind.TEEN, 12, true, "twelfth")
            put(Kind.TEEN, 13, true, "thirteenth")
            put(Kind.TEEN, 14, true, "fourteenth")
            put(Kind.TEEN, 15, true, "fifteenth")
            put(Kind.TEEN, 16, true, "sixteenth")
            put(Kind.TEEN, 17, true, "seventeenth")
            put(Kind.TEEN, 18, true, "eighteenth")
            put(Kind.TEEN, 19, true, "nineteenth")
            put(Kind.TENS, 20, true, "twentieth")
            put(Kind.TENS, 30, true, "thirtieth")
            put(Kind.TENS, 40, true, "fortieth")
            put(Kind.TENS, 50, true, "fiftieth")
            put(Kind.TENS, 60, true, "sixtieth")
            put(Kind.TENS, 70, true, "seventieth")
            put(Kind.TENS, 80, true, "eightieth")
            put(Kind.TENS, 90, true, "ninetieth")
            put(Kind.HUNDRED, 100, true, "hundredth")
            put(Kind.THOUSAND, 1000, true, "thousandth")
            // Ordinals, French.
            put(Kind.UNIT, 1, true, "premier", "première", "premiers", "premières", "unième")
            put(Kind.UNIT, 2, true, "deuxième", "seconde", "deuxièmes")
            put(Kind.UNIT, 3, true, "troisième", "troisièmes")
            put(Kind.UNIT, 4, true, "quatrième", "quatrièmes")
            put(Kind.UNIT, 5, true, "cinquième", "cinquièmes")
            put(Kind.UNIT, 6, true, "sixième", "sixièmes")
            put(Kind.UNIT, 7, true, "septième", "septièmes")
            put(Kind.UNIT, 8, true, "huitième", "huitièmes")
            put(Kind.UNIT, 9, true, "neuvième", "neuvièmes")
            put(Kind.TEEN, 10, true, "dixième", "dixièmes")
            put(Kind.TEEN, 11, true, "onzième")
            put(Kind.TEEN, 12, true, "douzième")
            put(Kind.TEEN, 13, true, "treizième")
            put(Kind.TEEN, 14, true, "quatorzième")
            put(Kind.TEEN, 15, true, "quinzième")
            put(Kind.TEEN, 16, true, "seizième")
            put(Kind.TENS, 20, true, "vingtième", "vingtièmes")
            put(Kind.TENS, 30, true, "trentième")
            put(Kind.TENS, 40, true, "quarantième")
            put(Kind.TENS, 50, true, "cinquantième")
            put(Kind.TENS, 60, true, "soixantième")
            put(Kind.HUNDRED, 100, true, "centième", "centièmes")
            put(Kind.THOUSAND, 1000, true, "millième", "millièmes")
        }

    private val andWords = setOf("and", "et")
    private val letters = Regex("""\p{L}+""")
    private val percent = Regex("""\b(?:pour|per)\s+cents?\b""", RegexOption.IGNORE_CASE)

    /**
     * Reads the number that starts at word [from] of [tokens] (lower case, in order): its value and the index after its last word, or
     * null when the word is not part of a number. Words that make one number are joined by a space, a hyphen, or "and" / "et" where the
     * language puts it ("vingt et un", "two hundred and five").
     */
    private fun run(tokens: List<String>, joined: List<Boolean>, from: Int): Pair<Long, Int>? {
        var i = from
        var total = 0L
        var current = 0L
        var last: Kind? = null
        var lastValue = 0
        var consumed = 0
        while (i < tokens.size) {
            var t = i
            // "and" / "et" belongs to the number only between its parts, and only when a number word follows.
            if (tokens[t] in andWords && last != null && last != Kind.UNIT && last != Kind.TEEN && joined[t] && t + 1 < tokens.size && joined[t + 1] && words.containsKey(tokens[t + 1])) t++
            val w = words[tokens[t]] ?: break
            if (i > from && !joined[i]) break
            val ok =
                when (w.kind) {
                    Kind.UNIT ->
                        when {
                            last == null -> true
                            last == Kind.TENS || last == Kind.HUNDRED || last == Kind.THOUSAND || last == Kind.MILLION -> w.value != 0
                            // "dix-sept", "dix-huit", "dix-neuf".
                            last == Kind.TEEN && lastValue == 10 && w.value in 7..9 -> true
                            else -> false
                        }
                    Kind.TEEN ->
                        last == null || last == Kind.HUNDRED || last == Kind.THOUSAND || last == Kind.MILLION ||
                            // "soixante-dix", "quatre-vingt-dix", "soixante et onze".
                            (last == Kind.TENS && (lastValue == 60 || lastValue == 80))
                    Kind.TENS ->
                        when {
                            last == null || last == Kind.HUNDRED || last == Kind.THOUSAND || last == Kind.MILLION -> true
                            // "quatre-vingt": four twenties.
                            last == Kind.UNIT && lastValue == 4 && w.value == 20 -> true
                            else -> false
                        }
                    Kind.HUNDRED -> last == null || last == Kind.UNIT
                    Kind.THOUSAND, Kind.MILLION -> last == null || last == Kind.UNIT || last == Kind.TEEN || last == Kind.TENS || last == Kind.HUNDRED
                }
            if (!ok) break
            when (w.kind) {
                Kind.UNIT, Kind.TEEN -> current += w.value
                Kind.TENS -> if (last == Kind.UNIT && lastValue == 4 && w.value == 20) current = current - 4 + 80 else current += w.value
                Kind.HUNDRED -> current = (if (current == 0L) 1 else current) * 100
                Kind.THOUSAND -> {
                    total += (if (current == 0L) 1 else current) * 1000
                    current = 0
                }
                Kind.MILLION -> {
                    total += (if (current == 0L) 1 else current) * 1_000_000
                    current = 0
                }
            }
            lastValue = if (w.kind == Kind.TENS && last == Kind.UNIT && lastValue == 4 && w.value == 20) 80 else w.value
            last = w.kind
            i = t + 1
            consumed++
            if (w.ordinal) break
        }
        return if (consumed == 0) null else (total + current) to i
    }

    /** The numbers spelled out in [text], and [text] without them. */
    private fun fromWords(rawText: String, out: MutableList<Num>): String {
        // "50 pour cent" and "50 per cent" are not a hundred.
        val text = percent.replace(rawText, " ")
        val found = letters.findAll(text).toList()
        if (found.isEmpty()) return text
        val tokens = found.map { it.value.lowercase() }
        // A word is joined to the one before it when only a space or a hyphen lies between them.
        val joined =
            found.indices.map { k ->
                k > 0 && text.substring(found[k - 1].range.last + 1, found[k].range.first).all { it == ' ' || it == '-' || it == '‐' || it == '‑' || it == ' ' }
            }
        val blank = BooleanArray(text.length)
        var i = 0
        while (i < tokens.size) {
            val first = words[tokens[i]]
            val r = if (first != null) run(tokens, joined, i) else null
            if (r == null) {
                i++
                continue
            }
            val (value, next) = r
            out.add(Num(setOf(value.toString()), word = true))
            for (k in found[i].range.first..found[next - 1].range.last) blank[k] = true
            i = next
        }
        return buildString { text.forEachIndexed { k, c -> append(if (blank[k]) ' ' else c) } }
    }

    // ---- the numbers of a text --------------------------------------------------------------------------------------------

    /** Every number of [text], in order of discovery (Roman numerals, times, words, figures); the figure 1 is left out, see [differences]. */
    fun of(text: String): List<Num> {
        val out = ArrayList<Num>()
        var s = roman.replace(text) { m ->
            out.add(Num(setOf((romanValues[m.groupValues[1]] ?: 0).toString()), word = false))
            " "
        }
        s = twelveHour.replace(s) { m ->
            val hour = m.groupValues[1].toInt()
            val minutes = m.groupValues[2]
            val pm = m.groupValues[3].lowercase().startsWith("p")
            val alts = LinkedHashSet<String>()
            // A 12-hour time said in the other language is written on 24 hours: 3 p.m. is 15 h, and "3 h de l'après-midi" is not 15.
            if (hour in 1..12) {
                alts.add(if (pm) (hour % 12 + 12).toString() else (hour % 12).toString())
                alts.add(hour.toString())
            } else {
                alts.add(hour.toString())
            }
            out.add(Num(alts, word = false))
            if (minutes.isNotEmpty()) out.add(Num(setOf(canonical(minutes)), word = false))
            " "
        }
        s = fromWords(s, out)
        for (m in figure.findAll(s)) out.add(Num(setOf(canonical(m.value)), word = false))
        return out.filterNot { it.alts == ONE }
    }

    private val ONE = setOf("1")

    /**
     * Compares the numbers of [source] with those of [target] by value. The figure 1 is not compared (it is "un", "une", "a" and "one"
     * as often as not). What is left unmatched decides:
     * - nothing on either side: [NumberVerdict.SAME];
     * - a figure that has no counterpart, or a number of one side that the other side writes differently: [NumberVerdict.DIFFERENT];
     * - numbers spelled out on one side only ("deux frères" and "both brothers"): [NumberVerdict.DOUBT], which cannot be told from a
     *   fair rendering.
     */
    fun compare(source: String, target: String): NumberVerdict {
        val s = of(source)
        val t = ArrayList(of(target))
        val left = ArrayList<Num>()
        for (a in s) {
            val k = t.indexOfFirst { b -> b.alts.any { it in a.alts } }
            if (k >= 0) t.removeAt(k) else left.add(a)
        }
        if (left.isEmpty() && t.isEmpty()) return NumberVerdict.SAME
        val all = left + t
        return when {
            left.isNotEmpty() && t.isNotEmpty() -> NumberVerdict.DIFFERENT
            all.all { it.word } -> NumberVerdict.DOUBT
            else -> NumberVerdict.DIFFERENT
        }
    }
}
