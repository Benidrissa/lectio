package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FeedEventStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * What the service remembers in the key-value table of the store, besides the preferences: the run counter, the facts flagged as
 * useless, and the skips of the current day. Every read of a damaged value gives the empty answer.
 */
internal class FeedKv(private val store: FeedEventStore) {
    /** The next run number: 1, 2, 3... */
    suspend fun nextRunId(): Long {
        val next = (store.kvGet(RUN_SEQ)?.toLongOrNull() ?: 0L) + 1
        store.kvPut(RUN_SEQ, next.toString())
        return next
    }

    suspend fun useless(): Set<FactId> =
        (parse(store.kvGet(USELESS)) as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.map { FactId(it) }
            ?.toSet()
            .orEmpty()

    suspend fun addUseless(id: FactId) {
        val all = useless() + id
        store.kvPut(USELESS, JsonArray(all.map { JsonPrimitive(it.value) }).toString())
    }

    /** The facts skipped twice or more on [day]: they are left out of the runs of that day. */
    suspend fun skippedTwice(day: Long): Set<FactId> =
        counts(day).filterValues { it >= 2 }.keys.map { FactId(it) }.toSet()

    suspend fun addSkip(day: Long, id: FactId) {
        val counts = counts(day)
        val skips = (counts[id.value] ?: 0) + 1
        val counted = JsonObject((counts + (id.value to skips)).mapValues { JsonPrimitive(it.value) })
        store.kvPut(SKIPS, JsonObject(mapOf("day" to JsonPrimitive(day), "counts" to counted)).toString())
    }

    private suspend fun counts(day: Long): Map<String, Int> {
        val saved = parse(store.kvGet(SKIPS)) as? JsonObject ?: return emptyMap()
        if ((saved["day"] as? JsonPrimitive)?.longOrNull != day) return emptyMap()
        val counts = saved["counts"] as? JsonObject ?: return emptyMap()
        return counts.mapNotNull { (key, value) -> (value as? JsonPrimitive)?.intOrNull?.let { key to it } }.toMap()
    }

    private fun parse(text: String?) =
        try {
            text?.let { Json.parseToJsonElement(it) }
        } catch (e: Exception) {
            null
        }

    internal companion object {
        const val RUN_SEQ = "run_seq"
        const val USELESS = "useless"
        const val SKIPS = "skips"
    }
}
