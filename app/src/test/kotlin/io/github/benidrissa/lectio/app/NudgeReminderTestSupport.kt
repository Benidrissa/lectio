package io.github.benidrissa.lectio.app

import io.github.benidrissa.lectio.app.reminders.NudgeJobs
import io.github.benidrissa.lectio.app.reminders.NudgeLife
import io.github.benidrissa.lectio.app.reminders.NudgePlanning
import io.github.benidrissa.lectio.app.reminders.NudgePoster
import io.github.benidrissa.lectio.feed.Nudge
import io.github.benidrissa.lectio.feed.NudgeChannel
import io.github.benidrissa.lectio.model.FeedService
import kotlinx.coroutines.Dispatchers

/** A poster that remembers how long each reminder lives, and how often the shade was emptied. */
internal class LifePoster(var allowed: Boolean = true) : NudgePoster {
    val posted = mutableListOf<Pair<Nudge, NudgeLife?>>()
    var withdrawn = 0

    /** Runs each time the poster is asked whether it can post: lets a test change the world between the recheck and the post. */
    var onCanPost: () -> Unit = {}

    override fun canPost(channel: NudgeChannel): Boolean {
        onCanPost()
        return allowed
    }

    override fun post(nudge: Nudge) {
        posted += nudge to null
    }

    override fun post(nudge: Nudge, life: NudgeLife) {
        posted += nudge to life
    }

    override fun withdrawAll() {
        withdrawn++
    }
}

/** Jobs that also know whether the daily planning exists. */
internal class DailyJobs : NudgeJobs {
    var current: List<Nudge> = emptyList()
    var dailyExists = false
    var ensured = 0
    var dailyCancelled = 0

    override fun replace(nudges: List<Nudge>, now: Long) {
        current = nudges
    }

    override fun cancelAll() {
        current = emptyList()
    }

    override fun ensureDailyPlan() {
        ensured++
        dailyExists = true
    }

    override fun cancelDailyPlan() {
        dailyCancelled++
        dailyExists = false
    }
}

/** The planning of [rig] over its own memory and clock, with the parts a test wants to choose. */
internal fun planningOf(
    rig: NudgeRig,
    poster: NudgePoster,
    jobs: NudgeJobs = rig.jobs,
    service: FeedService? = rig.service,
    foreground: () -> Boolean = { false },
) = NudgePlanning(
    service, rig.settings, rig.memory, jobs, poster,
    clock = { rig.now }, zone = { rig.zone }, boardTimeoutMs = 300, dispatcher = Dispatchers.Unconfined, foreground = foreground,
)
