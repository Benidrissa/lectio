package io.github.benidrissa.lectio.feature.feed

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.benidrissa.lectio.feed.service.FeedSupplySource
import io.github.benidrissa.lectio.feed.service.PaceSource
import io.github.benidrissa.lectio.feed.service.QuestSource
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.FeedOutcome
import io.github.benidrissa.lectio.model.FeedRun
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Scoreboard
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

val LocalFeed = staticCompositionLocalOf<FeedService> { error("FeedService not provided") }

/** The true supply, for the lines that state it; null leaves those lines out. */
val LocalFeedSupply = staticCompositionLocalOf<FeedSupplySource?> { null }

/** The quests of the day; null leaves them out of the screen. */
val LocalQuests = staticCompositionLocalOf<QuestSource?> { null }

/** How to adapt a run to the person; null leaves every run as the planner made it. */
val LocalPace = staticCompositionLocalOf<PaceSource?> { null }

/** On the root of FluxScreen, whatever its state. */
const val FluxScreenTag: String = "flux-screen"
const val FluxUnavailableTag: String = "flux-unavailable"

/**
 * A feed that has nothing: what the app provides as [LocalFeed] when the layer could not be built, so that nothing crashes. Its
 * preferences say Flux is off, its run is empty and its writes do nothing. [submit] cannot invent an outcome and throws; the
 * screen never gets there because the run has no card.
 */
object NoFeed : FeedService {
    override val board: Flow<Scoreboard> = emptyFlow()

    override suspend fun nextRun(now: Long, size: Int): FeedRun =
        FeedRun(id = 0, items = emptyList(), reprise = false, exhausted = true, payableCount = 0, nextAppointmentAt = null, nextAppointmentCount = 0)

    override suspend fun submit(item: FeedItem, attempt: FeedAttempt, runId: Long, now: Long): FeedOutcome =
        throw UnsupportedOperationException("Flux is not available")

    override suspend fun skip(item: FeedItem) = Unit

    override suspend fun contest(eventId: Long) = Unit

    override suspend fun flagUseless(item: FeedItem) = Unit

    override suspend fun prefs(): EngagementPrefs = EngagementPrefs(enabled = false)

    override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) = Unit

    override suspend fun facts(): List<FactState> = emptyList()

    override suspend fun events(): List<FeedEvent> = emptyList()
}
