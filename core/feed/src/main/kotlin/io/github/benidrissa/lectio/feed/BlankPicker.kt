package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.text.WordSpan
import io.github.benidrissa.lectio.text.Words
import java.text.Normalizer

/** The word taken out of a sentence: its place among the words, its place in the text, and the word as written. */
data class Blank(val tokenIndex: Int, val start: Int, val end: Int, val word: String)

/**
 * Chooses the word to hide in a sentence for a fill-in-the-blank card.
 *
 * A good blank is a word that carries the idea and that the rest of the sentence does not give away: a figure first, then a
 * capitalised term (a name, a place), then the longest word. A word is never taken when the reader could not give it from
 * memory as it is written: half of a hyphenated term, a part of the first word, a reference ("Figure 2", "page 45") or a word
 * with a raised figure. The app has no table of word frequencies, so "the rarest word" is approximated by "the longest one".
 * The choice is a pure function of the sentence, the language and the seed, so a card can be rebuilt from what is stored with
 * the event.
 */
object BlankPicker {
    /** Characters after which a capital letter only marks the start of a quotation or a list, not a name. */
    private val OPENERS = setOf('«', '"', '“', '(', ':')

    /**
     * The blank of [sentence], or null when the sentence is too short or too long to make a fair card, or when no word can be
     * hidden. The same sentence, language and seed always give the same blank; another seed may give another word of the same class.
     */
    fun pick(sentence: String, language: String, seed: Long): Blank? {
        val spans = Words.spans(sentence)
        if (spans.size < Thresholds.CLOZE_MIN_TOKENS || spans.size > Thresholds.CLOZE_MAX_TOKENS) return null

        // The first written word never goes (list marker aside): a card that starts with a hole has no handle to remember the
        // sentence by. A word that occurs twice (the same number, or the same stem) never goes either: the sentence would give it away.
        val keyCounts = HashMap<String, Int>()
        for (span in spans) keyCounts.merge(sameWordKey(span.word, language), 1, Int::plus)
        val firstEnd = firstWordEnd(sentence)
        val eligible =
            spans.indices.filter {
                val span = spans[it]
                it > 0 && span.start >= firstEnd && keyCounts[sameWordKey(span.word, language)] == 1 &&
                    !inSpacedGroup(sentence, spans, it) && !isGlued(sentence, spans, it) && !touchesRaisedFigure(sentence, span) &&
                    !(isFigure(span.word) && carriesNothing(sentence, spans, it, language)) && !namesAReference(spans, it) &&
                    !isRomanNumeral(sentence.substring(span.start, span.end))
            }

        // A figure that carries a measure ("70 kg", "40%") is the best blank; then any other figure; then a name; then a long word.
        val figures = eligible.filter { isFigure(spans[it].word) }
        val candidates =
            figures.filter { carriesMeasure(sentence, spans[it], language) }.ifEmpty { figures }.ifEmpty {
                eligible.filter { isCapitalisedTerm(sentence, spans[it], language) }.ifEmpty { longestWords(spans, eligible, language) }
            }
        if (candidates.isEmpty()) return null

        val index = candidates[Math.floorMod(TextKit.mix(seed), candidates.size.toLong()).toInt()]
        val span = spans[index]
        return Blank(index, span.start, span.end, sentence.substring(span.start, span.end).replace(LINE_BREAK_HYPHEN, ""))
    }

    /** What makes two words "the same word": the number for a figure, the stem for any other. */
    private fun sameWordKey(word: String, language: String): String =
        if (isFigure(word)) "#" + TextKit.number(word) else Words.stem(composed(word), language)

    /**
     * Text taken from a PDF often writes an accent as a letter followed by a mark. A word is read composed, so that the mark
     * is neither "not a letter" nor one more letter, and so that the stemmer and the list of little words know the word.
     */
    private fun composed(word: String): String = Normalizer.normalize(word, Normalizer.Form.NFC)

    /** Digits and their separators only, with at least one digit: "1885", "3,5", "1.000". */
    private fun isFigure(word: String): Boolean = word.any { it.isDigit() } && word.all { it.isDigit() || it == '.' || it == ',' }

    /**
     * Half of a number whose thousands are set apart by a plain space: three digits right after a figure of one to three digits,
     * or that figure before them ("1 000"; but not "1789 100", which is two numbers).
     */
    private fun inSpacedGroup(sentence: String, spans: List<WordSpan>, index: Int): Boolean {
        fun joined(a: WordSpan, b: WordSpan): Boolean =
            a.end + 1 == b.start && sentence[a.end] == ' ' && a.word.length in 1..THOUSANDS_GROUP_DIGITS && a.word.all { it.isDigit() } &&
                b.word.length == THOUSANDS_GROUP_DIGITS && b.word.all { it.isDigit() }
        return (index > 0 && joined(spans[index - 1], spans[index])) || (index + 1 < spans.size && joined(spans[index], spans[index + 1]))
    }

