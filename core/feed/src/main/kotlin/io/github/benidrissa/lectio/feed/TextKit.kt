package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.text.Words
import java.text.Normalizer

/** The few text tools every rule of the feed shares, on top of the toolkit of the app: one way to cut words, one way to compare. */
internal object TextKit {
    // One to three digits, then groups of exactly three digits each after one space (plain, non-breaking or narrow): "150 000".
    // A number of four digits or more never takes a group ("1914 150 000" is two numbers).
    private val groupedNumber = Regex("(?<![\\d.,])\\d{1,3}(?:[ \\u00A0\\u202F]\\d{3})+(?!\\d)")
    private val thousands = Regex("^\\d{1,3}(?:[.,]\\d{3})+$")

    // A word that mixes figures and letters, cut in its runs: the figures with their separators, and the rest.
    private val figureRuns = Regex("[\\d.,]+|[^\\d.,]+")

    /**
     * The little French words that carry an accent, as the list of the app has them. Typed without it ("apres", "tres", "deja")
     * they are little words still. The list of the app is not reachable from this module and holds the accented spelling
     * only, so the few that matter are named here; a test checks that each is in the list of the app. Only words that are
     * nothing else without their accent: not "grâce" (a first name), "été" or "près" (nouns), "ça" (an abbreviation).
     */
    internal val accentedLittleWords: Set<String> =
        setOf(
            "après", "auprès", "déjà", "très", "voilà", "malgré", "même", "mêmes",
            "étaient", "étais", "était", "étant", "étiez", "étions", "êtes", "être",
        )
    private val unaccentedLittleWords: Set<String> by lazy { accentedLittleWords.mapTo(HashSet()) { fold(it) } }

    /** "1 000" written as "1000": a number whose thousands are set apart by spaces is one number. */
    fun normalizeNumbers(text: String): String = groupedNumber.replace(text) { match -> match.value.filter { it.isDigit() } }

    /**
     * The text as every rule of the feed reads it, on both sides of a comparison: accents composed (text taken from a PDF
     * often writes "é" as "e" followed by a mark, which would make "à" a word of its own and leave a word without its stem),
     * subscripts and superscripts as plain figures ("CO₂" is typed "CO2"), and numbers in one piece.
     */
    fun plain(text: String): String = normalizeNumbers(plainFigures(Normalizer.normalize(text, Normalizer.Form.NFC)))

    private fun plainFigures(text: String): String {
        if (text.none { figureOf(it) != null }) return text
        val out = StringBuilder(text.length + 2)
        var raised = false
        for (c in text) {
            val figure = figureOf(c)
            // After a figure, a raised or lowered figure is a power or an index, not one more digit: "10⁶" is "10^6", never
            // "106". After a letter it is part of the name: "CO₂" is "CO2", "m²" is "m2".
            if (figure != null && !raised && out.isNotEmpty() && out[out.length - 1].isDigit()) out.append(POWER_MARK)
            out.append(figure ?: c)
            raised = figure != null
        }
        return out.toString()
    }

    /** The plain figure of a superscript or subscript figure, null for any other character. */
    private fun figureOf(c: Char): Char? =
        when (c) {
            '\u2070' -> '0'
            '\u00B9' -> '1'
            '\u00B2' -> '2'
            '\u00B3' -> '3'
            in '\u2074'..'\u2079' -> '4' + (c - '\u2074')
            in '\u2080'..'\u2089' -> '0' + (c - '\u2080')
            else -> null
        }

    /** The words of [text] as the toolkit of the app cuts them (lower case, elisions cut), read [plain]. */
    fun tokens(text: String): List<String> = Words.tokens(plain(text))

    private fun fold(token: String): String = Words.fold(token).replace(" ", "")

    /**
     * One number, whatever its separators: "1.000", "1,000" and "1000" are "1000"; "3,5" is "3.5"; with both separators the last
     * one is the decimal mark ("1,234.56" and "1.234,56" are "1234.56"). A figure glued to letters keeps its figures as a number
     * and its letters without their accents: "1ère" is "1ere", "3,5kg" is "3.5kg" (never "35kg").
     */
    fun number(token: String): String {
        if (token.none { it.isLetter() }) return figure(token)
        return figureRuns.findAll(token).joinToString("") { run -> if (run.value[0].isDigit()) figure(run.value) else fold(run.value) }
    }

    /** A run of figures and separators as one number. */
    private fun figure(run: String): String {
        if (run.contains('.') && run.contains(',')) {
            val decimal = run.last { it == '.' || it == ',' }
            val group = if (decimal == '.') "," else "."
            return run.replace(group, "").replace(',', '.')
        }
        return if (thousands.matches(run)) run.replace(".", "").replace(",", "") else run.replace(',', '.')
    }

