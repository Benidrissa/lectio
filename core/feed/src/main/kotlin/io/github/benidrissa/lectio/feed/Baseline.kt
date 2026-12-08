package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.ReviewGrade

/** One line of the old review log ("Fiches"): card [cardId] was reviewed at [at] (epoch millis) and the person gave [grade]. */
data class ReviewLine(val cardId: Long, val at: Long, val grade: ReviewGrade)

/**
 * "Avant Flux": what the old cards showed, read by the rule of the gap. Shown as "[heldAt7] cartes sur [cardsCompared]" held at
 * a week and "[heldAt30] sur [cardsCompared]" held at a month, among cards reviewed at least twice. These figures rest on the
 * person's own grades, which is why [selfGraded] is always true and the screen says so ("auto-évalué"): they are a starting
 * point to compare with, not a measure.
 */
data class BaselineReport(
    val cardsCompared: Int,
    val heldAt7: Int,
    val heldAt30: Int,
    val selfGraded: Boolean = true,
)

/**
 * The gap rule on the old review log. A card is held at a week (a month) when a review that was not forgotten came at least
 * [Thresholds.BASELINE_WEEK_DAYS] ([Thresholds.BASELINE_MONTH_DAYS]) days after the previous review of the same card: what is proved
 * is that the answer came back after that much time, not that a button was pressed.
 *
 * - The first review of a card proves nothing about time; a card with one review is not in the denominator.
 * - "Easy" makes the next review come later, it does not make time pass: three "Easy" in three days earn nothing.
 * - A forgotten review takes the card down one step (a month to a week, a week to nothing); it is the previous review of the
 *   next one.
 */
object Baseline {
    /** [now] is not needed (the log carries its own dates); it is kept so that every report is built the same way. */
    @Suppress("UNUSED_PARAMETER")
    fun build(reviews: List<ReviewLine>, now: Long): BaselineReport {
        val cards = reviews.groupBy { it.cardId }.values.filter { it.size >= 2 }
        var week = 0
        var month = 0
        for (card in cards) {
            when (standing(card.sortedBy { it.at })) {
                Held.MONTH -> {
                    week++
                    month++
                }
                Held.WEEK -> week++
                Held.NOT_YET -> Unit
            }
        }
        return BaselineReport(cards.size, week, month)
    }

    private enum class Held { NOT_YET, WEEK, MONTH }

    private fun standing(ordered: List<ReviewLine>): Held {
        val weekMillis = Thresholds.BASELINE_WEEK_DAYS.toDouble() * Thresholds.DAY_MILLIS
        val monthMillis = Thresholds.BASELINE_MONTH_DAYS.toDouble() * Thresholds.DAY_MILLIS
        var held = Held.NOT_YET
        var previous: ReviewLine? = null
        for (review in ordered) {
            if (review.grade == ReviewGrade.FORGOT) {
                held = if (held == Held.MONTH) Held.WEEK else Held.NOT_YET
            } else {
                val gap = previous?.let { (review.at - it.at).toDouble() }
                val earned =
                    when {
                        gap == null -> Held.NOT_YET
                        gap >= monthMillis -> Held.MONTH
                        gap >= weekMillis -> Held.WEEK
                        else -> Held.NOT_YET
                    }
                if (earned > held) held = earned
            }
            previous = review
        }
        return held
    }
}
