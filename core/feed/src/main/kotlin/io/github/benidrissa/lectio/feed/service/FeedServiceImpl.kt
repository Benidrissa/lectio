package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.feed.AttemptGate
import io.github.benidrissa.lectio.feed.Contest
import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.DefaultSurprisePolicy
import io.github.benidrissa.lectio.feed.FactLevels
import io.github.benidrissa.lectio.feed.FeedHistory
import io.github.benidrissa.lectio.feed.FeedPlanner
import io.github.benidrissa.lectio.feed.ItemFactories
import io.github.benidrissa.lectio.feed.RulesJudge
import io.github.benidrissa.lectio.feed.ScoreboardBuilder
import io.github.benidrissa.lectio.feed.Scoring
import io.github.benidrissa.lectio.feed.SurpriseDraw
import io.github.benidrissa.lectio.feed.Thresholds
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.Fact
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FactSnapshot
import io.github.benidrissa.lectio.model.FactState
import io.github.benidrissa.lectio.model.FeedAttempt
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.FeedEventStore
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.FeedOffer
import io.github.benidrissa.lectio.model.FeedOutcome
import io.github.benidrissa.lectio.model.FeedRun
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.FeedSources
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.JudgeMode
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Judgement
import io.github.benidrissa.lectio.model.PointLine
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.model.Scoreboard
import io.github.benidrissa.lectio.model.SurpriseContext
import io.github.benidrissa.lectio.model.SurpriseKind
import io.github.benidrissa.lectio.model.SurprisePolicy
import io.github.benidrissa.lectio.model.Verdict
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/**
 * The feed service: it coordinates the rules of the game, the engine computes them.
 *
 * One mutex serialises everything that writes (next run, submit, skip, contest, flag, preferences), and all the work runs on
 * [dispatcher], never on the caller's thread. The text of an attempt is judged and then forgotten: only its word count and a hash
 * are written. The only write to the old library is [ReviewRepository.review], the call the review screen already makes.
 */
