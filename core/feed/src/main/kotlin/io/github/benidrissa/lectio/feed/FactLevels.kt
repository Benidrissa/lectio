package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedEvent

/** The level of a fact, replayed from its events. Body: work package 1. */
object FactLevels {
    @Suppress("UNUSED_PARAMETER")
    fun replay(snapshot: FactSnapshot, events: List<FeedEvent>, now: Long): FactState = TODO("WP1")

    @Suppress("UNUSED_PARAMETER")
    fun anchorPoints(from: FactLevel, to: FactLevel, regained: Boolean): Int = TODO("WP1")

    @Suppress("UNUSED_PARAMETER")
    fun transition(prev: FactState, event: FeedEvent, snapshot: FactSnapshot): FactLevel = TODO("WP1")
}