    /** A number as the toolkit cuts it: figures and their separators only. */
    private fun isFigure(token: String): Boolean = token.any { it.isDigit() } && token.all { it.isDigit() || it == '.' || it == ',' }

    /** The words of [text], in order: lower case, accents removed, elisions cut ("l'idée" gives "l" and "idee"), numbers normalised. */
    fun words(text: String): List<String> =
        tokens(text).mapNotNull { token ->
            val word = if (token.any { it.isDigit() }) number(token) else fold(token)
            word.ifEmpty { null }
        }

    /**
     * The keys of [text] in [language]: the stems of its content words (stop words and single letters dropped) and its numbers
     * as they are, each once, in order of first appearance. Two texts that say the same thing share most of their keys.
     */
    fun keys(text: String, language: String): List<String> = keyForms(text, language).keys.toList()

    /**
     * For each key of [text] (see [keys]), in order, the forms under which the word may be typed. A word is found when any of
     * its forms is among the forms of what was typed ([saidForms]): the stem of the word as written; the stem of the word
     * without its accents (a French stem depends on them: "durée" gives "dur", "duree" gives "dure"); and the stem of the
     * unaccented word without its final "e", "s" or "es" (typed without accents, a feminine or a plural no longer meets its
     * masculine: "derniere" for "dernier", "fondees" for "fondé"). A number has one form.
     */
    fun keyForms(text: String, language: String): Map<String, Set<String>> {
        val out = LinkedHashMap<String, MutableSet<String>>()
        for (token in tokens(text)) {
            if (token.any { it.isDigit() }) {
                val number = number(token)
                out.getOrPut(number) { LinkedHashSet() }.add(number)
            } else if (token.length > 1 && !isFunctionWord(token, language)) {
                val forms = out.getOrPut(Words.stem(token, language)) { LinkedHashSet() }
                forms.addAll(wordForms(token, language))
                // The word itself, accents aside: the only form a little word of the answer can meet ("sur" for "sûr").
                forms.add(EXACT_MARK + fold(token))
            }
        }
        return out
    }

    private fun wordForms(token: String, language: String): Set<String> {
        val out = LinkedHashSet<String>()
        out.add(Words.stem(token, language))
        val folded = fold(token)
        if (folded.isEmpty()) return out
        out.add(Words.stem(folded, language))
        // Not in English, where the final e or s is part of the word ("plane" is not "plan", "state" is not "stat"). In French
        // and in a document whose language is not known (it has no stemmer at all: this form is then the only thing that
        // brings "souvenirs" and "souvenir" together).
        if (!language.lowercase().startsWith("en")) {
            val bare = folded.removeSuffix("s").removeSuffix("e")
            if (bare != folded && bare.length >= BARE_WORD_MIN_LETTERS) out.add(Words.stem(bare, language))
        }
        return out
    }

    /**
     * Everything [text] says, under every form: what the keys of an expected answer are looked for in. Unlike [keyForms] it
     * leaves nothing out and adds what the same answer may be written as:
     * - the little words too, unless [littleWords] is false, but under their exact spelling only ("sur" typed for "sûr",
     *   "mais" for "maïs": the unaccented spelling of a content word may be a little word). A little word never speaks through
     *   a stem: "par" is not "Paris", "entre" is not "entrée". The judge hears little words only in an answer about as short
     *   as the expected one: "sur" given for "Sûr" is the word without its accent, "sur" inside a sentence is the preposition;
     * - the pieces of a figure glued to letters ("10km" also says "10" and "km"), and two neighbours glued when one is a figure
     *   and the other a word ("10 km" also says "10km", "B 12" says "b12", "UTF 8" says "utf8").
     */
    fun saidForms(text: String, language: String, littleWords: Boolean = true): Set<String> {
        val out = HashSet<String>()
        val tokens = tokens(text)
        for ((index, token) in tokens.withIndex()) {
            val figure = token.any { it.isDigit() }
            if (!figure && isFunctionWord(token, language)) {
                if (littleWords) out.add(EXACT_MARK + fold(token))
                continue
            }
            if (figure) {
                out.add(number(token))
                if (token.any { it.isLetter() }) {
                    for (piece in pieces(token)) {
                        if (piece[0].isDigit()) out.add(number(piece)) else if (piece.length > 1) out.addAll(wordForms(piece, language))
                    }
                }
            } else if (token.length > 1) {
                out.addAll(wordForms(token, language))
            }
            val next = tokens.getOrNull(index + 1) ?: continue
            if ((isFigure(token) && next.all { it.isLetter() }) || (token.all { it.isLetter() } && isFigure(next))) {
                out.add(number(token + next))
            }
        }
        return out
    }

