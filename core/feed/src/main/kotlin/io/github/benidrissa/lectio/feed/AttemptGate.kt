package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.ItemKind

/** The gate before any point: null when the attempt is one, else the reason, in French, why it is rejected. */
object AttemptGate {
    /** The reason shown for every refusal but two: junk, a copy, a repeat, a paste, too short. */
    const val REJECTED_REASON: String = "Réponse recopiée ou trop courte : reformulez avec vos mots."

    /** The reason shown when a card is answered with a list of guesses: many different words where one answer was asked. */
    const val GUESS_LIST_REASON: String = "Trop de réponses différentes : donnez-en une seule."

    /** The reason shown when the text was on screen while the person answered. */
    const val SOURCE_VISIBLE_REASON: String = "Le texte était visible : cette réponse ne compte pas."

    /**
     * Null when [attempt] counts as an attempt, else the reason why not. The checks run in this order and the first that fails
     * decides: declined (never refused here: the caller handles it), source visible, blank, too few words, too many repeated
     * words, too few words made of letters (a number counts as one when the expected answer holds a number), a text already
     * given on another fact ([recentTextHashes]), a copy of the question, a copy of the source sentence or a paste, and, for a
     * card, a salad of keywords or a list of guesses. A paste is refused whatever the mode; the caller sets `pasted` only
     * for typed text.
     *
     * The repeat test bears only on texts of at least [Thresholds.CARD_MIN_WORDS] words: a short right answer ("Paris", "oui",
     * "1914") is the answer to more than one question, and giving it twice is no canned text. The repeat test is exact: the same
     * words in the same order (case, accents and punctuation aside), not a text that looks like an earlier one.
     *
     * A text is refused with one of two reasons (or [SOURCE_VISIBLE_REASON]): [GUESS_LIST_REASON] when a card is answered with a
     * list of guesses, [REJECTED_REASON] for every other check.
     */
    fun check(item: FeedItem, attempt: FeedAttempt, recentTextHashes: Set<Long>): String? {
        if (attempt.declined) return null
        if (attempt.sourceVisible) return SOURCE_VISIBLE_REASON
        if (attempt.text.isBlank()) return REJECTED_REASON
        // An answer written with signs ("==", "->") has no words to count: the judge compares it as written.
        if (TextKit.isSymbolicAnswer(item.expected, item.fact.language)) return null
        val words = TextKit.words(attempt.text)
        // Counted at the grain of the keys: "10km" is two terms, like "10 km", which the judge reads as the same answer.
        if (TextKit.termCount(attempt.text) < maxOf(item.minWords, 1)) return REJECTED_REASON
        if (repeatedShare(words) > Thresholds.MAX_REPEATED_TOKEN_SHARE.toDouble()) return REJECTED_REASON
        if (alphabeticShare(words, TextKit.words(item.expected).any { it.any(Char::isDigit) }) < Thresholds.MIN_ALPHABETIC_TOKEN_SHARE.toDouble()) return REJECTED_REASON
        if (words.size >= Thresholds.CARD_MIN_WORDS && TextKit.hash(attempt.text) in recentTextHashes) return REJECTED_REASON
        if (copiesQuestion(words, item, attempt.text)) return REJECTED_REASON
        if (AntiCopy.rejects(attempt.text, item.fact.sentence, attempt.pasted)) return REJECTED_REASON
        if (item.kind == ItemKind.CARD && isKeywordSalad(attempt.text, item)) return REJECTED_REASON
        if (item.kind == ItemKind.CARD && isGuessList(attempt.text, item)) return GUESS_LIST_REASON
        return null
    }

    /** The stable number kept of a text in [FeedEvent.textHash] (0 only for a text without words). */
    fun hash(text: String): Long = TextKit.hash(text)

    /**
     * The hashes the next attempt on [factId] is compared with: the `textHash` of the last [Thresholds.RECENT_ATTEMPTS] events
     * that belong to another fact and have a hash. The same right answer to the same question a week later is not a repeat, so
     * the events of [factId] itself are left out. Events are taken in the order of their ids when all differ from 0, else of `at`.
     */
    fun recentHashes(events: List<FeedEvent>, factId: FactId): Set<Long> {
        val ordered =
            if (events.all { it.id != 0L }) events.sortedWith(compareBy({ it.id }, { it.at })) else events.sortedBy { it.at }
        return ordered
            .filter { it.factId != factId && it.textHash != 0L }
            .takeLast(Thresholds.RECENT_ATTEMPTS)
            .map { it.textHash }
            .toSet()
    }

