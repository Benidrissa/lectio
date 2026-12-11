package io.github.benidrissa.lectio.sync

import io.github.benidrissa.lectio.data.sync.DocumentState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * The JSON of everything this module writes, on the phone and in the Drive folder. Defaults are written, so that two devices that
 * hold the same value write the same text; unknown fields and unknown enum values never make a read fail, because a device that
 * was updated first writes them before the other can read them.
 */
internal val SyncJson: Json =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        coerceInputValues = true
    }

/** Which side is kept where both changed the same thing since they last agreed. */
internal enum class Prefer { LOCAL, REMOTE }

/**
 * Merging two devices' versions of the same thing, knowing the version they last agreed on (the base): what only one of them
 * changed is kept, whoever it was.
 */
internal object Merge {
    /**
     * [local] and [remote] merged key by key, objects inside objects too. For each key: equal on both sides, that value; changed
     * on one side only since [base], that side's; changed on both, [prefer]'s. A key that one side removed is removed, unless the
     * other side changed it. Anything that is not an object (a number, a text, a list) is one value, never merged inside.
     */
    fun json(base: JsonObject, local: JsonObject, remote: JsonObject, prefer: Prefer): JsonObject {
        val out = LinkedHashMap<String, JsonElement>()
        for (key in local.keys + remote.keys) {
            val merged = value(base[key].orNull(), local[key].orNull(), remote[key].orNull(), prefer)
            if (merged != null) out[key] = merged
        }
        return JsonObject(out)
    }

    private fun value(base: JsonElement?, local: JsonElement?, remote: JsonElement?, prefer: Prefer): JsonElement? =
        when {
            local == remote -> local
            local is JsonObject && remote is JsonObject -> json(base as? JsonObject ?: JsonObject(emptyMap()), local, remote, prefer)
            local == base -> remote
            remote == base -> local
            prefer == Prefer.LOCAL -> local
            else -> remote
        }

    /**
     * What a device has to say, when it cannot write everything it was told: [agreed], the version both sides last agreed on, with
     * what changed on this device between [then] (what the device itself held at that moment) and [now].
     *
     * The two are not the same thing. A newer version of the app, on another device, may have written a setting this version does
     * not know, or a value it cannot hold (it then reads as the default, or is brought back inside a range). This device did not
     * change that setting: it only cannot show it. Comparing [now] with [agreed] would take the difference for a change made here,
     * and send the older version's value back over the newer one's. Comparing [now] with [then] sees only what the person did.
     */
    fun withLocalChanges(agreed: JsonObject, then: JsonObject, now: JsonObject): JsonObject = json(base = then, local = now, remote = agreed, prefer = Prefer.LOCAL)

    /** A JSON null and a missing key are the same thing here: this module never writes nulls. */
    private fun JsonElement?.orNull(): JsonElement? = if (this is JsonNull) null else this

    /**
     * The state of a document on this device and in the Drive folder, merged. The blocks seen are added together: seeing is never
     * undone. Title, language, type and "finished" each follow the side that changed them since [base]; when both did, or when
     * the two devices never agreed on anything yet, the side that read last.
     *
     * The position follows the same rule, with its own clock ([DocumentState.positionAt], when the position really moved) and
     * not the date of the last opening: opening a document stamps it with the time even when the person does not move in it. A
     * device that still showed an old position, and on which the document was merely opened, would otherwise send that old
     * position back over the page the person had reached on another device.
     *
     * Two devices that merge the same two states get the same result, whichever of them is "local": without that, each would keep
     * its own value and write it over the other's at every synchronisation, for ever.
     */
    fun states(base: DocumentState?, local: DocumentState, remote: DocumentState): DocumentState {
        val newer = lastRead(local, remote)

        fun <T> pick(of: (DocumentState) -> T): T {
            val here = of(local)
            val there = of(remote)
            if (here == there) return here
            if (base != null) {
                val before = of(base)
                if (here == before) return there
                if (there == before) return here
            }
            return of(newer)
        }

        // Which side the position comes from. Null: both are on the same block.
        val position: DocumentState? =
            when {
                local.lastBlock == remote.lastBlock -> null
                base != null && local.lastBlock == base.lastBlock -> remote
                base != null && remote.lastBlock == base.lastBlock -> local
                else -> lastMoved(local, remote)
            }

        return DocumentState(
            title = pick { it.title }.ifBlank { newer.title.ifBlank { if (newer === local) remote.title else local.title } },
            language = pick { it.language },
            docTypeOverride = pick { it.docTypeOverride },
            finishedAt = pick { it.finishedAt },
            // The document was last opened at the later of the two times, wherever the position comes from.
            lastOpenedAt = listOfNotNull(local.lastOpenedAt, remote.lastOpenedAt).maxOrNull(),
            lastBlock = (position ?: local).lastBlock,
            // On the same block, the position is as old as the first of the two that reached it.
            positionAt = if (position != null) movedAt(position) else listOfNotNull(movedAt(local), movedAt(remote)).minOrNull(),
            seen = DocumentState.unionOfSeen(local.seen, remote.seen),
        )
    }

    /** When the position of [state] moved; a state that does not say is taken at the date it was last opened. */
    private fun movedAt(state: DocumentState): Long? = state.positionAt ?: state.lastOpenedAt

    /** The one of the two whose position moved last, with the same way out of a tie as [lastRead]. */
    private fun lastMoved(first: DocumentState, second: DocumentState): DocumentState {
        val a = movedAt(first) ?: Long.MIN_VALUE
        val b = movedAt(second) ?: Long.MIN_VALUE
        return if (a != b) (if (a > b) first else second) else lastRead(first, second)
    }

    /**
     * The one of the two that was read last. When neither was ever opened, or both in the same millisecond, something that both
     * devices work out alike decides: the order of the two states as text.
     */
    private fun lastRead(first: DocumentState, second: DocumentState): DocumentState {
        val a = first.lastOpenedAt ?: Long.MIN_VALUE
        val b = second.lastOpenedAt ?: Long.MIN_VALUE
        if (a != b) return if (a > b) first else second
        val textOfFirst = SyncJson.encodeToString(DocumentState.serializer(), first.copy(seen = ""))
        val textOfSecond = SyncJson.encodeToString(DocumentState.serializer(), second.copy(seen = ""))
        return if (textOfFirst >= textOfSecond) first else second
    }
}
