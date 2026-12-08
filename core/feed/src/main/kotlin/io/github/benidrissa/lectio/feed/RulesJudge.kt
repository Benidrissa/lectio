package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Judgement
import io.github.benidrissa.lectio.model.Verdict

/** Judges one kind of item without a model. */
fun interface KindJudge {
    fun judge(item: FeedItem, attempt: FeedAttempt, language: String): Judgement
}

/** The judge by rules. It hands the attempt to the judge of the item's kind. */
object RulesJudge {
    // One line per kind. Work package 1 registers CARD, work package 3 adds CLOZE: one line each, nothing else changes here.
    private val judges: Map<ItemKind, KindJudge> =
        mapOf(
            ItemKind.CARD to CardJudge,
        )

    /**
     * The judgement of [attempt] on [item], in [language] (the language of the fact). A kind with no judge yet is answered
     * WRONG with the note "no judge" rather than an exception: the feed must never crash on a kind it does not know.
     */
    fun judge(item: FeedItem, attempt: FeedAttempt, language: String): Judgement =
        judges[item.kind]?.judge(item, attempt, language)
            ?: Judgement(Verdict.WRONG, EvidenceClass.RULES, AiEngineKind.RULES, note = "no judge")

    /**
     * Whether the person may say "ma réponse était juste": the rules found the answer partly right or wrong, and found enough
     * of it ([Thresholds.CONTEST_MIN_COVERAGE]) for a doubt to be reasonable. A verdict by self-grading is never contested.
     */
    @Suppress("UNUSED_PARAMETER")
    fun contestable(item: FeedItem, attempt: FeedAttempt, judgement: Judgement): Boolean =
        (judgement.verdict == Verdict.PARTIAL || judgement.verdict == Verdict.WRONG) &&
            judgement.evidence == EvidenceClass.RULES &&
            judgement.coverage >= Thresholds.CONTEST_MIN_COVERAGE
}