class FeedServiceImpl(
    private val store: FeedEventStore,
    private val sources: FeedSources,
    private val reviews: ReviewRepository,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val surprises: SurprisePolicy = DefaultSurprisePolicy,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Long = System::currentTimeMillis,
) : FeedService {
    private val mutex = Mutex()
    private val kv = FeedKv(store)

    /** The facts of the last plan, so that submit does not read the library again. Touched under [mutex] only. */
    private var planned: Map<FactId, FactSnapshot> = emptyMap()

    /** The last board computed, shown again when a source fails while computing the next one. */
    @Volatile private var lastBoard: Scoreboard? = null

    /** A cold flow: a board for every change of the log, computed on [dispatcher]. A failing change emits nothing. */
    override val board: Flow<Scoreboard> =
        store.changes()
            .conflate()
            .transform {
                val board = bestEffortValue<Scoreboard?>(null) { withContext(dispatcher) { computeBoard(store.all(), loadPrefs(), clock()) } }
                if (board != null) emit(board)
            }
            .distinctUntilChanged()
            .catch { }

    override suspend fun prefs(): EngagementPrefs = withContext(dispatcher) { loadPrefs() }

    override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) {
        mutex.withLock {
            withContext(dispatcher) {
                val before = loadPrefs()
                var after = transform(before)
                val now = clock()
                val active = before.pausedUntil > now
                if (after.pausedUntil <= now && active) {
                    // A pause cancelled before its end stops now and keeps its start: the days already paused stay covered
                    // (a 0 would make them missed days again and break the streak).
                    after = after.copy(pausedUntil = now, pausedFrom = before.pausedFrom)
                } else if (after.pausedUntil > now && after.pausedUntil != before.pausedUntil) {
                    // A pause that starts now is dated from now; one that is moved while it runs keeps the start it had.
                    after = after.copy(pausedFrom = if (active && before.pausedFrom > 0) before.pausedFrom else now)
                }
                // The choices that follow the person to their other devices are dated: the one made last holds on all of them.
                bestEffort { FluxPortable.dated(store.kvGet(FluxPortable.PREFS_AT), before, after, now)?.let { store.kvPut(FluxPortable.PREFS_AT, it) } }
                store.kvPut(PREFS, PrefsJson.encode(after))
            }
        }
    }

    override suspend fun nextRun(now: Long, size: Int): FeedRun =
        mutex.withLock {
            withContext(dispatcher) {
                val zone = zone()
                val day = DayClock.dayOf(now, zone)
                val prefs = prefsWithFirstUse(now, zone)
                val events = store.all()
                val counted = FeedHistory.counted(events, prefs, day)
                val out = bestEffortValue(emptySet()) { kv.useless() + kv.skippedTwice(day) }
                val left = sources.snapshots(now).filter { it.fact.id !in out }
                val states = left.associate { it.fact.id to FactLevels.replay(it, counted, now) }
                val runId = bestEffortValue(now) { kv.nextRunId() }
                val plan = FeedPlanner.plan(left, states, events, prefs, now, seed = runId, size = size, zone = zone)
                planned = left.associateBy { it.fact.id }
                bestEffort { if (day !in store.supply()) store.recordSupply(day, supplyOf(left, states, counted, day, now)) }
                val (appointmentAt, appointmentCount) = appointment(prefs, states.values, now, zone)
                FeedRun(
                    id = runId,
                    items = plan.items,
                    reprise = plan.reprise,
                    exhausted = plan.exhausted,
                    payableCount = plan.payableCount,
                    nextAppointmentAt = appointmentAt,
                    nextAppointmentCount = appointmentCount,
                )
            }
        }

    override suspend fun submit(item: FeedItem, attempt: FeedAttempt, runId: Long, now: Long): FeedOutcome =
        mutex.withLock { withContext(dispatcher) { answer(item, attempt, runId, now) } }

    private suspend fun answer(item: FeedItem, attempt: FeedAttempt, runId: Long, now: Long): FeedOutcome {
        val zone = zone()
        val day = DayClock.dayOf(now, zone)
        val prefs = prefsWithFirstUse(now, zone)
        val events = store.all()
        val counted = FeedHistory.counted(events, prefs, day)
        val fact = item.fact
        val snapshot = snapshotOf(fact, now)
        val earlier = events.filter { it.factId == fact.id }
        val earlierCounted = counted.filter { it.factId == fact.id }

        // The verdict: the gate first (it lets a declined answer through), then the judge.
        val rejectedReason = AttemptGate.check(item, attempt, AttemptGate.recentHashes(events, fact.id))
        val judgement =
            when {
                rejectedReason != null -> Judgement(Verdict.REJECTED, EvidenceClass.RULES, AiEngineKind.RULES)
                attempt.declined -> Judgement(Verdict.DECLINED, EvidenceClass.RULES, AiEngineKind.RULES)
                // The verdict is the person's and the evidence SELF; the coverage and the matched words stay those of the rules, so
                // that a miss does not count as coverage 0 (it would never be among the facts of the day).
                prefs.judgeMode == JudgeMode.SELF && item.kind != ItemKind.CLOZE ->
                    RulesJudge.judge(item, attempt, fact.language).copy(
                        verdict = attempt.selfGrade?.takeIf { it in VALID } ?: Verdict.WRONG,
                        evidence = EvidenceClass.SELF,
                        engine = AiEngineKind.RULES,
                        note = null,
                    )
                else -> RulesJudge.judge(item, attempt, fact.language)
            }
        val verdict = judgement.verdict
        val valid = verdict in VALID

        // The points: the surprise is drawn after the verdict, only for a valid attempt.
        val before = ScoreboardBuilder.build(events, emptyList(), bestEffortValue(emptyMap()) { store.supply() }, prefs, now, zone)
        val dailyIndex = before.validAttemptsToday + 1
        val seed = day * 1000 + dailyIndex
        // The gap is measured here, on the whole log and before the old card is written, and stored as it is.
        val gap = FactLevels.gapDays(snapshot, earlier, now)
        val doubleDay = DayClock.isDoubleDay(day)
        // What the answer earns by itself: a gold card is kept only on an answer that pays and was not helped.
        val plain =
            if (!valid) {
                emptyList()
            } else {
                Scoring.points(
                    item.kind, verdict, judgement.evidence, item.freshness, attempt.hintUsed, contested = false,
                    gapDays = gap, dailyIndex = dailyIndex, confidence = attempt.confidence, gold = false, doubleDay = doubleDay,
                )
            }
        val surprise =
            if (!valid) {
                null
            } else {
                val context =
                    SurpriseContext(
                        verdict = verdict,
                        confidence = attempt.confidence,
                        gapDays = gap,
                        goldToday = counted.count { it.day == day && it.gold },
                        doubleDay = doubleDay,
                        pastReturnAvailable = false,
                        daysSincePastReturn = 0,
                        atRunEnd = false,
                    )
                surprises.draw(seed, context)?.takeUnless {
                    it.kind == SurpriseKind.GOLD_CARD &&
                        (verdict != Verdict.RIGHT || !SurpriseDraw.goldCounts(item.freshness, attempt.hintUsed, plain))
                }
            }
        val gold = surprise?.kind == SurpriseKind.GOLD_CARD
        val lines = ArrayList<PointLine>()
        if (valid) {
            lines += Scoring.points(
                item.kind, verdict, judgement.evidence, item.freshness, attempt.hintUsed, contested = false,
                gapDays = gap, dailyIndex = dailyIndex, confidence = attempt.confidence, gold = gold, doubleDay = doubleDay,
            )
            if (surprise != null && surprise.bonusPoints != 0) lines += PointLine(surprise.text, surprise.bonusPoints)
        }

        // The event, with the level it causes.
        val draft =
            FeedEvent(
                at = now, day = day, documentId = fact.documentId, factId = fact.id, itemKey = item.key, kind = item.kind,
                variant = item.variant, freshness = item.freshness, verdict = verdict, evidence = judgement.evidence,
                engine = judgement.engine, confidence = attempt.confidence, mode = attempt.mode, words = wordCount(attempt.text),
                hintUsed = attempt.hintUsed, contested = false, points = lines.sumOf { it.points }, anchorPoints = 0,
                gapDays = gap, runId = runId, durationMs = attempt.elapsedMs, seed = seed, coverage = judgement.coverage,
                gold = gold, textHash = if (verdict == Verdict.DECLINED) 0L else AttemptGate.hash(attempt.text),
            )
        val change = FactLevels.change(snapshot, earlierCounted, draft, now)
        val written = draft.copy(anchorPoints = change.anchorPoints)
        // The event and the card are written together, even when the caller is cancelled between the two.
        val event =
            withContext(NonCancellable) {
                val saved = written.copy(id = store.append(written))
                review(item, verdict, snapshot, now)
                saved
            }

        return FeedOutcome(
            event = event,
            judgement = judgement,
            lines = lines,
            board = boardAfter(events + event, prefs, now),
            levelFrom = change.from,
            levelTo = change.to,
            surprise = surprise,
            requeue = relearn(snapshot, item, verdict, earlier.filter { it.day == day }, seed, now),
            source = fact.sentence,
            rejectedReason = if (verdict == Verdict.REJECTED) rejectedReason else null,
            contestable = RulesJudge.contestable(item, attempt, judgement),
        )
    }

    /**
     * Tells the old review card how the answer went, so that the Fiches screen and the feed agree on the due date. Not for a
     * rejected attempt; not for a right answer given early (the card would climb the ladder before its time), nor on a card that
     * was reviewed in the Révisions tab since the run was made (it has already climbed for this recall); not for a second chance
     * (the miss already reset the card). A failure is dropped: the event is written and the answer must not crash.
     */
    private suspend fun review(item: FeedItem, verdict: Verdict, snapshot: FactSnapshot, now: Long) {
        val cardId = item.fact.cardId ?: return
        val grade =
            when (verdict) {
                Verdict.WRONG, Verdict.DECLINED -> ReviewGrade.FORGOT
                Verdict.RIGHT, Verdict.PARTIAL -> ReviewGrade.GOOD
                Verdict.REJECTED -> return
            }
        if (item.freshness == Freshness.RELEARN) return
        // A blank gives a cue: right, it proves nothing; missed, it costs its points and nothing of the card's schedule.
        if (item.kind == ItemKind.CLOZE) return
        if (grade == ReviewGrade.GOOD && item.freshness == Freshness.EARLY) return
        // The card as it was when the run was made, against the card as it is at the answer: a review in between has already
        // moved it. A card that was never reviewed has its first due date ahead from its creation: that alone is no reason.
        val planned = planned[item.fact.id]?.legacy
        val current = snapshot.legacy
        val reviewedSince =
            planned != null && current != null &&
                (current.reviews > planned.reviews || (current.lastReviewedAt ?: 0L) > (planned.lastReviewedAt ?: 0L))
        if (grade == ReviewGrade.GOOD && reviewedSince) return
        bestEffort { reviews.review(cardId, grade, now) }
    }

    /**
     * A missed item comes back once, as a second chance: made by the engine, once per fact and per day. Its key carries a
     * suffix, so that it never collides with the key of the missed item in the same run.
     */
    private fun relearn(snapshot: FactSnapshot, item: FeedItem, verdict: Verdict, earlierToday: List<FeedEvent>, seed: Long, now: Long): FeedItem? {
        if (verdict != Verdict.WRONG && verdict != Verdict.DECLINED) return null
        if (item.freshness == Freshness.RELEARN || earlierToday.any { it.freshness == Freshness.RELEARN }) return null
        // A missed blank comes back as the same blank: its answer was just shown, so the same word is asked.
        if (item.kind == ItemKind.CLOZE) return item.copy(freshness = Freshness.RELEARN, key = item.key + RELEARN_SUFFIX)
        return ItemFactories.make(snapshot, ItemKind.CARD, Freshness.RELEARN, now, seed)?.let { it.copy(key = it.key + RELEARN_SUFFIX) }
    }

    override suspend fun skip(item: FeedItem) {
        mutex.withLock {
            withContext(dispatcher) { bestEffort { kv.addSkip(DayClock.dayOf(clock(), zone()), item.fact.id) } }
        }
    }

    /**
     * "Ma réponse était juste". Only for an event the engine says is contestable. The engine builds the correcting row (its points
     * are the difference, never negative) and it is written as it is, with nothing rewritten. It is appended FIRST and the
     * original is marked second (the engine's note says the other way round): an interrupted contest then cannot lose the credit
     * or double it. The original stays contestable until it is marked, and a correcting row already in the log is not appended
     * again. Both writes run to the end even when the caller is cancelled.
     */
    override suspend fun contest(eventId: Long) {
        mutex.withLock {
            withContext(dispatcher) {
                withContext(NonCancellable) {
                    val events = store.all()
                    val original = events.firstOrNull { it.id == eventId }
                    if (original != null && Contest.contestable(original)) {
                        if (events.none { Contest.originalId(it) == eventId }) store.append(Contest.correction(original, events))
                        store.markContested(eventId)
                    }
                }
            }
        }
    }

    /** The fact never comes back in a run. The library is not touched: its questions and cards stay as they are. */
    override suspend fun flagUseless(item: FeedItem) {
        mutex.withLock { withContext(dispatcher) { bestEffort { kv.addUseless(item.fact.id) } } }
    }

    override suspend fun facts(): List<FactState> =
        withContext(dispatcher) {
            val now = clock()
            val counted = FeedHistory.counted(store.all(), loadPrefs(), DayClock.dayOf(now, zone()))
            sources.snapshots(now).map { FactLevels.replay(it, counted, now) }
        }

    override suspend fun events(): List<FeedEvent> = withContext(dispatcher) { store.all() }

    /**
     * What a run asked at [now] would draw from, read without the side effects of [nextRun]: the supply of the day is not
     * recorded, no run is numbered, the first use is not marked. The same filter as the feed: the ideas flagged useless and
     * those that cannot be asked in any form that day (no card, and no blank or one too recent) are left out, and so are those
     * seen less than an hour before; the ideas skipped twice or already asked on the day of [now] rest until it ends.
     */
    override suspend fun offer(now: Long): FeedOffer =
        withContext(dispatcher) {
            val zone = zone()
            val day = DayClock.dayOf(now, zone)
            val prefs = loadPrefs()
            val events = store.all()
            val counted = FeedHistory.counted(events, prefs, day)
            val useless = bestEffortValue(emptySet()) { kv.useless() }
            val skipped = bestEffortValue(emptySet()) { kv.skippedTwice(day) }
            val asked = counted.filter { it.day == day && FeedHistory.isExposure(it) }.map { it.factId }.toSet()
            val byFact = events.groupBy { it.factId }
            val facts = ArrayList<FactState>()
            val resting = HashSet<FactId>()
            val anchor = HashMap<FactId, Int>()
            for (snapshot in sources.snapshots(now)) {
                val id = snapshot.fact.id
                if (id in useless) continue
                if (!FeedPlanner.askable(snapshot, counted, now, zone)) continue
                // The gap is measured on the whole log, as for an answer. Under an hour, an answer pays nothing: not offered.
                val gap = FactLevels.gapDays(snapshot, byFact[id].orEmpty(), now)
                val rested = id in skipped || id in asked
                if (!rested && gap != null && Scoring.delayFactor(gap, Freshness.DUE) == 0f) continue
                val state = FactLevels.replay(snapshot, counted, now)
                facts += state
                if (rested) {
                    resting += id
                    continue
                }
                val ahead = state.dueAt?.let { it > now } ?: false
                if (!ahead) anchorIfRight(snapshot, counted, gap, prefs, now, day).takeIf { it > 0 }?.let { anchor[id] = it }
            }
            val paidLeft = maxOf(0, Thresholds.DAILY_REDUCED_UP_TO - counted.count { it.day == day && FeedHistory.isValidAttempt(it) })
            FeedOffer(facts, resting, anchor, paidLeft)
        }

    /**
     * The anchor points a right answer at [now], without a hint, would pay for the idea, in the form the feed would use for a
     * fact that is due (a card when the idea can be one, else a blank) and with the judge that would grade it: the person in
     * the self-graded mode and for a long answer, the rules otherwise, and the exact comparison for a blank.
     */
    private fun anchorIfRight(snapshot: FactSnapshot, counted: List<FeedEvent>, gap: Float?, prefs: EngagementPrefs, now: Long, day: Long): Int {
        val card = ItemFactories.make(snapshot, ItemKind.CARD, Freshness.DUE, now, 0)
        val evidence =
            when {
                card == null -> EvidenceClass.EXACT
                prefs.judgeMode == JudgeMode.SELF || card.longAnswer -> EvidenceClass.SELF
                else -> EvidenceClass.RULES
            }
        val draft =
            FeedEvent(
                at = now, day = day, documentId = snapshot.fact.documentId, factId = snapshot.fact.id, itemKey = "",
                kind = if (card != null) ItemKind.CARD else ItemKind.CLOZE, variant = 0, freshness = Freshness.DUE,
                verdict = Verdict.RIGHT, evidence = evidence, engine = AiEngineKind.RULES, confidence = null, mode = AnswerMode.TYPED,
                words = 0, hintUsed = false, contested = false, points = 0, anchorPoints = 0, gapDays = gap, runId = 0, durationMs = 0,
            )
        return FactLevels.change(snapshot, counted, draft, now).anchorPoints
    }

    private suspend fun loadPrefs(): EngagementPrefs = PrefsJson.decode(store.kvGet(PREFS))

    /** The preferences, with the first day of use written down when this is the first time. */
    private suspend fun prefsWithFirstUse(now: Long, zone: ZoneId): EngagementPrefs {
        val prefs = loadPrefs()
        if (prefs.firstUseDay != 0L) return prefs
        val marked = prefs.copy(firstUseDay = DayClock.dayOf(now, zone))
        bestEffort { store.kvPut(PREFS, PrefsJson.encode(marked)) }
        return marked
    }

    /**
     * The fact as the library has it at this moment: the person may have reviewed the card in the Fiches tab since the run was
     * planned, and the gap must come from the card as it is before the service writes it. When the library cannot be read (or
     * no longer has the fact) the fact of the last plan is used, else the fact alone, without the old card.
     */
    private suspend fun snapshotOf(fact: Fact, now: Long): FactSnapshot =
        bestEffortValue<FactSnapshot?>(null) { sources.snapshots(now).firstOrNull { it.fact.id == fact.id } }
            ?: planned[fact.id]
            ?: FactSnapshot(fact)

    private suspend fun computeBoard(events: List<FeedEvent>, prefs: EngagementPrefs, now: Long): Scoreboard {
        val counted = FeedHistory.counted(events, prefs, DayClock.dayOf(now, zone()))
        val states = sources.snapshots(now).map { FactLevels.replay(it, counted, now) }
        return ScoreboardBuilder.build(events, states, store.supply(), prefs, now, zone()).also { lastBoard = it }
    }

    /** The board once the event is written. When a source fails the answer still goes through, with the last board known. */
    private suspend fun boardAfter(events: List<FeedEvent>, prefs: EngagementPrefs, now: Long): Scoreboard =
        bestEffortValue<Scoreboard?>(null) { computeBoard(events, prefs, now) } ?: lastBoard ?: NO_BOARD

    /**
     * The moment of the next appointment: the one the person chose when it is still ahead; else the next 08:00 on or after the
     * earliest due date to come; else none. With the number of facts due at or before it.
     */
    private fun appointment(prefs: EngagementPrefs, states: Collection<FactState>, now: Long, zone: ZoneId): Pair<Long?, Int> {
        val at: Long? =
            if (prefs.appointmentAt > now) {
                prefs.appointmentAt
            } else {
                states.mapNotNull { it.dueAt }.filter { it > now }.minOrNull()?.let { nextMorning(it, zone) }
            }
        if (at == null) return null to 0
        return at to states.count { (it.dueAt ?: Long.MAX_VALUE) <= at }
    }

    /** The first 08:00 local on or after [from]. */
    private fun nextMorning(from: Long, zone: ZoneId): Long {
        val date = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
        var morning = date.atTime(APPOINTMENT_HOUR, 0).atZone(zone).toInstant().toEpochMilli()
        if (morning < from) morning = date.plusDays(1).atTime(APPOINTMENT_HOUR, 0).atZone(zone).toInstant().toEpochMilli()
        return morning
    }

    private fun wordCount(text: String): Int = text.trim().split(WHITESPACE).count { it.isNotEmpty() }

    /**
     * What there was to retrieve when Flux first opened [day]: the facts that can be asked in some form (a card, or a blank for a fact without question), were not asked yet that day,
     * and are new or due (a resting fact has its due date ahead; an early review is not something to retrieve). The engine
     * offers no such count, and the size of the run would cap every goal at 15 points.
     */
    private fun supplyOf(snapshots: List<FactSnapshot>, states: Map<FactId, FactState>, counted: List<FeedEvent>, day: Long, now: Long): Int {
        val askedToday = counted.filter { it.day == day && FeedHistory.isExposure(it) }.map { it.factId }.toSet()
        return snapshots
            .filter { it.fact.id !in askedToday }
            .filter { snapshot -> states[snapshot.fact.id]?.dueAt.let { it == null || it <= now } }
            .count { FeedPlanner.askable(it, counted, now, zone()) }
            .coerceAtMost(Thresholds.FACTS_MAX)
    }

    private suspend inline fun bestEffort(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The feed never fails the reader for what it could not write or read on the side.
        }
    }

    private suspend inline fun <T> bestEffortValue(fallback: T, block: () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fallback
        }

    private companion object {
        const val PREFS = "prefs"
        const val RELEARN_SUFFIX = ":relearn"
        const val APPOINTMENT_HOUR = 8
        val VALID = setOf(Verdict.RIGHT, Verdict.PARTIAL, Verdict.WRONG)
        val WHITESPACE = Regex("\\s+")
        val NO_BOARD =
            Scoreboard(
                todayPoints = 0, goalPoints = 0, goalReached = false, streakDays = 0, bestStreak = 0, rests = 0, streakAtRisk = false,
                totalPoints = 0, anchorPoints = 0, level = 0, levelName = "", toNextLevel = 0, ideasRetained7 = 0, ideasAnchored30 = 0,
                dueCount = 0, welcomeDays = false,
            )
    }
}
