package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Scoreboard
import java.time.ZoneId

/** The board, replayed from the log. Body: work package 1. */
object ScoreboardBuilder {
    @Suppress("UNUSED_PARAMETER")
    fun build(events: List<FeedEvent>, states: List<FactState>, supply: Map<Long, Int>, prefs: EngagementPrefs, now: Long, zone: ZoneId): Scoreboard = TODO("WP1")
}
