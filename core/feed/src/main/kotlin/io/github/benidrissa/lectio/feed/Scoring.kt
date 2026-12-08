package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.PointLine
import io.github.benidrissa.lectio.model.Verdict

/** The points an attempt earns, line by line. The lines sum to the total; an empty list is 0. Body: work package 1. */
object Scoring {
    @Suppress("UNUSED_PARAMETER")
    fun points(
        kind: ItemKind,
        verdict: Verdict,
        evidence: EvidenceClass,
        freshness: Freshness,
        hint: Boolean,
        contested: Boolean,
        gapDays: Float?,
        dailyIndex: Int,
        confidence: Confidence?,
        gold: Boolean,
        doubleDay: Boolean = false,
    ): List<PointLine> = TODO("WP1")
}
