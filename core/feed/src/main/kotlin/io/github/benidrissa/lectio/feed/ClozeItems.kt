package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind

/**
 * The sentence with a blank as an item: the sentence of the fact with one word taken out, to be filled in from memory. It
 * needs no question and no answer, so an idea or a quote can be asked this way. The word is chosen by [BlankPicker], the same
 * for the same sentence and seed. The blank gives a cue (the rest of the sentence), so the planner treats it as a light form.
 */
object ClozeFactory : ItemFactory {
    /** What stands in the prompt in place of the word taken out. */
    const val BLANK: String = "_____"

    override fun make(snapshot: FactSnapshot, freshness: Freshness, now: Long, seed: Long): FeedItem? {
        val fact = snapshot.fact
        if (fact.sentence.isBlank()) return null
        val blank = BlankPicker.pick(fact.sentence, fact.language, seed) ?: return null
        return FeedItem(
            key = "${fact.id.value}:${ItemKind.CLOZE.name}:${blank.tokenIndex}",
            fact = fact,
            kind = ItemKind.CLOZE,
            variant = blank.tokenIndex,
            freshness = freshness,
            prompt = fact.sentence.substring(0, blank.start) + BLANK + fact.sentence.substring(blank.end),
            cue = null,
            // The word as written in the text: the judge compares it with the answer, and the screen shows it after the verdict.
            expected = blank.word,
            minWords = Thresholds.CLOZE_MIN_WORDS,
            retrievability = 1f,
            longAnswer = false,
        )
    }
}
