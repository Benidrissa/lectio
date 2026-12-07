package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.SessionRecord

/** The plan proposed instead of the rules' own, with the figures that justify it (shown to the person as they are). */
internal class Tuned(
    val plan: ReadingPlan,
    val title: String,
    val baseTitle: String,
    /** Sessions with the rules' plan judged "pas utile", and how many of that plan's sessions were rated at all. */
    val baseNotUseful: Int,
    val baseRated: Int,
    /** Sessions with the new plan judged "utile", and how many of that plan's sessions were rated at all. */
    val useful: Int,
    val rated: Int,
)

/**
 * The gradual adaptation of design 2.4 ("Amélioration progressive"), deterministic and cautious:
 *
 * - it only looks at sessions of the same situation: same type of document, same goal, same time bucket, and rated;
 * - it only changes the rules' plan when that plan was judged "pas utile" at least twice and more often than "utile", and another plan was
 *   judged "utile" more often than "pas utile" (so never from fewer than three ratings, two of which are the rules' plan's);
 * - a narrative never gets a technique, so it is never tuned.
 */
internal object Personalization {
    const val MIN_NOT_USEFUL = 2

    private class Tally(val plan: ReadingPlan, val useful: Int, val notUseful: Int, val lastStartedAt: Long) {
        val rated: Int get() = useful + notUseful
        val net: Int get() = useful - notUseful
    }

    /**
     * Two plans that differ only by listening, or by the part of the document they cover, are the same method: neither the voice nor the
     * chapter chosen changes which techniques were used.
     */
    private fun key(plan: ReadingPlan): ReadingPlan = plan.copy(listen = false, firstBlock = null, lastBlock = null)

    fun tune(situation: Situation, base: Choice, history: List<SessionRecord>): Tuned? {
        if (situation.type == DocType.NARRATIVE) return null
        val relevant =
            history.filter {
                it.rating != null && it.docType == situation.type && it.goal == situation.goal && TimeBucket.of(it.minutes) == situation.bucket
            }
        if (relevant.size < MIN_NOT_USEFUL) return null

        val tallies =
            relevant.groupBy { key(it.plan) }.map { (plan, sessions) ->
                Tally(
                    plan = plan,
                    useful = sessions.count { it.rating == SessionRating.USEFUL },
                    notUseful = sessions.count { it.rating == SessionRating.NOT_USEFUL },
                    lastStartedAt = sessions.maxOf { it.startedAt },
                )
            }
        val basePlan = key(base.plan)
        val own = tallies.firstOrNull { it.plan == basePlan } ?: return null
        if (own.notUseful < MIN_NOT_USEFUL || own.notUseful <= own.useful) return null

        val best =
            tallies
                .filter { it.plan != basePlan && it.useful >= 1 && it.net > 0 }
                .sortedWith(
                    compareByDescending<Tally> { it.net }
                        .thenByDescending { it.useful }
                        .thenByDescending { it.lastStartedAt }
                        .thenBy { it.plan.toString() },
                )
                .firstOrNull() ?: return null

        return Tuned(
            plan = best.plan,
            title = Explanations.title(best.plan),
            baseTitle = base.title ?: Explanations.title(base.plan),
            baseNotUseful = own.notUseful,
            baseRated = own.rated,
            useful = best.useful,
            rated = best.rated,
        )
    }
}
