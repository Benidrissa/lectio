package io.github.benidrissa.lectio.feed.service

/** How many ideas each source gives to the feed, before any cap: what the screen states as the true supply. */
data class FeedSupply(val cards: Int = 0, val questions: Int = 0, val recallIdeas: Int = 0) {
    val total: Int get() = cards + questions + recallIdeas
}

/** Tells what there is to ask. Read only. */
fun interface FeedSupplySource {
    suspend fun supply(now: Long): FeedSupply
}
