package io.github.benidrissa.lectio.engagement

import androidx.room.withTransaction
import io.github.benidrissa.lectio.engagement.db.EngagementDatabase
import io.github.benidrissa.lectio.engagement.db.FeedDayEntity
import io.github.benidrissa.lectio.engagement.db.FeedEventEntity
import io.github.benidrissa.lectio.engagement.db.KvEntity
import io.github.benidrissa.lectio.feed.Contest
import io.github.benidrissa.lectio.feed.service.FluxPortable
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.LibraryWork
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.model.WorkMerge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.time.DateTimeException
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap

/** One judged answer as it travels: everything the log keeps of it, except its number, which means nothing on another device. */
@Serializable
internal data class TravellingEvent(
    val at: Long = 0,
    val day: Long = 0,
    val documentId: String = "",
    val factId: String = "",
    val itemKey: String = "",
    val kind: String = "",
    val variant: Int = 0,
    val freshness: String = "",
    val verdict: String = "",
    val evidence: String = "",
    val engine: String = "",
    val confidence: String? = null,
    val mode: String = "",
    val words: Int = 0,
    val hintUsed: Boolean = false,
    val contested: Boolean = false,
    val points: Int = 0,
    val anchorPoints: Int = 0,
    val gapDays: Float? = null,
    val runId: Long = 0,
    val durationMs: Long = 0,
    val seed: Long = 0,
    val coverage: Float = 0f,
    val gold: Boolean = false,
    val textHash: Long = 0,
)

/**
 * The game's log as the synchronisation carries it between the person's devices (see [LibraryWork]): the answers they gave in
 * Flux, with what each earned, so that their points, their run of days and the level of each idea are the same everywhere. The
 * log is kept in parts, one per month of answers (`2026-12`, in universal time, so that every device cuts it in the same
 * place), and one, `etat`, for what is not an answer (see [FluxPortable]). Only the month in progress changes: a year of answers
 * is not sent again for one more.
 *
 * Merging only adds. An answer is the same on two devices when it was given at the same millisecond about the same idea, in the
 * same form, with the same verdict; one a device lacks is added to its log. Everything the game shows is counted again from
 * the log at every reading, so nothing else has to be reconciled: two devices that hold the same log show the same board.
 * « Ma réponse était juste » marks the answer on both devices and its correcting row is added like any other. What a file holds
 * that this version cannot read is written back as it came: a device never removes from the folder what it does not understand.
 */
