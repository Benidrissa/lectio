package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind

/**
 * The card as an item: the question of the fact, to be answered in free words from memory. A fact without a question or
 * without an answer cannot be a card. A long answer is counted in words, the minimum asked in content keys. The planner sets the real retrievability afterwards with `copy`.
 */
object CardFactory : ItemFactory {
    override fun make(snapshot: FactSnapshot, freshness: Freshness, now: Long, seed: Long): FeedItem? {
        val fact = snapshot.fact
        val question = fact.question
        val answer = fact.answer
        if (question.isNullOrBlank() || answer.isNullOrBlank()) return null
        val words = TextKit.words(answer).size
        // The content keys of the answer: "L'Italie" and "La Révolution française" have one and two, though they have two and three words.
        val keys = TextKit.keys(answer, fact.language).size
        return FeedItem(
            key = "${fact.id.value}:${ItemKind.CARD.name}:0",
            fact = fact,
            kind = ItemKind.CARD,
            variant = 0,
            freshness = freshness,
            prompt = question,
            cue = null,
            expected = answer,
            // As many words as the answer has content keys when it is short (little words do not count: "Italie" answers
            // "L'Italie"), never fewer than one.
            minWords = maxOf(1, minOf(Thresholds.CARD_MIN_WORDS, keys)),
            retrievability = 1f,
            longAnswer = words > Thresholds.LONG_ANSWER_WORDS,
        )
    }
}