    /**
     * How many terms [text] holds, at the grain of the keys: a word is one term, and a figure glued to letters is as many as
     * written apart ("10km" is two, like "10 km"). What the least number of words of an answer is compared with.
     */
    fun termCount(text: String): Int =
        tokens(text).sumOf { token -> if (token.any { it.isDigit() } && token.any { it.isLetter() }) pieces(token).size else 1 }

    /** The runs of figures (with their separators) and the runs of letters of a word that mixes them: "10km" gives "10" and "km". */
    private fun pieces(token: String): List<String> {
        val out = ArrayList<String>()
        val run = StringBuilder()
        var letters = false
        for (c in token) {
            val isLetter = c.isLetter()
            if (run.isNotEmpty() && isLetter != letters) {
                out.add(run.toString())
                run.setLength(0)
            }
            letters = isLetter
            run.append(c)
        }
        if (run.isNotEmpty()) out.add(run.toString())
        return out.map { it.trim('.', ',') }.filter { it.isNotEmpty() }
    }

    // What stands between a number and its power once the raised figures are plain: a sign the toolkit cuts words at.
    private const val POWER_MARK = '^'

    // The mark put before the exact spelling of a word (accents aside), which is how a little word is looked for.
    private const val EXACT_MARK = "="

    // A word of fewer letters has no ending to take off ("mes", "les").
    private const val BARE_WORD_MIN_LETTERS = 4

    /**
     * An expected answer that words cannot tell from another: it has no key, and either no word at all ("==", "->", "+") or a
     * sign that is part of it ("C++", "C#", which the words alone read as "c"). Such an answer is compared as written
     * ([sameSigns]), and the gate, which counts words, lets its attempts through.
     */
    fun isSymbolicAnswer(expected: String, language: String): Boolean =
        keys(expected, language).isEmpty() && (words(expected).isEmpty() || hasSign(expected))

    /** Whether [text] holds a sign that can be part of an answer ("+", "#", "=", ">"), the punctuation of a sentence aside. */
    fun hasSign(text: String): Boolean = plain(text).any { isSign(it) }

    /**
     * Whether [given] is [expected] as written. Both sides first fold the signs a phone keyboard does not have to what it types
     * ([foldSigns]). Then:
     * - equal, case, spaces, quotes around it and a final full stop aside: right;
     * - an expected answer without a space inside is also right when one chunk of the answer between white spaces is it, the
     *   sentence punctuation at the two ends of the chunk aside, the answer has at most [SIGN_ANSWER_MAX_CHUNKS] chunks and no
     *   other chunk holds a sign: "Le C++" and "C++ (1985)" are "C++", but "C#" and "= ou ==" are not "C++" and "==";
     * - an expected answer made of quotes only (`"""`, a backtick) has nothing left once the quotes are taken off: it is compared
     *   with its quotes, case and white spaces aside.
     * An honest answer must not lose because of how it is typed, and a different sign must never be right.
     */
    fun sameSigns(expected: String, given: String): Boolean {
        val wanted = compact(expected)
        if (wanted.isEmpty()) return sameQuotes(expected, given)
        val said = compact(given)
        if (said == wanted || said.trimEnd('.', ',', ';') == wanted) return true
        if (expected.trim().any { it.isWhitespace() }) return false
        val core = wanted.trim { it in CHUNK_EDGE }
        if (core.isEmpty()) return false
        val chunks = typed(given).split(WHITE_SPACES).filter { it.isNotEmpty() }.map { it.trim { c -> c in CHUNK_EDGE } }
        if (chunks.size > SIGN_ANSWER_MAX_CHUNKS) return false
        val at = chunks.indexOfFirst { it.lowercase() == core }
        return at >= 0 && chunks.withIndex().none { (i, chunk) -> i != at && hasSign(chunk) }
    }

    /** Quotes-only answers: the text with its quotes, in lower case, white spaces and the shape of the quotes aside. */
    private fun sameQuotes(expected: String, given: String): Boolean {
        val wanted = quoted(expected)
        return wanted.isNotEmpty() && quoted(given) == wanted
    }

    private fun quoted(text: String): String =
        typed(text).lowercase().filterNot { it.isWhitespace() }.map { c ->
            when (c) {
                '\u2019', '\u2018' -> '\''
                '\u201C', '\u201D' -> '"'
                else -> c
            }
        }.joinToString("")

    /**
     * The signs a phone keyboard does not have, as what it types, on both sides of a comparison; and the selectors of an emoji
     * (U+FE0F, U+FE0E), which a keyboard adds or leaves out: "≤" is "<=", "→" is "->", "×" is "*", "…" is "...", "−" is "-".
     * "<" and "<=" stay two different answers.
     */
    private fun foldSigns(text: String): String {
        var out = text
        for ((sign, keyed) in SIGN_FOLDS) out = out.replace(sign, keyed)
        return out.filterNot { it == '\uFE0F' || it == '\uFE0E' }
    }