    /**
     * A word glued to a neighbour by a hyphen, an underscore or a full stop with no space ("États-Unis", "get_user_name",
     * "java.util"): half of a term is no blank.
     */
    private fun isGlued(sentence: String, spans: List<WordSpan>, index: Int): Boolean {
        fun gluedBetween(a: WordSpan, b: WordSpan): Boolean = a.end + 1 == b.start && sentence[a.end] in GLUE
        return (index > 0 && gluedBetween(spans[index - 1], spans[index])) ||
            (index + 1 < spans.size && gluedBetween(spans[index], spans[index + 1]))
    }

    /**
     * Where the first written word ends: the end of the first chunk between white spaces that holds a letter and is not a list
     * marker. 0 when the text has none. Every word that begins before it is the first word, or a part of it ("l'ADN").
     */
    private fun firstWordEnd(sentence: String): Int {
        var i = 0
        while (i < sentence.length) {
            while (i < sentence.length && sentence[i].isWhitespace()) i++
            val start = i
            while (i < sentence.length && !sentence[i].isWhitespace()) i++
            if (start == i) break
            val chunk = sentence.substring(start, i)
            if (chunk.any { it.isLetter() } && !isLetterMarker(chunk)) return i
        }
        return 0
    }

    /** One letter with punctuation and no figure ("a)", "(b)", "C."): a list marker, not a word. Chunks with no letter are skipped anyway. */
    private fun isLetterMarker(chunk: String): Boolean =
        chunk.length > 1 && chunk.count { it.isLetter() } == 1 && chunk.none { it.isDigit() }

    /** A raised or lowered figure touches the word ("CO₂", "10⁶"), or a caret and a figure follow it ("m^2"): it is not cut in two. */
    private fun touchesRaisedFigure(sentence: String, span: WordSpan): Boolean {
        val after = sentence.getOrNull(span.end)
        val before = sentence.getOrNull(span.start - 1)
        if ((after != null && after in RAISED_FIGURES) || (before != null && before in RAISED_FIGURES)) return true
        return after == '^' && sentence.getOrNull(span.end + 1)?.isDigit() == true
    }

    /**
     * A figure that carries nothing to remember: any number between parentheses or square brackets ("(2019)", "(Dupont, 2019 ;
     * Martin, 2020)", "[12, 13]", "l'équation (3)"), and the number of a figure, a page or a section, alone or in a row
     * ("figure 2", "p. 45", "les figures 2 et 3").
     */
    private fun carriesNothing(sentence: String, spans: List<WordSpan>, index: Int, language: String): Boolean {
        val span = spans[index]
        // Between parentheses a figure is a reference, unless it carries a measure: "(12 %)" is the fact itself.
        if (isEnclosed(sentence, span.start) && !carriesMeasure(sentence, span, language)) return true
        // Walk back over the figures and the little joining words of a row ("2, 3 et 4") to the word that names them.
        var at = index - 1
        var steps = 0
        while (at >= 0 && steps < REFERENCE_ROW_MAX) {
            val word = Words.fold(spans[at].word)
            if (isReferenceWord(word)) return true
            // The joining words are read as written: "à" joins ("pages 12 à 14"), "a" is a verb ("le tableau 2 a 1500 lignes").
            if (!isFigure(spans[at].word) && composed(spans[at].word) !in ROW_JOINERS) return false
            at--
            steps++
        }
        return false
    }

    /** Whether the position stands inside parentheses or square brackets that were opened before it and not closed yet. */
    private fun isEnclosed(sentence: String, position: Int): Boolean {
        var round = 0
        var square = 0
        for (i in 0 until position) {
            when (sentence[i]) {
                '(' -> round++
                ')' -> if (round > 0) round--
                '[' -> square++
                ']' -> if (square > 0) square--
            }
        }
        return round > 0 || square > 0
    }

    /** A word of reference, singular or plural ("figure", "figures", "tableaux"). */
    private fun isReferenceWord(folded: String): Boolean =
        folded in REFERENCE_WORDS || folded.removeSuffix("s") in REFERENCE_WORDS || folded.removeSuffix("x") in REFERENCE_WORDS

    /** A word of reference right before its figure ("Figure 2", "Chapitre 4"): the word says no more than the figure does. */
    private fun namesAReference(spans: List<WordSpan>, index: Int): Boolean =
        index + 1 < spans.size && isFigure(spans[index + 1].word) && isReferenceWord(Words.fold(spans[index].word))

