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
        val said = TextKit.saidForms(attempt.text, language)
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
     * [Thresholds.DILUTED_MIN_SAID_KEYS] different content keys beside the question's, of which less than
     * [Thresholds.DILUTED_PRECISION] are expected ones. An entry of the attempt counts when the question does not say it, or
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
        val questionSays = TextKit.saidForms(item.prompt, language)
        val counted =
            TextKit.keyForms(attempt.text, language).values.count { forms ->
                forms.any { it in matchedForms } || forms.none { it in questionSays }
            }
        return counted >= Thresholds.DILUTED_MIN_SAID_KEYS && matched.size.toFloat() / counted < Thresholds.DILUTED_PRECISION
    }

    /**
     * An expected answer made of little words only ("Oui", "Non", "Pas du tout") has no key: it is right when the attempt
     * begins with it, word for word ("Oui, effectivement" for "Oui"; not "Non... oui"). An expected answer without any word
     * falls back to the folded text. Single letters are left out on both sides ("L'été" is answered by "été"), unless that
     * leaves nothing of the expected answer.
     */
    private fun littleWordsCoverage(expected: String, given: String): Float {
        val all = TextKit.words(expected)
        if (all.isEmpty()) return if (Words.fold(expected) == Words.fold(given)) 1f else 0f
        val longer = all.filter { it.length > 1 }
        val dropSingles = longer.isNotEmpty()
        val wanted = if (dropSingles) longer else all
        val said = TextKit.words(given).let { words -> if (dropSingles) words.filter { it.length > 1 } else words }
        return if (said.size >= wanted.size && said.subList(0, wanted.size) == wanted) 1f else 0f
    }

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
