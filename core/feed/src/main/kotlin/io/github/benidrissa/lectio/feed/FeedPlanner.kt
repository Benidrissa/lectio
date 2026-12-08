package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.FeedItem

data class FeedPlan(val items: List<FeedItem>, val reprise: Boolean, val exhausted: Boolean, val payableCount: Int)

/** Chooses the next run. Pure, and the same for the same seed. Body: work package 1. */
object FeedPlanner {
    @Suppress("UNUSED_PARAMETER")
    fun plan(
        snapshots: List<FactSnapshot>,
        states: Map<FactId, FactState>,
        events: List<FeedEvent>,
        prefs: EngagementPrefs,
        now: Long,
        seed: Long,
        size: Int = 5,
    ): FeedPlan = TODO("WP1")
}