    /**
     * A number in Roman figures, with or without the ending of an ordinal ("XVIII", "XVIIIe", "XXème", "IIIrd"): a reader gives
     * a century as "18e" as well, and the judge cannot bring the two writings together, so it is never the blank.
     */
    private fun isRomanNumeral(written: String): Boolean = ROMAN.matches(written)

    /**
     * A figure followed, after at most one space, by a sign of measure or by a short word that is not a little word ("70 kg",
     * "40%", "25 €"): what the figure counts is part of what is to remember.
     */
    private fun carriesMeasure(sentence: String, span: WordSpan, language: String): Boolean {
        var at = span.end
        if (at < sentence.length && sentence[at].isWhitespace()) at++
        if (at >= sentence.length) return false
        if (sentence[at] in MEASURE_SIGNS) return true
        var end = at
        while (end < sentence.length && sentence[end].isLetter()) end++
        val unit = composed(sentence.substring(at, end)).lowercase()
        return unit.length in 1..MEASURE_WORD_LETTERS && !TextKit.isFunctionWord(unit, language)
    }

    /**
     * A capitalised term: written with a capital in the text, at least two letters, not a function word, and not just the first
     * word of a quotation, a parenthesis or a clause after a colon (where the capital is a habit of writing, not a name).
     */
    private fun isCapitalisedTerm(sentence: String, span: WordSpan, language: String): Boolean {
        if (!sentence[span.start].isUpperCase()) return false
        if (span.word.count { it.isLetter() } < 2) return false
        if (TextKit.isFunctionWord(composed(span.word), language)) return false
        var before = span.start - 1
        while (before >= 0 && sentence[before].isWhitespace()) before--
        return before < 0 || sentence[before] !in OPENERS
    }

    /** The words of letters only, long enough, not function words; of those, all that share the greatest length. */
    private fun longestWords(spans: List<WordSpan>, eligible: List<Int>, language: String): List<Int> {
        fun wordAt(index: Int): String = composed(spans[index].word)
        val long =
            eligible.filter {
                val word = wordAt(it)
                word.all { c -> c.isLetter() } && word.length >= Thresholds.CLOZE_LONG_WORD_LETTERS && !TextKit.isFunctionWord(word, language)
            }
        val longest = long.maxOfOrNull { wordAt(it).length } ?: return emptyList()
        return long.filter { wordAt(it).length == longest }
    }

    /** The digits of a group of thousands ("000" in "1 000"): how numbers are written, not a rule of the feed. */
    private const val THOUSANDS_GROUP_DIGITS = 3

    /** The signs that join two parts of one term when nothing separates them: hyphens, underscore, full stop. */
    private const val GLUE = "-\u2010\u2011_."

    /** Raised and lowered figures (superscript and subscript zero to nine): they make "CO\u2082" and "10\u2076" one written word. */
    private val RAISED_FIGURES: Set<Char> =
        setOf('\u2070', '\u00B9', '\u00B2', '\u00B3') + ('\u2074'..'\u2079') + ('\u2080'..'\u2089')

    /** Words after which a figure is a number of reference, not a fact (accents folded, lower case): "figure 2", "p. 45". */
    // The little words that join the figures of a row after a word of reference: "figures 2 et 3", "pages 4 to 6".
    private val ROW_JOINERS = setOf("et", "and", "à", "ou", "or", "to", "au")

    // How far back a figure looks for the word of reference that names its row.
    private const val REFERENCE_ROW_MAX = 6

    // A well-formed number in Roman figures of two letters or more, or one of I, V, X, with or without the ending of an
    // ordinal (also written with raised letters). "Mer", "Mme", "Le" or "DVD" are words, not numbers.
    private val ROMAN =
        Regex(
            "^(?=[IVXLCDM]{2,}|[IVX])M{0,3}(?:CM|CD|D?C{0,3})(?:XC|XL|L?X{0,3})(?:IX|IV|V?I{0,3})" +
                "(?:e|er|re|ère|ème|eme|nd|nde|rd|th|st|\u1D49|\u1D49\u02B3|\u02B3\u1D49)?$",
        )

    private val REFERENCE_WORDS =
        setOf(
            "figure", "fig", "table", "tableau", "page", "pages", "p", "pp", "chapitre", "chapter", "section", "note",
            "equation", "annexe", "appendix", "ligne", "line",
        )

    /** Signs of measure that may follow a figure right away or after one space. */
    private const val MEASURE_SIGNS = "%\u00B0\u20AC$\u2030"

    /** A word of at most this many letters after a figure is taken for its unit ("kg", "km", "ms"). */
    private const val MEASURE_WORD_LETTERS = 3

    /** A hyphen that only marks a line break inside a word, with the break and the indent after it ("mémoi-" then "re"). */
    private val LINE_BREAK_HYPHEN = Regex("[-\u2010\u2011][ \t]*[\r\n]+\\s*")
}
