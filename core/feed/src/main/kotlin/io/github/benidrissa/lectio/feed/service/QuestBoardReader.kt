package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.FactLevels
import io.github.benidrissa.lectio.feed.FeedHistory
import io.github.benidrissa.lectio.feed.QuestBoard
import io.github.benidrissa.lectio.feed.QuestKind
import io.github.benidrissa.lectio.feed.QuestPlan
import io.github.benidrissa.lectio.feed.Quests
import io.github.benidrissa.lectio.model.FeedEventStore
import io.github.benidrissa.lectio.model.FeedSources
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.time.ZoneId

/** Tells the quests of the day and how far along they are. */
fun interface QuestSource {
    suspend fun board(now: Long): QuestBoard
}

/**
 * The quests of the day, read from the log of the feed.
 *
 * The quests of a day are chosen once, the first time the day has enough to work on, and written in the key-value table of the
 * store: they do not change under the person's eyes when the supply moves. Their progress is never stored: it is counted again
 * from the log at every reading, so a contest or a reset of the game is taken into account by itself. Nothing else is written,
 * and nothing of the library is touched. The work runs on [dispatcher].
 */
class QuestBoardReader(
    private val store: FeedEventStore,
    private val sources: FeedSources,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : QuestSource {
    private val mutex = Mutex()
    private val kv = FeedKv(store)

    override suspend fun board(now: Long): QuestBoard =
        mutex.withLock {
            withContext(dispatcher) {
                val zone = zone()
                val day = DayClock.dayOf(now, zone)
                val prefs = PrefsJson.decode(store.kvGet(PREFS))
                val counted = FeedHistory.counted(store.all(), prefs, day)
                var plans = decode(store.kvGet(QUESTS), day)
                if (plans.isEmpty()) {
                    val useless = kv.useless()
                    val snapshots = sources.snapshots(now).filter { it.fact.id !in useless }
                    val states = snapshots.associate { it.fact.id to FactLevels.replay(it, counted, now) }
                    plans = Quests.choose(day, Quests.supply(snapshots, states, counted, prefs, day, now, zone))
                    if (plans.isNotEmpty()) store.kvPut(QUESTS, encode(day, plans))
                }
                QuestBoard(day, Quests.progress(plans, counted, day))
            }
        }

    internal companion object {
        /** The key under which [FeedServiceImpl] keeps the preferences (a test holds the two together). */
        const val PREFS = "prefs"
        const val QUESTS = "quests"

        fun encode(day: Long, plans: List<QuestPlan>): String =
            JsonObject(
                mapOf(
                    "day" to JsonPrimitive(day),
                    "quests" to JsonArray(plans.map { JsonObject(mapOf("kind" to JsonPrimitive(it.kind.name), "target" to JsonPrimitive(it.target))) }),
                ),
            ).toString()

        /**
         * The quests written for [day]; none when the text is those of another day, damaged, or holds a quest this version does
         * not know or a target that makes no sense (the day then chooses again).
         */
        fun decode(text: String?, day: Long): List<QuestPlan> {
            val saved = parse(text) ?: return emptyList()
            if ((saved["day"] as? JsonPrimitive)?.longOrNull != day) return emptyList()
            val entries = saved["quests"] as? JsonArray ?: return emptyList()
            val plans =
                entries.map { entry ->
                    val fields = entry as? JsonObject ?: return emptyList()
                    val name = (fields["kind"] as? JsonPrimitive)?.contentOrNull
                    val kind = QuestKind.values().firstOrNull { it.name == name } ?: return emptyList()
                    val target = (fields["target"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 } ?: return emptyList()
                    QuestPlan(kind, target)
                }
            return if (plans.map { it.kind }.distinct().size == plans.size) plans else emptyList()
        }

        private fun parse(text: String?): JsonObject? =
            try {
                text?.let { Json.parseToJsonElement(it) } as? JsonObject
            } catch (e: Exception) {
                null
            }
    }
}