    private fun typed(text: String): String = foldSigns(plain(text))

    private fun compact(text: String): String = typed(text).lowercase().filterNot { it.isWhitespace() || it in QUOTES }

    // Signs and what a phone keyboard types for each. "<>" comes first so that "<" and ">" are not cut apart by the others.
    private val SIGN_FOLDS =
        listOf(
            "<>" to "!=", "\u2264" to "<=", "\u2265" to ">=", "\u2260" to "!=", "\u2192" to "->", "\u21D2" to "=>",
            "\u00D7" to "*", "\u00F7" to "/", "\u2212" to "-", "\u2026" to "...",
        )

    // The punctuation of a sentence (and quotes) that may stand at the two ends of a chunk of an answer: ".,;:!?()«»\"'" and its kin.
    private const val CHUNK_EDGE = ".,;:!?()\u00AB\u00BB\"'`\u2018\u2019\u201C\u201D"

    // An answer longer than this many chunks is a sentence, not the sign itself.
    private const val SIGN_ANSWER_MAX_CHUNKS = 4

    private val WHITE_SPACES = Regex("\\s+")

    /** A sign that can be part of an answer: neither a letter, a figure or a space, nor the punctuation of a sentence. */
    private fun isSign(c: Char): Boolean = !c.isLetterOrDigit() && !c.isWhitespace() && c !in PUNCTUATION && Character.getType(c).toByte() !in MARKS

    private const val QUOTES = "`'\"’‘“”«»"
    private const val PUNCTUATION = ".,;:!?'’‘\"“”«»()…-–—"
    private val MARKS = setOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK)

    fun isNumber(key: String): Boolean = key.any { it.isDigit() }

    /** A function word ("le", "de", "the", "of"): it carries no content. */
    fun isFunctionWord(token: String, language: String): Boolean =
        Words.isStopword(token, language) || (!language.lowercase().startsWith("en") && token in unaccentedLittleWords)

    /**
     * A stable number for [text], the same for two texts made of the same words in the same order (case, accents and
     * punctuation aside). 0 only for a text without words. The text itself is never stored: this is what is kept of it.
     */
    fun hash(text: String): Long {
        val words = words(text)
        if (words.isEmpty()) return 0
        // FNV-1a over the words joined by a space. The two numbers are those of the algorithm (64-bit offset basis and prime),
        // not rules of the feed: they are not in Thresholds.
        var hash = -0x340d631b7bdddcdbL
        for ((index, word) in words.withIndex()) {
            if (index > 0) hash = (hash xor ' '.code.toLong()) * 0x100000001b3L
            for (c in word) hash = (hash xor c.code.toLong()) * 0x100000001b3L
        }
        return if (hash == 0L) 1 else hash
    }

    /** Length of the longest run of words that [a] and [b] share in the same order, not necessarily side by side. */
    fun commonInOrder(a: List<String>, b: List<String>): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        var previous = IntArray(b.size + 1)
        var current = IntArray(b.size + 1)
        for (i in a.indices) {
            for (j in b.indices) current[j + 1] = if (a[i] == b[j]) previous[j] + 1 else maxOf(previous[j + 1], current[j])
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.size]
    }

    /**
     * A well-mixed number for [seed]: neighbouring seeds (day x 1000 + 1, + 2, ...) give unrelated results, and the same seed
     * always gives the same one. This is the finalizer of SplitMix64; its three numbers are those of the algorithm, not rules
     * of the feed.
     */
    fun mix(seed: Long): Long {
        var z = seed + -0x61c8864680b583ebL
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }

    /**
     * A number from 0 (included) to 1 (excluded) for [seed], one independent series per [salt]: what a draw compares with its
     * probability. Nothing is random here: a draw can be replayed from the seed stored with the event.
     */
    fun unit(seed: Long, salt: Long): Double = (mix(seed * UNIT_SALT_STEP + salt) ushr UNIT_DROPPED_BITS).toDouble() / (1L shl UNIT_KEPT_BITS).toDouble()

    // A double holds 53 bits exactly: the top 53 of the 64 mixed bits are kept.
    private const val UNIT_KEPT_BITS = 53
    private const val UNIT_DROPPED_BITS = 11
    private const val UNIT_SALT_STEP = 31L

    /**
     * Half up, on a product of factors: 7.5 gives 8, and a 7.4999995 that should have been 7.5 gives 8 too (the value is first
     * brought to four decimals, which is finer than any product of the factors of the rules).
     */
    fun roundHalfUp(value: Float): Int = Math.floor(Math.round(value * 10_000.0) / 10_000.0 + 0.5).toInt()
}
