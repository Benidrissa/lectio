package io.github.benidrissa.lectio.sync

import io.github.benidrissa.lectio.data.sync.DocumentState
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException

/** What this device remembers of one document after it last agreed with the folder about it. */
@Serializable
internal data class DocumentMark(
    /** MD5 of the document's state file when this device last read or wrote it: another MD5 means another device wrote since. */
    val stateMd5: String? = null,
    /** The state both sides had then. What differs from it on this device was changed here; in the folder, elsewhere. */
    val base: DocumentState? = null,
    /**
     * What the state file held that this version of the app does not know: a newer version, on another device, wrote it. It is
     * written back with every change this device makes, so that an older version never erases what a newer one keeps there.
     */
    val extra: JsonObject? = null,
    /** MD5 of the file that holds what an AI wrote for the document, when this device last merged it or wrote it. */
    val workMd5: String? = null,
    /** What this device itself held of that work at that moment (see `DocumentWork.stamp`): another stamp means it changed here since. */
    val workStamp: String? = null,
    /** How many times in a row this device sent that file again without anything having changed here (see `SyncEngine.shelf`). */
    val workRepeats: Int = 0,
    /** The same three, for the file that holds what the person did with the document (answers, review cards, sessions). */
    val historyMd5: String? = null,
    val historyStamp: String? = null,
    val historyRepeats: Int = 0,
)

/** What this device remembers of one part of a log the app keeps for the person as a whole: as for a document's small archives. */
@Serializable
internal data class JournalMark(val md5: String? = null, val stamp: String? = null, val repeats: Int = 0)

/**
 * What this device remembers between two synchronisations. A document that has a mark here and is no longer in the library was
 * deleted by the person on this device: that is the only way a deletion is ever told to the other devices. A document without a
 * mark was never synchronised from here, and nothing that happens in the folder can delete it.
 */
@Serializable
internal data class Ledger(
    /** The account and the folder the marks are about. With another account or another folder, the marks mean nothing. */
    val account: String? = null,
    val folder: String? = null,
    val documents: Map<String, DocumentMark> = emptyMap(),
    val settingsMd5: String? = null,
    /** The settings and the dictionary both sides had when they last agreed, with the fields this version of the app does not know. */
    val settingsBase: JsonObject? = null,
    /**
     * What this device itself held at that moment, as it writes it. It can differ from [settingsBase]: a value written by a newer
     * version reads here as a default. What the person changed on this device is the difference with this, not with the base.
     */
    val settingsLocal: JsonObject? = null,
    /** What the settings file held beside the settings that this version does not know: written back as it is, like [DocumentMark.extra]. */
    val settingsExtra: JsonObject? = null,
    /** MD5 of the secrets file when this device last agreed with it. */
    val secretsMd5: String? = null,
    /** A fingerprint of the secrets this device held at that moment, never the secrets themselves: this file is not sealed. */
    val secretsMark: String? = null,
    /** The parts of the logs kept for the person as a whole, by the mark of their archive (`flux.2026-12`). */
    val journals: Map<String, JournalMark> = emptyMap(),
)

/**
 * The ledger's file. A file that cannot be read is an empty ledger. That never deletes anything, here or elsewhere; what it costs
 * is comparing everything once more, and that a document deleted on another device in the meantime comes back from this one
 * (this device no longer knows that it had synchronised it, and does not delete its own copy on the word of the folder).
 */
internal class LedgerStore(private val file: File) {
    fun load(): Ledger =
        try {
            if (file.isFile) SyncJson.decodeFromString(Ledger.serializer(), file.readText(Charsets.UTF_8)) else Ledger()
        } catch (_: Exception) {
            Ledger()
        }

    /** Written beside the file and renamed over it: a crash never leaves half a ledger. */
    fun save(ledger: Ledger) {
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, file.name + ".tmp")
        try {
            temporary.writeText(SyncJson.encodeToString(Ledger.serializer(), ledger), Charsets.UTF_8)
            if (!temporary.renameTo(file)) throw IOException("Cannot write the synchronisation ledger")
        } finally {
            temporary.delete()
        }
    }

    fun clear() {
        file.delete()
    }
}
