package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.benidrissa.lectio.app.reminders.NudgeJobs
import io.github.benidrissa.lectio.app.reminders.NudgeMemory
import io.github.benidrissa.lectio.app.reminders.NudgePlanning
import io.github.benidrissa.lectio.app.reminders.NudgePoster
import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.Nudge
import io.github.benidrissa.lectio.feed.NudgeChannel
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FactLevel
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FakeSettings
import io.github.benidrissa.lectio.testing.FeedSamples
import kotlinx.coroutines.Dispatchers
import java.time.ZoneId

internal const val HOUR_MS = 3_600_000L

/** Midnight UTC of a fixed day. */
internal val DAY0: Long = 1_800_000_000_000L / 86_400_000L * 86_400_000L

internal class RecordingJobs : NudgeJobs {
    var current: List<Nudge> = emptyList()
    var replaced = 0
    var cancelled = 0
    var lastNow = 0L

    override fun replace(nudges: List<Nudge>, now: Long) {
        replaced++
        current = nudges
        lastNow = now
    }

    override fun cancelAll() {
        cancelled++
        current = emptyList()
    }
}

internal class FakePoster(var allowed: Boolean = true) : NudgePoster {
    val posted = mutableListOf<Nudge>()

    override fun canPost(channel: NudgeChannel) = allowed

    override fun post(nudge: Nudge) {
        posted += nudge
    }
}

/** A phone at 10:00 UTC with Flux on, reminders on at 18:00, an idea due and a streak of 3 days at risk. */
internal class NudgeRig(startAt: Long = DAY0 + 10 * HOUR_MS, service: FakeFeedService? = FakeFeedService()) {
    val context: Context = ApplicationProvider.getApplicationContext()
    var now = startAt
    var zone: ZoneId = ZoneId.of("UTC")
    val service: FakeFeedService? = service
    val settings = FakeSettings()
    val memory = NudgeMemory(context.getSharedPreferences("nudge_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() })
    val jobs = RecordingJobs()
    val poster = FakePoster()

    init {
        service?.states = listOf(FactState(FactId("a"), FactLevel.TRIED, 1, null, DAY0, 1f, false))
    }

    fun build(feed: io.github.benidrissa.lectio.model.FeedService?) =
        NudgePlanning(feed, settings, memory, jobs, poster, clock = { now }, zone = { zone }, boardTimeoutMs = 300, dispatcher = Dispatchers.Unconfined)

    /** The planning over the service of the rig; replace it to plan over something else (a service that is absent, unreadable...). */
    var planning: NudgePlanning = build(service)

    fun today(): Long = DayClock.dayOf(now, zone)

    fun at(hour: Int, minute: Int = 0): Long = DAY0 + hour * HOUR_MS + minute * 60_000L

    fun planned(kind: io.github.benidrissa.lectio.feed.NudgeKind): Nudge? = jobs.current.firstOrNull { it.kind == kind }
}

internal val board get() = FeedSamples.board()
