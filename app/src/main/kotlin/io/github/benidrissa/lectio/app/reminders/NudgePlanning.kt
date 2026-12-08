package io.github.benidrissa.lectio.app.reminders

import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.Nudge
import io.github.benidrissa.lectio.feed.NudgeChannel
import io.github.benidrissa.lectio.feed.NudgeInput
import io.github.benidrissa.lectio.feed.NudgeKind
import io.github.benidrissa.lectio.feed.NudgePlanner
import io.github.benidrissa.lectio.feed.NudgeThresholds
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.model.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId

/** The one-time jobs of the reminders. The real one is [WorkNudgeJobs]; tests bring their own. */
internal interface NudgeJobs {
    /** Makes [nudges] the planned reminders: those not yet planned are enqueued, those planned and no longer wanted are cancelled. */
    fun replace(nudges: List<Nudge>, now: Long)

    /** Cancels every reminder that is waiting. A reminder that is running is left to finish. */
    fun cancelAll()
}

/** Where a reminder is shown. The real one is [AndroidNudgePoster]; tests bring their own. */
internal interface NudgePoster {
    /** True when a notification of [channel] would show: the permission is granted and the channel is not switched off. */
    fun canPost(channel: NudgeChannel): Boolean

    fun post(nudge: Nudge)
}

enum class NudgeFireOutcome { SHOWN, SILENT, NOT_ALLOWED, NO_DATA, ALREADY_TRIED, FAILED }

/**
 * The Android side of the reminders: it gives the planner what it reads, schedules what it returns, and shows a reminder when its
 * moment has come if the planner still agrees. It re-implements no rule: every decision about whether, when and what is the planner's.
 * What is its own is the plumbing, and one safety: once a reminder was attempted, no reminder of the same sort (that of the reader's
 * hour, or that of the run of days) is planned again for that day, shown or not, and nothing is planned while it could not be shown,
 * so that a reminder due "now" cannot make the phone wake up in a loop.
 *
 * Everything runs off the main thread and one thing at a time. Flux absent or switched off leaves no job. When Flux is there but
 * cannot be read just now, what is planned stays: each reminder asks again when it fires, and stays silent if it still cannot read.
 */
