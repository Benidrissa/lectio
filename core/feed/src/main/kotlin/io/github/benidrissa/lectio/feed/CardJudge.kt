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

    override fun judge(item: FeedItem, attempt: FeedAttempt, language: String): Judgement {
        // A key is found under any of its forms: the answer may be typed without its accents.
        val wantedForms = TextKit.keyForms(item.expected, language)
        val wanted = wantedForms.keys.toList()
        val said = TextKit.saidForms(attempt.text, language)
        val matched = wanted.filter { key -> wantedForms.getValue(key).any { it in said } }
        val coverage = if (wanted.isEmpty()) littleWordsCoverage(item.expected, attempt.text) else matched.size.toFloat() / wanted.size
        val numberMissing = wanted.any { TextKit.isNumber(it) && it !in matched }
        val rules = rulesVerdict(wanted.size, matched.size, coverage, numberMissing)

        val self = attempt.selfGrade?.takeIf { it == Verdict.RIGHT || it == Verdict.PARTIAL || it == Verdict.WRONG }
        if (self == null) return Judgement(rules, EvidenceClass.RULES, AiEngineKind.RULES, coverage, matched)
        if (!item.longAnswer) return Judgement(self, EvidenceClass.SELF, AiEngineKind.RULES, coverage, matched)
        if (rules == Verdict.WRONG && coverage < Thresholds.DISAGREEMENT_COVERAGE && self == Verdict.RIGHT) {
            return Judgement(Verdict.PARTIAL, EvidenceClass.SELF, AiEngineKind.RULES, coverage, matched, DISAGREEMENT_NOTE)
        }
        return Judgement(stricter(rules, self), EvidenceClass.SELF, AiEngineKind.RULES, coverage, matched)
    }

    /**
     * An expected answer made of little words only ("Oui", "Non", "Pas du tout") has no key: it is right when the attempt
     * begins with it, word for word ("Oui, effectivement" for "Oui"; not "Non... oui"). An expected answer without any word
     * falls back to the folded text.
     */
    private fun littleWordsCoverage(expected: String, given: String): Float {
        val wanted = TextKit.words(expected)
        if (wanted.isEmpty()) return if (Words.fold(expected) == Words.fold(given)) 1f else 0f
        val said = TextKit.words(given)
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
