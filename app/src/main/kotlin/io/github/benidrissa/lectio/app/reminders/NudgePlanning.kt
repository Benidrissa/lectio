package io.github.benidrissa.lectio.app.reminders

import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.Nudge
import io.github.benidrissa.lectio.feed.NudgeChannel
import io.github.benidrissa.lectio.feed.NudgeInput
import io.github.benidrissa.lectio.feed.NudgeKind
import io.github.benidrissa.lectio.feed.NudgePlanner
import io.github.benidrissa.lectio.feed.NudgeThresholds
import io.github.benidrissa.lectio.feed.Thresholds
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedOffer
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
import java.time.LocalDate
import java.time.ZoneId

/** The one-time jobs of the reminders. The real one is [WorkNudgeJobs]; tests bring their own. */
internal interface NudgeJobs {
    /** Makes [nudges] the planned reminders: those not yet planned are enqueued, those planned and no longer wanted are cancelled. */
    fun replace(nudges: List<Nudge>, now: Long)

    /** Cancels every reminder that is waiting. A reminder that is running is left to finish. */
    fun cancelAll()

    /** Makes sure the daily planning job exists (it plans the days to come for a phone that is left alone). Calling it again changes nothing. */
    fun ensureDailyPlan() {}

    /** Cancels the daily planning job: there is nothing to plan while reminders cannot be sent. */
    fun cancelDailyPlan() {}
}

/**
 * How long a notification lives: [timeoutMs] after it is shown it removes itself (the text is true until the day of the game
 * ends), and [day] is the day of the reminder, as the planner counts days, which "Pas ce soir" skips.
 */
internal data class NudgeLife(val timeoutMs: Long, val day: Long) {
    companion object {
        /** The life of a reminder shown at [now]: until the next change of day of the game (at [Thresholds.DAY_ROLLOVER_HOUR]) in [zone]. */
        fun at(now: Long, zone: ZoneId): NudgeLife {
            val day = DayClock.dayOf(now, zone)
            val end = LocalDate.ofEpochDay(day + 1).atTime(Thresholds.DAY_ROLLOVER_HOUR, 0).atZone(zone).toInstant().toEpochMilli()
            return NudgeLife(maxOf(end - now, 1L), day)
        }
    }
}

/** Where a reminder is shown. The real one is [AndroidNudgePoster]; tests bring their own. */
internal interface NudgePoster {
    /** True when a notification of [channel] would show: the permission is granted and the channel is not switched off. */
    fun canPost(channel: NudgeChannel): Boolean

    fun post(nudge: Nudge)

    /** Shows [nudge] and lets it go by itself after [life]. */
    fun post(nudge: Nudge, life: NudgeLife) = post(nudge)

    /** Removes the notifications of every channel, whichever reminder they carry. */
    fun withdrawAll() {}
}

/** [APP_OPEN]: the reader had the app in front when the moment came, so nothing was shown. */
enum class NudgeFireOutcome { SHOWN, SILENT, NOT_ALLOWED, NO_DATA, ALREADY_TRIED, FAILED, APP_OPEN }