    /** The share of the words that repeat an earlier word: 1 minus distinct over total. */
    private fun repeatedShare(words: List<String>): Double = (words.size - words.toSet().size).toDouble() / words.size

    /**
     * The share of the words made of letters only (no digit, no sign). When [numbersAllowed], a word with a figure counts as a
     * word made of letters: the expected answer holds figures, so "1914" and "1915" are answers (the second one is simply judged
     * wrong), and so are "H2O", "CO2" or "B12"; a row of numbers on an answer without figures is still refused.
     */
    private fun alphabeticShare(words: List<String>, numbersAllowed: Boolean): Double =
        words.count { word -> word.all { it.isLetter() } || (numbersAllowed && hasFigure(word)) }.toDouble() / words.size

    /** A word with a figure in it: a number as the toolkit writes it ("1914", "3.5") or a formula ("h2o", "b12"). */
    private fun hasFigure(word: String): Boolean = word.any { it.isDigit() } && word.all { it.isLetterOrDigit() || it == '.' }

    /**
     * A copy of the question: more than [Thresholds.QUESTION_COPY_SHARE] of the words of the attempt are words of the question in
     * the same order, and the attempt adds no content key to the question (every key of the attempt has a form among those the question says).
     * The second condition lets through an answer that says the question again and then gives the answer ("La capitale de la
     * France est Paris"). Only for attempts of at least [Thresholds.CARD_MIN_WORDS] words: a short answer may well reuse two
     * words of the question.
     */
    private fun copiesQuestion(words: List<String>, item: FeedItem, text: String): Boolean {
        if (words.size < Thresholds.CARD_MIN_WORDS) return false
        val common = TextKit.commonInOrder(words, TextKit.words(item.prompt))
        if (common.toDouble() / words.size <= Thresholds.QUESTION_COPY_SHARE.toDouble()) return false
        val language = item.fact.language
        // Typed without accents, a word of the question is still the question's word: it is looked for under all its forms.
        val asked = TextKit.saidForms(item.prompt, language, littleWords = false)
        return TextKit.keyForms(text, language).values.all { forms -> forms.any { it in asked } }
    }

    /**
     * A list of guesses rather than an answer: more different content words than [Thresholds.GUESS_LIST_MIN_KEYS] and than
     * [Thresholds.GUESS_LIST_KEYS_PER_EXPECTED] times those of the expected answer. The judge only counts the expected keys it
     * finds, so twenty capitals would "hold" the right one; a real answer, even one that explains itself, stays far below.
     */
    private fun isGuessList(text: String, item: FeedItem): Boolean {
        val language = item.fact.language
        val said = TextKit.keys(text, language).size
        val wanted = TextKit.keys(item.expected, language).size
        return said > maxOf(Thresholds.GUESS_LIST_MIN_KEYS, Thresholds.GUESS_LIST_KEYS_PER_EXPECTED * wanted)
    }

    /**
     * Many words, nearly all of them keywords of the expected answer, almost no little words: the key stems of the answer thrown
     * together rather than said. Words are read as the judge reads them: a word is a keyword when one of its forms is among the
     * forms of an expected key, so the keywords typed without accents are a salad like the same ones with accents.
     */
    private fun isKeywordSalad(text: String, item: FeedItem): Boolean {
        val language = item.fact.language
        val tokens = TextKit.tokens(text)
        if (tokens.size < Thresholds.SALAD_MIN_WORDS) return false
        val forms = TextKit.keyForms(item.expected, language).values.flatten().toHashSet()
        // A token is a text of one word: its forms are the forms of the word.
        val keywords = tokens.count { token -> TextKit.saidForms(token, language).any { it in forms } }
        val little = tokens.count { TextKit.isFunctionWord(it, language) }
        return keywords.toDouble() / tokens.size >= Thresholds.SALAD_KEYWORD_SHARE.toDouble() &&
            little.toDouble() / tokens.size < Thresholds.SALAD_FUNCTION_WORD_SHARE.toDouble()
    }
}
