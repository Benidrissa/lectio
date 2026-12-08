package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Judgement
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.text.Words

/**
 * Judges the word given for a blank. The word is either there or it is not, so the verdict is RIGHT or WRONG, never PARTIAL,
 * and the evidence is EXACT: the answer is compared with one known word, not read for its meaning. A self grade on the
 * attempt is ignored, since a blank is judged exactly.
 *
 * A word matches when it is the same word without its accents and case, the same stem (a plural for a singular), or a close
 * misspelling of a long enough word (one wrong letter, never the first, from [Thresholds.CLOZE_ONE_EDIT_MIN_LENGTH] letters): a
 * typo on a long word is not forgetting it, while one letter makes a short word another word, and two letters or the first one
 * make even a long word another ("extracellulaire" for "intracellulaire", "efférent" for "afférent"). A figure has no
 * tolerance at all: "1789" and "1798" are two dates; it may be given in letters ("quatre" for "4").
 *
 * When the words given and the words expected do not pair off, two more ways to be right, tried before the answer is called
 * wrong. A blank that is a figure takes an answer that holds that figure exactly once, no other number, and at most
 * [Thresholds.CLOZE_FIGURE_OTHER_WORDS_MAX] other words ("3,5 kg", "environ 4"; not "4 ou 5", not "34"): a figure is often given with its unit or
 * a word of company, and an honest answer is not refused for it. A word typed in pieces ("CO 2" for "CO2") is the same word:
 * how a reader spaces a formula is not what he remembers.
 */
object ClozeJudge : KindJudge {
    override fun judge(item: FeedItem, attempt: FeedAttempt, language: String): Judgement {
        val expected = wordsOf(item.expected)
        val typed = inFigures(expected, wordsOf(attempt.text))
        val given = givenWords(typed, expected.size, language)
        val right =
            expected.isNotEmpty() &&
                ((expected.size == given.size && expected.indices.all { matches(expected[it], given[it], language) }) ||
                    givesTheFigure(expected, given) ||
                    typedInPieces(expected, typed))
        return if (right) {
            Judgement(Verdict.RIGHT, EvidenceClass.EXACT, AiEngineKind.RULES, coverage = 1f, matched = expected)
        } else {
            Judgement(Verdict.WRONG, EvidenceClass.EXACT, AiEngineKind.RULES, coverage = 0f)
        }
    }

    /**
     * The words of a text, read as every rule of the feed reads one: accents composed (a blank taken from a PDF may write "é"
     * as "e" and a mark), subscripts as plain figures, a number with its thousands set apart as one word.
     */
    private fun wordsOf(text: String): List<String> = TextKit.tokens(text)

    /**
     * The words given, when they are more than the words expected: the little words are dropped first ("la photosynthèse"
     * answers "photosynthèse"). If that leaves nothing, the words are kept as they were.
     */
    private fun givenWords(given: List<String>, expectedCount: Int, language: String): List<String> {
        if (given.size <= expectedCount) return given
        val content = given.filter { !TextKit.isFunctionWord(it, language) }
        return content.ifEmpty { given }
    }

    /**
     * The blank is one figure and the answer holds it exactly once, with no other number and at most [Thresholds.CLOZE_FIGURE_OTHER_WORDS_MAX]
     * other words. A figure glued to letters ("4kg") is the figure and one word; letters with a figure inside ("co2") are another
     * number, and any second number, equal or not, is refused: "4 ou 5" does not say which.
     */
    private fun givesTheFigure(expected: List<String>, given: List<String>): Boolean {
        if (expected.size != 1 || !plainFigure.matches(TextKit.number(expected[0]))) return false
        val wanted = TextKit.number(expected[0])
        var found = 0
        var others = 0
        for (token in given) {
            val lead = leadingFigure.find(token)
            if (lead == null) {
                if (token.any { it.isDigit() }) return false
                others++
                continue
            }
            val rest = token.substring(lead.value.length)
            if (rest.any { it.isDigit() } || TextKit.number(lead.value) != wanted) return false
            found++
            if (rest.isNotEmpty()) others++
        }
        return found == 1 && others <= Thresholds.CLOZE_FIGURE_OTHER_WORDS_MAX
    }

