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
        // The terms of the answer, as written: "UTF-8" is one term, "la vitamine B12" three. A term typed whole ("UTF8") must be enough.
        val terms = answer.trim().split(Regex("\\s+")).size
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
            // "L'Italie"), and never more than it has terms (a code like "UTF-8" is cut in two keys by the toolkit but typed as one word), never fewer than one.
            minWords = maxOf(1, minOf(Thresholds.CARD_MIN_WORDS, keys, terms)),
            retrievability = 1f,
            longAnswer = words > Thresholds.LONG_ANSWER_WORDS,
        )
    }
}
