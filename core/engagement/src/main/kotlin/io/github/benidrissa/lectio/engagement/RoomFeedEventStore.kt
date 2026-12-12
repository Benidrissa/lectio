package io.github.benidrissa.lectio.engagement

import io.github.benidrissa.lectio.engagement.db.EngagementDao
import io.github.benidrissa.lectio.engagement.db.FeedDayEntity
import io.github.benidrissa.lectio.engagement.db.FeedEventEntity
import io.github.benidrissa.lectio.engagement.db.KvEntity
import io.github.benidrissa.lectio.feed.Thresholds
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.FeedEventStore
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Verdict
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The [FeedEventStore] of the app, on the engagement database. Room runs the suspend queries off the main thread. */
internal class RoomFeedEventStore(private val dao: EngagementDao) : FeedEventStore {
    private val version = MutableStateFlow(0L)

    override suspend fun append(event: FeedEvent): Long {
        val id = dao.insertEvent(event.toEntity())
        changed()
        return id
    }

    /** The latest events in the order they were given, at most [Thresholds.REPLAY_MAX_EVENTS]. A row this version cannot read is left out. */
    override suspend fun all(): List<FeedEvent> =
        dao.latestEvents(Thresholds.REPLAY_MAX_EVENTS).mapNotNull { it.toEventOrNull() }

    override suspend fun markContested(id: Long) {
        dao.markContested(id)
        changed()
    }

    override suspend fun recordSupply(day: Long, items: Int) {
        dao.insertDay(FeedDayEntity(day = day, supplyItems = items))
        changed()
    }

    override suspend fun supply(): Map<Long, Int> = dao.days().associate { it.day to it.supplyItems }

    override suspend fun kvGet(key: String): String? = dao.kvGet(key)

    override suspend fun kvPut(key: String, value: String) {
        dao.kvPut(KvEntity(key = key, value = value))
        changed()
    }

    override fun changes(): Flow<Long> = version.asStateFlow()

    /** Says that the log changed by another way than this store: what another device did has just been taken. */
    internal fun changed() = version.update { it + 1 }
}

private fun FeedEvent.toEntity(): FeedEventEntity =
    FeedEventEntity(
        id = id, at = at, day = day, documentId = documentId, factId = factId.value, itemKey = itemKey,
        kind = kind.name, variant = variant, freshness = freshness.name, verdict = verdict.name,
        evidence = evidence.name, engine = engine.name, confidence = confidence?.name, mode = mode.name,
        words = words, hintUsed = hintUsed, contested = contested, points = points, anchorPoints = anchorPoints,
        gapDays = gapDays, runId = runId, durationMs = durationMs, seed = seed, coverage = coverage,
        gold = gold, textHash = textHash,
    )

/** Null when a name is unknown to this version of the app (a row written by a newer one). */
private fun FeedEventEntity.toEventOrNull(): FeedEvent? =
    try {
        FeedEvent(
            id = id, at = at, day = day, documentId = documentId, factId = FactId(factId), itemKey = itemKey,
            kind = ItemKind.valueOf(kind), variant = variant, freshness = Freshness.valueOf(freshness),
            verdict = Verdict.valueOf(verdict), evidence = EvidenceClass.valueOf(evidence),
            engine = AiEngineKind.valueOf(engine), confidence = confidence?.let { Confidence.valueOf(it) },
            mode = AnswerMode.valueOf(mode), words = words, hintUsed = hintUsed, contested = contested,
            points = points, anchorPoints = anchorPoints, gapDays = gapDays, runId = runId, durationMs = durationMs,
            seed = seed, coverage = coverage, gold = gold, textHash = textHash,
        )
    } catch (_: IllegalArgumentException) {
        null
    }