internal class NudgePlanning(
    private val service: FeedService?,
    private val settings: SettingsRepository,
    private val memory: NudgeMemory,
    private val jobs: NudgeJobs,
    private val poster: NudgePoster,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** How long the board is waited for; without it nothing is planned. */
    private val boardTimeoutMs: Long = BOARD_TIMEOUT_MS,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val lock = Mutex()

    /** Plans again from what is known now. */
    suspend fun plan() = guarded(Unit) { planLocked() }

    /** The reader has the app open: coming to the front, or leaving it. Recorded, then planned again. */
    suspend fun appSeen() =
        guarded(Unit) {
            memory.recordOpen(clock())
            planLocked()
        }

    /**
     * "Pas ce soir": nothing more today. The day is written at once, before any planning that is under way has finished: a
     * reminder that fires in the meantime reads it and stays silent.
     */
    suspend fun skipTonight() {
        withContext(dispatcher) { memory.skippedDay = DayClock.dayOf(clock(), zone()) }
        guarded(Unit) { planLocked() }
    }

    /**
     * "Plus de rappels": the mode becomes none and every waiting reminder is cancelled, even if the preference cannot be written.
     * The preference is written first, outside the queue of plannings: whatever is being planned at that moment, every reminder
     * that fires afterwards reads "none", even if this process is stopped before the jobs are cancelled.
     */
    suspend fun stopReminders() {
        try {
            withContext(dispatcher) { service?.updatePrefs { it.copy(nudges = NudgeMode.NONE) } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The jobs are cancelled all the same.
        }
        guarded(Unit) { jobs.cancelAll() }
    }

    /** The moment of [planned] has come. Always returns; a reminder that did not show is not worth a retry. */
    suspend fun fire(planned: Nudge): NudgeFireOutcome =
        guarded(NudgeFireOutcome.FAILED) {
            val now = clock()
            val day = DayClock.dayOf(planned.at, zone())
            if (sort(planned.kind) to day in tried(now)) return@guarded NudgeFireOutcome.ALREADY_TRIED
            // Written before anything else: whatever happens next, no reminder of this sort is planned again for that day.
            memory.recordAttempt(planned.kind, day, now)
            val outcome = try { showIfStillTrue(planned, now) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { NudgeFireOutcome.FAILED }
            try { planLocked() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
            outcome
        }

    private suspend fun showIfStillTrue(planned: Nudge, now: Long): NudgeFireOutcome {
        val input = readInput(now) ?: return NudgeFireOutcome.NO_DATA
        val fresh = NudgePlanner.recheck(planned, now, input) ?: return NudgeFireOutcome.SILENT
        if (!poster.canPost(fresh.channel)) return NudgeFireOutcome.NOT_ALLOWED
        poster.post(fresh)
        memory.recordShown(fresh.kind, now)
        service?.updatePrefs { it.copy(lastNudgeDay = DayClock.dayOf(now, zone())) }
        return NudgeFireOutcome.SHOWN
    }

    private suspend fun planLocked() {
        val now = clock()
        if (service == null) {
            jobs.cancelAll()
            return
        }
        // Flux is there but cannot be read just now (a slow start, a database that does not open): what is planned stays.
        val input = readInput(now) ?: return
        val tried = tried(now)
        val wanted =
            NudgePlanner.next(now, input).filter { (sort(it.kind) to DayClock.dayOf(it.at, input.zone)) !in tried && poster.canPost(it.channel) }
        jobs.replace(wanted, now)
    }

    /**
     * The two sorts of reminder of a day, which are also the two channels: the one of the run of days, and the one of the reader's
     * hour, whatever it says (the planner chooses its words at the last moment, so its kind may change between two plans).
     */
    private fun sort(kind: NudgeKind): NudgeChannel = if (kind == NudgeKind.STREAK_IN_DANGER) NudgeChannel.STREAK else NudgeChannel.APPOINTMENT

    private fun tried(now: Long): Set<Pair<NudgeChannel, Long>> = memory.attempted(now).map { (kind, day) -> sort(kind) to day }.toSet()

    /** What the planner reads as of [now], or null when Flux is absent or something cannot be read. Counts the reminders ignored. */
    private suspend fun readInput(now: Long): NudgeInput? {
        val service = service ?: return null
        return try {
            val prefs = service.prefs()
            val app = settings.current()
            val board = withTimeoutOrNull(boardTimeoutMs) { service.board.first() } ?: return null
            val facts = service.facts()
            val ignored = settleIgnored(service, prefs.ignoredNudges, now)
            NudgeInput(prefs.copy(ignoredNudges = ignored), app.remindersEnabled, app.reminderHour, board, facts, memory.history(now), zone())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** The count of ignored reminders, once per reminder shown, when its fate is known, as [NudgePlanner.ignoredAfter] says. */
    private suspend fun settleIgnored(service: FeedService, before: Int, now: Long): Int {
        val opens = memory.opens(now)
        val counted = memory.counted(now)
        var count = before
        val settled = ArrayList<Long>()
        for (record in memory.shown(now).sortedBy { it.shownAt }) {
            if (record.shownAt in counted) continue
            count = NudgePlanner.ignoredAfter(count, record.shownAt, opens, now)?.also { settled += record.shownAt } ?: count
        }
        if (settled.isEmpty()) return before
        if (count != before) service.updatePrefs { it.copy(ignoredNudges = count) }
        // Three in a row for the first time: the Flux screen will ask once whether there should be fewer, even if the opening
        // that lets it ask brings the count back to zero.
        if (count >= NudgeThresholds.IGNORED_BACK_OFF && before < NudgeThresholds.IGNORED_BACK_OFF) memory.fewerPending = true
        memory.markCounted(settled, now)
        return count
    }

    private suspend fun <T> guarded(onFailure: T, block: suspend () -> T): T =
        withContext(dispatcher) {
            lock.withLock {
                try {
                    block()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    onFailure
                }
            }
        }

    companion object {
        /** Long enough for a process that a job has just started to open its databases; a job has minutes, not seconds. */
        const val BOARD_TIMEOUT_MS: Long = 10_000L
    }
}

/**
 * True when Flux is on, so that its reminders replace the daily review reminder (whatever the reminder mode, "none" included). False
 * when Flux is off or absent, and when its preferences cannot be read: the old reminder then behaves as it always did.
 */
internal suspend fun fluxReplacesReviewReminder(service: FeedService?): Boolean =
    try {
        service?.prefs()?.enabled == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

/**
 * Flux as the settings are given it: the same service, and [replan] after each change of its preferences (the reminder mode, the
 * quiet hours, a pause), so that what the person has just chosen holds at once and not only when the app is left.
 */
internal class ReplanningFeedService(private val inner: FeedService, private val replan: () -> Unit) : FeedService by inner {
    override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) {
        try {
            inner.updatePrefs(transform)
        } finally {
            replan()
        }
    }
}
