package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Judgement

/** Judges one kind of item without a model. */
fun interface KindJudge {
    fun judge(item: FeedItem, attempt: FeedAttempt, language: String): Judgement
}

/** The judge by rules. It hands the attempt to the judge of the item's kind. */
object RulesJudge {
    // One line per kind. Work package 1 registers CARD, work package 3 adds CLOZE: one line each, nothing else changes here.
    private val judges: Map<ItemKind, KindJudge> = mapOf()

    fun judge(item: FeedItem, attempt: FeedAttempt, language: String): Judgement =
        (judges[item.kind] ?: TODO("no judge yet for ${item.kind}")).judge(item, attempt, language)
}