    /**
     * The words given, glued together with nothing between them, are the one word expected: "CO 2" for "CO2", "H 2 O" for "H2O".
     * Compared as [TextKit.number] writes a word with a figure, else folded (no accents, no case). No edit is forgiven on the
     * glued word. A blank that is only a figure is not read this way: "12 3" is not "123".
     */
    private fun typedInPieces(expected: List<String>, given: List<String>): Boolean {
        if (expected.size != 1 || given.size < 2) return false
        val word = expected[0]
        if (word.none { it.isLetter() }) return false
        val glued = given.joinToString("")
        if (word.any { it.isDigit() } || glued.any { it.isDigit() }) return TextKit.number(word) == TextKit.number(glued)
        return Words.fold(word).replace(" ", "") == Words.fold(glued).replace(" ", "")
    }

    private fun matches(expected: String, given: String, language: String): Boolean {
        if (expected.any { it.isDigit() } || given.any { it.isDigit() }) return TextKit.number(expected) == TextKit.number(given)
        val a = Words.fold(expected)
        val b = Words.fold(given)
        if (a == b) return true
        // The same stem, as written or without accents (a French stem depends on the accents, and an answer may be typed without).
        val stems = setOf(Words.stem(expected, language), Words.stem(a, language))
        if (Words.stem(given, language) in stems || Words.stem(b, language) in stems) return true
        // One wrong letter in a long word, and never the first one.
        return a.length >= Thresholds.CLOZE_ONE_EDIT_MIN_LENGTH && b.isNotEmpty() && a[0] == b[0] && distance(a, b) <= 1
    }

    /**
     * When the blank is a figure and the answer gives it in letters, the word that names the number is read as that number
     * ("quatre" for "4", "twenty" for "20"). Only when the answer holds no figure (in "environ 4 sur dix", "dix" is a word
     * beside the figure, not a second number) and names one number only ("quatre-vingts" is not four). "un", "une" and "one"
     * are read so only when they are the whole answer: elsewhere they are articles.
     */
    private fun inFigures(expected: List<String>, typed: List<String>): List<String> {
        if (expected.size != 1 || !plainFigure.matches(TextKit.number(expected[0]))) return typed
        if (typed.any { word -> word.any { it.isDigit() } }) return typed
        if (typed.count { Words.fold(it).removeSuffix("s") in NUMBER_WORDS || Words.fold(it) in NUMBER_WORDS } != 1) return typed
        return typed.map { word ->
            val folded = Words.fold(word)
            if (folded in ARTICLE_NUMBERS && typed.size > 1) word else NUMBER_WORDS[folded] ?: word
        }
    }

    /**
     * The optimal string alignment distance: the fewest letters to add, drop or change, or pairs of neighbouring letters to
     * swap, to turn [a] into [b], each counting one. Swapping two neighbours is the commonest slip of a typing finger.
     */
    private fun distance(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) best = minOf(best, d[i - 2][j - 2] + 1)
                d[i][j] = best
            }
        }
        return d[a.length][b.length]
    }

    private val ARTICLE_NUMBERS = setOf("un", "une", "one")

    /** The numbers a reader writes in letters, in French and in English, as one word (accents folded). */
    private val NUMBER_WORDS: Map<String, String> =
        mapOf(
            "zero" to "0", "un" to "1", "une" to "1", "deux" to "2", "trois" to "3", "quatre" to "4", "cinq" to "5", "six" to "6",
            "sept" to "7", "huit" to "8", "neuf" to "9", "dix" to "10", "onze" to "11", "douze" to "12", "treize" to "13",
            "quatorze" to "14", "quinze" to "15", "seize" to "16", "vingt" to "20", "trente" to "30", "quarante" to "40",
            "cinquante" to "50", "soixante" to "60", "cent" to "100", "mille" to "1000",
            "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5", "seven" to "7", "eight" to "8",
            "nine" to "9", "ten" to "10", "eleven" to "11", "twelve" to "12", "thirteen" to "13", "fourteen" to "14",
            "fifteen" to "15", "sixteen" to "16", "seventeen" to "17", "eighteen" to "18", "nineteen" to "19", "twenty" to "20",
            "thirty" to "30", "forty" to "40", "fifty" to "50", "sixty" to "60", "seventy" to "70", "eighty" to "80",
            "ninety" to "90", "hundred" to "100", "thousand" to "1000",
        )

    /** A number as [TextKit.number] writes it: figures with an optional decimal part. */
    private val plainFigure = Regex("\\d+(\\.\\d+)?")

    /** The figure a token begins with, separators inside it included ("3,5" in "3,5kg"). */
    private val leadingFigure = Regex("^\\d+(?:[.,]\\d+)*")
}
