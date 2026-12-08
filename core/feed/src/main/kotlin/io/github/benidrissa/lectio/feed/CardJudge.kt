package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Judgement
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.text.Words

/**
 * Judges a free answer to a card by the keys it shares with the expected answer (stems of content words, numbers as numbers):
 * saying it in other words, in another case or with other accents does not matter, forgetting a number does. Without a
 * self grade the rules decide. With one, a long answer takes the stricter of the two; a short one is self-graded, and the
 * rules coverage is still reported. A self grade that is not RIGHT, PARTIAL or WRONG is ignored.
 */
object CardJudge : KindJudge {
    /** Note of a judgement where the rules found almost nothing and the person said right. */
    const val DISAGREEMENT_NOTE: String = "disagreement"

    /** Note of a judgement where the answer was right but buried in many other words (a list of guesses): it is only partly right. */
    const val DILUTED_NOTE: String = "diluted"

    override fun judge(item: FeedItem, attempt: FeedAttempt, language: String): Judgement {
        // A key is found under any of its forms: the answer may be typed without its accents.
        val wantedForms = TextKit.keyForms(item.expected, language)
        val wanted = wantedForms.keys.toList()
        // The little words of the answer are heard only when it is about as short as the expected one: "sur" for "Sûr" is the
        // word typed without its accent; "sur" inside a sentence is the preposition, and must not make a wrong answer right.
        // Single letters (an elision: "c'est sur") are not counted on either side.
        fun length(text: String): Int = TextKit.words(text).count { it.length > 1 }
        val terse = length(attempt.text) <= length(item.expected) + Thresholds.LITTLE_WORD_SLACK
        val said = TextKit.saidForms(attempt.text, language, littleWords = terse)
        val matched = wanted.filter { key -> wantedForms.getValue(key).any { it in said } }
        val coverage = if (wanted.isEmpty()) littleWordsCoverage(item.expected, attempt.text) else matched.size.toFloat() / wanted.size
        val numberMissing = wanted.any { TextKit.isNumber(it) && it !in matched }
        val rulesRaw = rulesVerdict(wanted.size, matched.size, coverage, numberMissing)
        // A right answer drowned among many words that are not the question's can have been guessed: at most partly right.
        val diluted = rulesRaw == Verdict.RIGHT && isDiluted(item, attempt, language, wantedForms, matched)
        val rules = if (diluted) Verdict.PARTIAL else rulesRaw
        val note = if (diluted) DILUTED_NOTE else null

        val self = attempt.selfGrade?.takeIf { it == Verdict.RIGHT || it == Verdict.PARTIAL || it == Verdict.WRONG }
        if (self == null) return Judgement(rules, EvidenceClass.RULES, AiEngineKind.RULES, coverage, matched, note)
        if (!item.longAnswer) return Judgement(self, EvidenceClass.SELF, AiEngineKind.RULES, coverage, matched)
        if (rules == Verdict.WRONG && coverage < Thresholds.DISAGREEMENT_COVERAGE && self == Verdict.RIGHT) {
            return Judgement(Verdict.PARTIAL, EvidenceClass.SELF, AiEngineKind.RULES, coverage, matched, DISAGREEMENT_NOTE)
        }
        return Judgement(stricter(rules, self), EvidenceClass.SELF, AiEngineKind.RULES, coverage, matched, note)
    }

    /**
     * A short expected answer (1 to [Thresholds.DILUTED_MAX_EXPECTED_KEYS] keys) found inside an attempt that says at least
     * [Thresholds.DILUTED_MIN_SAID_KEYS] different content keys beside the question's, and at least
     * [Thresholds.DILUTED_SAID_PER_FOUND] times as many as the expected keys found. An entry of the attempt counts when the question does not say it, or
     * when it is one of the expected keys found (even if the question says it too). Saying the question again, or a short
     * explanation, never dilutes.
     */
    private fun isDiluted(
        item: FeedItem,
        attempt: FeedAttempt,
        language: String,
        wantedForms: Map<String, Set<String>>,
        matched: List<String>,
    ): Boolean {
        if (wantedForms.isEmpty() || wantedForms.size > Thresholds.DILUTED_MAX_EXPECTED_KEYS) return false
        val matchedForms = HashSet<String>()
        for (key in matched) matchedForms.addAll(wantedForms.getValue(key))
        val questionSays = TextKit.saidForms(item.prompt, language, littleWords = false)
        val counted =
            TextKit.keyForms(attempt.text, language).values.count { forms ->
                forms.any { it in matchedForms } || forms.none { it in questionSays }
            }
        return counted >= maxOf(Thresholds.DILUTED_MIN_SAID_KEYS, Thresholds.DILUTED_SAID_PER_FOUND * matched.size)
    }

    /**
     * An expected answer made of little words only ("Oui", "Non", "Pas du tout") has no key: it is right when the attempt
     * begins with it, word for word ("Oui, effectivement" for "Oui"; not "Non... oui"). An expected answer without any word
     * falls back to the folded text. A first article is left out on both sides when more words follow ("L'été" is answered by
     * "été", "Le même" by "même"); nothing else is, so "il faut" does not answer "Il y a".
     */
    private fun littleWordsCoverage(expected: String, given: String): Float {
        val all = TextKit.words(expected)
        if (all.isEmpty()) return if (Words.fold(expected) == Words.fold(given)) 1f else 0f
        val wanted = withoutLeadingArticle(all)
        val said = withoutLeadingArticle(TextKit.words(given))
        return if (said.size >= wanted.size && said.subList(0, wanted.size) == wanted) 1f else 0f
    }

    /**
     * The words without the articles and single letters they begin with, as long as a word follows: "L'été", "été" and
     * "à l'été" are one answer, and so are "Le même" and "même".
     */
    private fun withoutLeadingArticle(words: List<String>): List<String> {
        var from = 0
        while (from < words.size - 1 && (words[from].length == 1 || words[from] in ARTICLES)) from++
        return words.subList(from, words.size)
    }

    private val ARTICLES = setOf("le", "la", "les", "l", "un", "une", "des", "du", "de", "d", "the", "a", "an")

    private fun rulesVerdict(wantedCount: Int, matchedCount: Int, coverage: Float, numberMissing: Boolean): Verdict {
        val raw =
            when {
                wantedCount == 0 -> if (coverage >= 1f) Verdict.RIGHT else Verdict.WRONG
                wantedCount <= Thresholds.CARD_ALL_STEMS_UP_TO ->
                    if (matchedCount == wantedCount) Verdict.RIGHT else if (matchedCount > 0) Verdict.PARTIAL else Verdict.WRONG
                coverage >= Thresholds.CARD_RIGHT_COVERAGE -> Verdict.RIGHT
                coverage >= Thresholds.CARD_PARTIAL_COVERAGE -> Verdict.PARTIAL
                else -> Verdict.WRONG
            }
        return if (raw == Verdict.RIGHT && numberMissing) Verdict.PARTIAL else raw
    }

    /** The lower of two verdicts, in the order RIGHT > PARTIAL > WRONG. */
    private fun stricter(a: Verdict, b: Verdict): Verdict = if (rank(a) <= rank(b)) a else b

    private fun rank(verdict: Verdict): Int =
        when (verdict) {
            Verdict.RIGHT -> 2
            Verdict.PARTIAL -> 1
            else -> 0
        }
}
