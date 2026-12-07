package io.github.benidrissa.lectio.feature.document

import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.Technique
import kotlin.math.abs

/* Pure rules of the document sheet: the four time stops and the consistency of a plan the person edits. */

/** The four stops of the time slider, in minutes. The last one means "an hour or more". */
internal val TimeStops: List<Int> = listOf(5, 15, 30, 60)

/** The stop nearest to [minutes], so that a value saved by another screen still lands on the slider (ties go to the shorter). */
internal fun nearestTimeStop(minutes: Int): Int = TimeStops.minBy { abs(it - minutes) }

/**
 * Spaced reviews make cards from verified pre-questions only, so a plan with reviews and no pre-questions cannot work:
 * the reviews are dropped.
 */
internal fun ReadingPlan.consistent(): ReadingPlan = if (spacedReviews && !prequestions) copy(spacedReviews = false) else this

internal fun ReadingPlan.withPrequestions(on: Boolean): ReadingPlan = copy(prequestions = on).consistent()

/** Reviews can only be switched on while pre-questions are on. */
internal fun ReadingPlan.withSpacedReviews(on: Boolean): ReadingPlan = copy(spacedReviews = on).consistent()

internal fun ReadingPlan.withReading(mode: ReadingMode): ReadingPlan = copy(reading = mode)

internal fun ReadingPlan.withRecall(on: Boolean): ReadingPlan = copy(recall = on)

internal fun ReadingPlan.withListen(on: Boolean): ReadingPlan = copy(listen = on)

/** What the plan uses, for the badges: the combined routine first when it is one, then each technique. */
internal fun ReadingPlan.badgeTechniques(): List<Technique> =
    (if (isFullRoutine) listOf(Technique.FULL_ROUTINE) else emptyList()) + techniques()