/**
 * The Android side of the reminders: it gives the planner what it reads, schedules what it returns, and shows a reminder when its
 * moment has come if the planner still agrees. It re-implements no rule: every decision about whether, when and what is the planner's.
 * What is its own is the plumbing, and one safety: once a reminder was attempted, no reminder of the same sort (that of the reader's
 * hour, or that of the run of days) is planned again for that day, shown or not, and nothing is planned while it could not be shown,
 * so that a reminder due "now" cannot make the phone wake up in a loop.
 *
 * Everything runs off the main thread and one thing at a time. Flux absent or switched off leaves no job. When Flux is there but
 * cannot be read just now, what is planned stays: each reminder asks again when it fires, and stays silent if it still cannot read
 * (the job is then asked to come back, twice at most, before the day's try is counted as used).
 *
 * A reminder does not outlive its truth: the notification removes itself when the day of the game ends, and goes when the reader
 * comes to the app or when reminders are switched off. None is shown while the app is in front.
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
    /** True while the reader has the app in front. Called from any thread, so it must be a flag, not the lifecycle's state. */
    private val foreground: () -> Boolean = { false },
) {
    private val lock = Mutex()

    /** Plans again from what is known now. */
    suspend fun plan() = guarded(Unit) { planLocked() }

    /** The reader has the app open: coming to the front, or leaving it. Recorded, then planned again. */
    suspend fun appSeen() {
        // The reader is here: what was left in the shade goes at once, then again once the queue lets us in (a reminder that was
        // being shown meanwhile).
        withdraw()
        guarded(Unit) {
            memory.recordOpen(clock())
            withdraw()
            planLocked()
        }
    }

    /**
     * "Pas ce soir": nothing more on [day], the day of the reminder as the notification carried it (the day of the tap when it did
     * not): a notification left from yesterday evening and tapped this morning does not silence today. The day is written at once,
     * before any planning that is under way has finished: a reminder that fires in the meantime reads it and stays silent.
     */
    suspend fun skipTonight(day: Long? = null) {
        withContext(dispatcher) {
            val skipped = day ?: DayClock.dayOf(clock(), zone())
            // One day is remembered: an older one never takes the place of a day already skipped.
            memory.skippedDay = maxOf(memory.skippedDay ?: Long.MIN_VALUE, skipped)
        }
        guarded(Unit) { planLocked() }
    }

    /**
     * "Plus de rappels": nothing more is shown or planned, even if the preference cannot be written. The mark is written first, at
     * once and outside the queue of plannings: from then on every planning reads the mode as none and every reminder that is about
     * to be shown stays silent, whatever the stored mode says and whatever lock is held. The preference is written next; the mark
     * goes once it reads none. Both notifications are removed, and the waiting jobs cancelled once the queue lets us in.
     */
    suspend fun stopReminders() {
        withContext(dispatcher) { memory.stopRequested = true }
        withdraw()
        try {
            withContext(dispatcher) { service?.updatePrefs { it.copy(nudges = NudgeMode.NONE) } }
            withContext(dispatcher) { memory.stopRequested = false }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The mark holds until the mode reads none.
        }
        guarded(Unit) {
            jobs.cancelAll()
            withdraw()
        }
    }

    /**
     * The reader chose something in the settings: a mode chosen now must not be overwritten by a stop that could not be written
     * before. Called after their preference was written, before planning again.
     */
    suspend fun preferencesChosen() {
        withContext(dispatcher) {
            memory.stopRequested = false
            // The reader has just decided how many reminders they want: the question about fewer is not put on top of it.
            memory.fewerPending = false
        }
    }

    /**
     * The moment of [planned] has come. Always returns. A reminder that did not show is not worth a retry, except when Flux could
     * not be read ([NudgeFireOutcome.NO_DATA]) and [mayRetry]: its attempt is then forgotten, so that the job, asked to come back,
     * has its try. The caller allows that only a couple of times.
     */
    suspend fun fire(planned: Nudge, mayRetry: Boolean = false): NudgeFireOutcome =
        guarded(NudgeFireOutcome.FAILED) {
            val now = clock()
            val day = DayClock.dayOf(planned.at, zone())
            if (sort(planned.kind) to day in tried(now)) return@guarded NudgeFireOutcome.ALREADY_TRIED
            // Written before anything else: whatever happens next, no reminder of this sort is planned again for that day.
            memory.recordAttempt(planned.kind, day, now)
            val outcome = try { showIfStillTrue(planned, now) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { NudgeFireOutcome.FAILED }
            if (outcome == NudgeFireOutcome.NO_DATA && mayRetry) {
                memory.forgetAttempt(planned.kind, day, now)
                return@guarded outcome
            }
            try { planLocked() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
            outcome
        }

    private suspend fun showIfStillTrue(planned: Nudge, now: Long): NudgeFireOutcome {
        if (readerIsHere()) return NudgeFireOutcome.APP_OPEN
        val input = readInput(now) ?: return NudgeFireOutcome.NO_DATA
        val fresh = NudgePlanner.recheck(planned, now, input) ?: return NudgeFireOutcome.SILENT
        if (!poster.canPost(fresh.channel)) return NudgeFireOutcome.NOT_ALLOWED
        // The last look before showing: reading may have taken long, and "Plus de rappels" or the reader may have come meanwhile.
        if (memory.stopRequested) return NudgeFireOutcome.SILENT
        if (readerIsHere()) return NudgeFireOutcome.APP_OPEN
        poster.post(fresh, NudgeLife.at(clock(), zone()))
        memory.recordShown(fresh.kind, now)
        service?.updatePrefs { it.copy(lastNudgeDay = DayClock.dayOf(now, zone())) }
        return NudgeFireOutcome.SHOWN
    }

    /** True when the app is in front; the opening is recorded at that moment, so that the planner counts it. */
    private fun readerIsHere(): Boolean {
        if (!foreground()) return false
        memory.recordOpen(clock())
        return true
    }

    private fun withdraw() {
        try { poster.withdrawAll() } catch (_: Exception) { }
    }

    private suspend fun planLocked() {
        val now = clock()
        if (service == null) {
            jobs.cancelAll()
            jobs.cancelDailyPlan()
            withdraw()
            return
        }
        // Flux is there but cannot be read just now (a slow start, a database that does not open): what is planned stays, and so
        // does the daily job.
        val input = readInput(now) ?: return
        if (!remindersOn(input)) {
            jobs.cancelDailyPlan()
            jobs.replace(emptyList(), now)
            withdraw()
            return
        }
        // The job that plans the days to come exists only while a reminder could be shown: no notification can be posted, no job.
        if (NudgeChannel.values().any { poster.canPost(it) }) jobs.ensureDailyPlan() else jobs.cancelDailyPlan()
        val tried = tried(now)
        val wanted =
            NudgePlanner.next(now, input).filter { (sort(it.kind) to DayClock.dayOf(it.at, input.zone)) !in tried && poster.canPost(it.channel) }
        jobs.replace(wanted, now)
    }

    /**
     * Whether any reminder can be sent at all: the switches the planner reads first (the master switch, Flux, the mode). Only
     * used to decide whether the daily job and the notifications in the shade are wanted; every other rule is the planner's.
     */
    private fun remindersOn(input: NudgeInput): Boolean = input.prefs.enabled && input.remindersEnabled && input.prefs.nudges != NudgeMode.NONE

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
            val prefs = stopHolds(service, service.prefs())
            val app = settings.current()
            val board = withTimeoutOrNull(boardTimeoutMs) { service.board.first() } ?: return null
            // What the feed would really ask, which is what the texts count; read only. With Flux switched off nothing is asked of
            // the feed (it does not look at that switch itself), and the planner says nothing.
            val offer = if (prefs.enabled) service.offer(now) else FeedOffer(emptyList())
            val ignored = settleIgnored(service, prefs.ignoredNudges, now)
            NudgeInput(
                prefs = prefs.copy(ignoredNudges = ignored),
                remindersEnabled = app.remindersEnabled,
                reminderHour = app.reminderHour,
                board = board,
                facts = offer.facts,
                history = memory.history(now),
                zone = zone(),
                restingToday = offer.restingToday,
                anchorIfRight = offer.anchorIfRight,
                paidLeftToday = offer.paidLeft,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /**
     * While "Plus de rappels" is waiting to be written, the mode is none whatever is stored, and none is written again (a failure
     * changes nothing). The mark goes once the stored mode reads none.
     */
    private suspend fun stopHolds(service: FeedService, stored: EngagementPrefs): EngagementPrefs {
        if (!memory.stopRequested) return stored
        if (stored.nudges == NudgeMode.NONE) {
            memory.stopRequested = false
            return stored
        }
        try {
            service.updatePrefs { it.copy(nudges = NudgeMode.NONE) }
            memory.stopRequested = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Still not written; the mark stays.
        }
        return stored.copy(nudges = NudgeMode.NONE)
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
 * when Flux is off or absent. When its preferences cannot be read, [known] says what is known without the database (the copy of
 * "enabled" kept for the start): a person who chose no reminder at all does not get the old one because of one unreadable read.
 * Without [known], or with no Flux at all, the old reminder behaves as it always did.
 */
internal suspend fun fluxReplacesReviewReminder(service: FeedService?, known: () -> Boolean? = { null }): Boolean =
    try {
        service?.prefs()?.enabled == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        known() ?: false
    }

/**
 * Flux as the settings are given it: the same service, and [replan] after each change of its preferences (the reminder mode, the
 * quiet hours, a pause), so that what the person has just chosen holds at once and not only when the app is left. [written] runs
 * first, after a change of the reminder mode that was written: what the reader chooses now is not overridden by a "Plus de rappels" that was never
 * written.
 */
internal class ReplanningFeedService(
    private val inner: FeedService,
    private val written: suspend () -> Unit = {},
    private val replan: () -> Unit,
) : FeedService by inner {
    override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) {
        try {
            var modeChosen = false
            inner.updatePrefs { old -> transform(old).also { modeChosen = it.nudges != old.nudges } }
            // Only a new reminder mode is a choice that lifts a stop that was never written; a change of the quiet hours is not.
            if (modeChosen) try { written() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
        } finally {
            replan()
        }
    }
}