internal class FluxJournal(
    private val database: EngagementDatabase,
    private val store: RoomFeedEventStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : LibraryWork {
    private val dao get() = database.engagement()

    /**
     * What a month's file held that this version could not take (an answer in a form a later version of the app added, or dated
     * by a clock that is ahead), from the merge until the export that follows it: it goes back into the file as it came. This
     * device does not understand it, and is not the one to remove it from the folder.
     */
    private val carried = ConcurrentHashMap<String, List<JsonElement>>()

    override val name: String = "flux"

    override suspend fun parts(): List<String> = dao.months(FIRST_MOMENT, clock() + ONE_DAY_MS).filter { boundsOf(it) != null }.sorted() + STATE

    override suspend fun stamp(documentId: String): String {
        if (documentId == STATE) return state().takeUnless { it.isEmpty }?.let { FluxPortable.encode(it) }?.let { "${it.length}:${it.hashCode()}" }.orEmpty()
        val (from, until) = boundsOf(documentId) ?: return ""
        val now = dao.stampBetween(from, until)
        return if (now.count == 0) "" else "${now.count}:${now.times ?: 0}:${now.contested ?: 0}"
    }

    override suspend fun export(documentId: String, directory: File) {
        if (documentId == STATE) {
            val state = state()
            if (!state.isEmpty) withContext(io) { File(directory, STATE_FILE).writeText(FluxPortable.encode(state)) }
            return
        }
        val (from, until) = boundsOf(documentId) ?: return
        val events = held(from, until).values.map { JSON.encodeToJsonElement(TravellingEvent.serializer(), it.travelling()) }
        val others = carried[documentId].orEmpty()
        if (events.isEmpty() && others.isEmpty()) return
        val text = JsonObject(mapOf("v" to JsonPrimitive(1), "events" to JsonArray(events + others))).toString()
        withContext(io) { File(directory, EVENTS_FILE).writeText(text) }
    }

    override suspend fun merge(documentId: String, directory: File): WorkMerge {
        val merged = if (documentId == STATE) mergeState(File(directory, STATE_FILE)) else mergeMonth(documentId, File(directory, EVENTS_FILE))
        // The board is counted from the log: it is told that the log changed.
        if (merged.took) store.changed()
        return merged
    }

    // ---- The answers of one month ------------------------------------------------------------------------------------------------

    private suspend fun mergeMonth(month: String, file: File): WorkMerge {
        val (from, until) = boundsOf(month) ?: return WorkMerge()
        val claimed = withContext(io) { foreign(file) }
        return database.withTransaction {
            val horizon = clock() + ONE_DAY_MS
            val theirs = LinkedHashMap<Key, TravellingEvent>()
            for (event in bounded(claimed.mapNotNull { it.second }.filter { it.makesSense(from, until, horizon) })) theirs.putIfAbsent(keyOf(event), event)
            // What is an answer of this month and that this version cannot take is kept aside, to be written back.
            carried[month] =
                claimed.asSequence()
                    .filter { (raw, event) -> event?.makesSense(from, until, horizon) != true && belongs(raw, from, until) }
                    .map { it.first }
                    .distinct()
                    .take(MAX_CARRIED)
                    .toList()
            val mine = LinkedHashMap<Key, FeedEventEntity>()
            for (row in dao.eventsBetween(from, until)) mine.putIfAbsent(keyOf(row.travelling()), row)
            var took = false
            // The answers first: a correcting row names the answer it corrects by its number on this device.
            for ((key, event) in theirs) {
                if (isCorrection(event)) continue
                val known = mine[key]
                if (known == null) {
                    val row = event.toRow()
                    mine[key] = row.copy(id = dao.insertEvent(row))
                    took = true
                } else if (event.contested && !known.contested) {
                    dao.markContested(known.id)
                    mine[key] = known.copy(contested = true)
                    took = true
                }
            }
            val answers = HashMap<Pair<Long, String>, FeedEventEntity>()
            for (row in mine.values) if (!isCorrection(row.travelling())) answers.putIfAbsent(row.at to row.factId, row)
            for ((key, event) in theirs) {
                if (!isCorrection(event)) continue
                val known = mine[key]
                if (known == null) {
                    val row = event.toRow().copy(itemKey = Contest.KEY_PREFIX + (answers[event.at to event.factId]?.id ?: 0))
                    mine[key] = row.copy(id = dao.insertEvent(row))
                    took = true
                } else if (event.points > known.points) {
                    // The same answer contested on two devices before they met: each wrote its correcting row, with what the
                    // contest was worth in its own log of that day. Both keep the larger, and so count the same.
                    dao.setPoints(known.id, event.points)
                    mine[key] = known.copy(points = event.points)
                    took = true
                }
            }
            // What this device would send now, against what the folder holds: only that makes it worth sending.
            val ahead =
                held(from, until).any { (key, row) ->
                    theirs[key].let { it == null || (row.contested && !it.contested) || (isCorrection(it) && row.points > it.points) }
                }
            WorkMerge(took, ahead)
        }
    }

    /** What this device sends of a month: only what another device would take, which is also all it can be "ahead" with. */
    private suspend fun held(from: Long, until: Long): Map<Key, FeedEventEntity> {
        val horizon = clock() + ONE_DAY_MS
        val rows = LinkedHashMap<Key, FeedEventEntity>()
        for (row in dao.eventsBetween(from, until)) rows.putIfAbsent(keyOf(row.travelling()), row)
        val kept = bounded(rows.values.map { it.travelling() }.filter { it.makesSense(from, until, horizon) }).mapTo(HashSet()) { keyOf(it) }
        return rows.filterKeys { it in kept }
    }

    /** In the order every device uses, and no more than a month of answers can be. */
    private fun bounded(events: List<TravellingEvent>): List<TravellingEvent> = events.sortedWith(ORDER).take(MAX_EVENTS)

    private fun FeedEventEntity.travelling(): TravellingEvent =
        TravellingEvent(
            at = at, day = day, documentId = documentId, factId = factId, itemKey = itemKey, kind = kind, variant = variant,
            freshness = freshness, verdict = verdict, evidence = evidence, engine = engine, confidence = confidence, mode = mode,
            words = words, hintUsed = hintUsed, contested = contested, points = points, anchorPoints = anchorPoints, gapDays = gapDays,
            runId = runId, durationMs = durationMs, seed = seed, coverage = coverage, gold = gold, textHash = textHash,
        ).let { event ->
            // The number of the corrected answer is this device's own: it is not sent, and is found again on arrival.
            if (isCorrection(event)) event.copy(itemKey = Contest.KEY_PREFIX) else event
        }

    private fun TravellingEvent.toRow(): FeedEventEntity =
        FeedEventEntity(
            at = at, day = day, documentId = documentId, factId = factId, itemKey = itemKey, kind = kind, variant = variant,
            freshness = freshness, verdict = verdict, evidence = evidence, engine = engine, confidence = confidence, mode = mode,
            words = words, hintUsed = hintUsed, contested = contested, points = points, anchorPoints = anchorPoints, gapDays = gapDays,
            runId = runId, durationMs = durationMs, seed = seed, coverage = coverage, gold = gold, textHash = textHash,
        )

    /** The correcting row of a contest, as `Contest.isCorrection` says it of an event. */
    private fun isCorrection(event: TravellingEvent): Boolean =
        event.verdict == Verdict.REJECTED.name && event.contested && event.itemKey.startsWith(Contest.KEY_PREFIX)

    private fun keyOf(event: TravellingEvent): Key =
        Key(event.at, event.factId, if (isCorrection(event)) Contest.KEY_PREFIX else event.itemKey, event.verdict)

    private fun TravellingEvent.makesSense(from: Long, until: Long, horizon: Long): Boolean =
        at in from until until && at <= horizon && day in (at / ONE_DAY_MS - 2)..(at / ONE_DAY_MS + 2) &&
            factId.isNotBlank() && factId.length <= MAX_TEXT && documentId.length <= MAX_TEXT && itemKey.length <= MAX_TEXT &&
            kind in KINDS && freshness in FRESHNESS && verdict in VERDICTS && evidence in EVIDENCE && engine in ENGINES &&
            (confidence == null || confidence in CONFIDENCE) && mode in MODES &&
            variant in 0..MAX_COUNT && words in 0..MAX_COUNT && points in 0..MAX_POINTS && anchorPoints in 0..MAX_POINTS &&
            // A gap can be a little below zero: it is measured against an answer another device dated with its own clock.
            (gapDays == null || gapDays.isFinite()) && runId >= 0 && durationMs >= 0 &&
            coverage.isFinite() && coverage in 0f..MAX_COVERAGE

    /**
     * What another device keeps of a month, as its file says it: each entry as it is written, and as an answer when it reads as
     * one. An entry that cannot be read is left out of what is taken alone; the others stay.
     */
    private fun foreign(file: File): List<Pair<JsonElement, TravellingEvent?>> =
        try {
            if (!file.isFile || file.length() > MAX_BYTES) {
                emptyList()
            } else {
                ((JSON.parseToJsonElement(file.readText()) as? JsonObject)?.get("events") as? JsonArray ?: JsonArray(emptyList()))
                    .asSequence()
                    .take(MAX_ENTRIES)
                    .map { element ->
                        element to
                            try {
                                JSON.decodeFromJsonElement(TravellingEvent.serializer(), element)
                            } catch (_: Exception) {
                                null
                            }
                    }
                    .toList()
            }
        } catch (_: Exception) {
            emptyList()
        }

    /** True when [raw] says it is something of this month, small enough to be an answer: worth writing back as it came. */
    private fun belongs(raw: JsonElement, from: Long, until: Long): Boolean {
        val at = ((raw as? JsonObject)?.get("at") as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: return false
        return at in from until until && raw.toString().length <= MAX_CARRIED_TEXT
    }

    /** The first and the first-after-last millisecond of the month named `2026-12`; null when [month] does not name one. */
    private fun boundsOf(month: String): Pair<Long, Long>? {
        if (!MONTH.matches(month)) return null
        return try {
            val start = YearMonth.parse(month)
            if (start.year !in FIRST_YEAR..LAST_YEAR) return null
            start.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() to start.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        } catch (_: DateTimeException) {
            null
        }
    }

    // ---- What is not an answer ---------------------------------------------------------------------------------------------------

    private suspend fun state(): FluxPortable.State =
        FluxPortable.read(
            prefs = dao.kvGet(FluxPortable.PREFS),
            dates = dao.kvGet(FluxPortable.PREFS_AT),
            useless = dao.kvGet(FluxPortable.USELESS),
            quests = dao.kvGet(FluxPortable.QUESTS),
            days = dao.days().associate { it.day to it.supplyItems },
            horizon = clock() + ONE_DAY_MS,
        )

    private suspend fun mergeState(file: File): WorkMerge {
        val text = withContext(io) { if (file.isFile && file.length() <= MAX_BYTES) file.readText() else null }
        return database.withTransaction {
            val mine = state()
            // A file that is not a state says nothing: what this device holds is worth sending, if it holds anything.
            val theirs = text?.let { FluxPortable.decode(it, clock() + ONE_DAY_MS) } ?: return@withTransaction WorkMerge(took = false, ahead = !mine.isEmpty)
            val merged = FluxPortable.join(mine, theirs)
            if (merged != mine) {
                dao.kvPut(KvEntity(FluxPortable.PREFS, FluxPortable.prefsWith(dao.kvGet(FluxPortable.PREFS), merged)))
                dao.kvPut(KvEntity(FluxPortable.PREFS_AT, FluxPortable.datesWith(merged)))
                if (merged.useless != mine.useless) dao.kvPut(KvEntity(FluxPortable.USELESS, FluxPortable.uselessWith(merged)))
                if (merged.quests != null && merged.quests != mine.quests) dao.kvPut(KvEntity(FluxPortable.QUESTS, merged.quests!!))
                for ((day, items) in merged.days) if (mine.days[day] != items) dao.putDay(FeedDayEntity(day = day, supplyItems = items))
            }
            WorkMerge(took = merged != mine, ahead = merged != theirs)
        }
    }

    /** The same answer on two devices: the same moment, the same idea, the same form, the same verdict. */
    private data class Key(val at: Long, val factId: String, val itemKey: String, val verdict: String)

    private companion object {
        /** The part that holds what is not an answer. Its name is read in the person's Drive: « Flux etat ». */
        const val STATE = "etat"
        const val STATE_FILE = "state.json"
        const val EVENTS_FILE = "events.json"

        val JSON = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            coerceInputValues = true
        }

        val MONTH = Regex("\\d{4}-\\d{2}")
        const val FIRST_YEAR = 2020
        const val LAST_YEAR = 2200

        /** 1 January 2020: the game did not exist before, and a log dated earlier was written by a clock that was wrong. */
        const val FIRST_MOMENT = 1_577_836_800_000L
        const val ONE_DAY_MS = 24L * 60 * 60 * 1000

        val ORDER: Comparator<TravellingEvent> = compareBy<TravellingEvent>({ it.at }, { it.factId }, { it.itemKey }, { it.verdict })

        val KINDS = ItemKind.entries.mapTo(HashSet()) { it.name }
        val FRESHNESS = Freshness.entries.mapTo(HashSet()) { it.name }
        val VERDICTS = Verdict.entries.mapTo(HashSet()) { it.name }
        val EVIDENCE = EvidenceClass.entries.mapTo(HashSet()) { it.name }
        val ENGINES = AiEngineKind.entries.mapTo(HashSet()) { it.name }
        val CONFIDENCE = Confidence.entries.mapTo(HashSet()) { it.name }
        val MODES = AnswerMode.entries.mapTo(HashSet()) { it.name }

        // A month of answers is some tens of kilobytes. A file far beyond that was not written by the app, and is not read.
        const val MAX_BYTES = 8L * 1024 * 1024
        const val MAX_ENTRIES = 60_000
        const val MAX_EVENTS = 30_000
        const val MAX_CARRIED = 5_000
        const val MAX_CARRIED_TEXT = 2_000
        const val MAX_TEXT = 300
        const val MAX_COUNT = 1_000_000

        /** Far above what any answer earns, bonuses included, and low enough that a file cannot invent a fortune. */
        const val MAX_POINTS = 1_000
        const val MAX_COVERAGE = 100f
    }
}
