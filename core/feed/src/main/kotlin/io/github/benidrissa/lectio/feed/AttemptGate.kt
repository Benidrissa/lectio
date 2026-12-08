package io.github.benidrissa.lectio.feed

import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedItem

/** The gate before any point: null when the attempt is one, else the reason, in French, why it is rejected. Body: work package 1. */
object AttemptGate {
    @Suppress("UNUSED_PARAMETER")
    fun check(item: FeedItem, attempt: FeedAttempt, recentTextHashes: Set<Long>): String? = TODO("WP1")
}
