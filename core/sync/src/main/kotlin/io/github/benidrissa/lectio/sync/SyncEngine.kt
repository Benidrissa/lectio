package io.github.benidrissa.lectio.sync

import io.github.benidrissa.lectio.data.sync.DamagedBookException
import io.github.benidrissa.lectio.data.sync.DocumentState
import io.github.benidrissa.lectio.data.sync.LibrarySync
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.PronunciationRepository
import io.github.benidrissa.lectio.model.SyncProgress
import io.github.benidrissa.lectio.model.SyncReport
import io.github.benidrissa.lectio.model.SyncStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException

/** The settings file of the folder. [settings] and [pronunciation] are what is merged; the rest says who wrote it and when. */
@Serializable
internal data class SettingsFile(
    val format: Int = FORMAT,
    val updatedAt: Long = 0,
    val device: String = "",
    /** `AppSettings` without what belongs to one device. */
    val settings: JsonObject = JsonObject(emptyMap()),
    /** The pronunciation dictionary: one object per entry, under a key made of its language and its written form. */
    val pronunciation: JsonObject = JsonObject(emptyMap()),
) {
    /** The part two devices merge. */
    fun body(): JsonObject = bodyOf(settings, pronunciation)

    companion object {
        const val FORMAT = 1
        const val SETTINGS = "settings"
        const val PRONUNCIATION = "pronunciation"

        fun bodyOf(settings: JsonObject, pronunciation: JsonObject): JsonObject =
            JsonObject(mapOf(SETTINGS to settings, PRONUNCIATION to pronunciation))
    }
}

/**
 * One synchronisation, from start to end, between this device's library and the folder.
 *
 * In order: the settings; then each document's small state file (reading position, blocks seen, title, deletions), which is
 * quick; then the books the folder has and this device has not; then the books this device has and the folder has not, which is
 * the slow part. Each step leaves the ledger true, so that a pass cut short (no more network, the app closed) loses nothing and
 * the next one carries on.
 *
 * Nothing is ever deleted on this device unless another device of the person wrote, on purpose, that the document was deleted,
 * and this device had synchronised that document before. A folder emptied or thrown away in Drive makes this device send
 * everything again; it never empties the library.
 */
internal class SyncEngine(
    private val library: LibrarySync,
    private val pronunciation: PronunciationRepository,
    private val remote: RemoteStore,
    private val ledgers: LedgerStore,
    /** Where a book's archive is written before it is sent, and after it was received. Emptied at each pass. */
    private val workDirectory: File,
    private val clock: () -> Long,
    /** True when the network is not metered: asked before each book. */
    private val unmetered: () -> Boolean,
    private val deviceName: String,
) {
    private class Tally {
        var sent = 0
        var received = 0
        var removed = 0
        var waiting = 0
        var failed = 0
        var newer = false
    }

    /** What reading a small file of the folder gave. */
    private sealed interface Read<out T> {
        /** [extra] is what the file holds that this version of the app does not know. */
        class Ok<T>(val value: T, val extra: JsonObject) : Read<T>

        /** Written by a newer version of the app, in a form this one must leave alone. */
        data object Newer : Read<Nothing>

        /** Not something any version of the app wrote: cut short, or changed by hand. */
        data object Damaged : Read<Nothing>
    }

    suspend fun run(wifiOnly: Boolean, onProgress: (SyncProgress) -> Unit = {}): SyncReport {
        onProgress(SyncProgress(SyncStep.PREPARING))
        workDirectory.deleteRecursively()
        workDirectory.mkdirs()
        try {
            val account = remote.account()
            var ledger = ledgers.load()
            val folder = remote.openFolder(known = ledger.folder.takeIf { ledger.account == account.email })
            // Another account, or another folder (the first one was thrown away in Drive): what was known is about something else.
            if (ledger.account != account.email || ledger.folder != folder) ledger = Ledger(account = account.email, folder = folder)
            ledgers.save(ledger)

            val listing = remote.list(folder)
            val tally = Tally()

            onProgress(SyncProgress(SyncStep.SETTINGS))
            ledger = settings(folder, listing.canonical(RemoteKind.SETTINGS), ledger, tally)

            onProgress(SyncProgress(SyncStep.DOCUMENTS))
            // A file that names no document, or names one in a way no document is ever named, is not one of the app's.
            fun byDocument(kind: RemoteKind): Map<String, RemoteFile> =
                listing.filter { it.kind == kind && it.document != null && library.isDocumentId(it.document) }.groupBy { it.document!! }.mapValues { it.value.oldest() }
            val books = byDocument(RemoteKind.BOOK)
            val states = byDocument(RemoteKind.STATE)
            val local = library.states()
            val present = HashMap(local)
            val toReceive = ArrayList<String>()
            for (id in (local.keys + states.keys + ledger.documents.keys).sorted()) {
                ledger = document(id, folder, local[id], states[id], books[id], ledger, present, toReceive, tally)
            }

            ledger = receive(toReceive, states, books, ledger, present, wifiOnly, tally, onProgress)
            send(folder, present, books, wifiOnly, tally, onProgress)

            return SyncReport(
                at = clock(),
                documents = present.size,
                sent = tally.sent,
                received = tally.received,
                removed = tally.removed,
                waitingForWifi = tally.waiting,
                failed = tally.failed,
                newerVersionSeen = tally.newer,
            )
        } finally {
            workDirectory.deleteRecursively()
        }
    }

    // ---- Settings ------------------------------------------------------------------------------------------------------------

    private suspend fun settings(folder: String, file: RemoteFile?, start: Ledger, tally: Tally): Ledger {
        val localSettings = library.portableSettings()
        val dictionary = dictionaryOf(pronunciation.all())
        val localBody = SettingsFile.bodyOf(encode(localSettings), dictionary)

        /** Both sides now hold [base]; [held] is how this device itself writes what it holds. */
        fun agreed(md5: String?, base: JsonObject, held: JsonObject, extra: JsonObject?): Ledger =
            start.copy(settingsMd5 = md5, settingsBase = base, settingsLocal = held, settingsExtra = extra?.takeIf { it.isNotEmpty() }).also(ledgers::save)

        if (file == null) {
            val created = remote.create(folder, SETTINGS_NAME, RemoteKind.SETTINGS, null, settingsBytes(localBody, null))
            return agreed(created.md5, localBody, localBody, null)
        }

        val base = start.settingsBase
        // What this device has to say: the agreed version with what the person changed here since. A setting or a value that this
        // version of the app cannot hold stays as agreed (see Merge.withLocalChanges).
        val mine = if (base == null) localBody else Merge.withLocalChanges(agreed = base, then = start.settingsLocal ?: base, now = localBody)

        if (file.md5 != null && file.md5 == start.settingsMd5 && base != null) {
            // Nobody else wrote: only what changed here, if anything, is sent.
            if (mine == base) return start
            val updated = remote.update(file, settingsBytes(mine, start.settingsExtra))
            return agreed(updated.md5, mine, localBody, start.settingsExtra)
        }

        val remoteBody: JsonObject
        val extra: JsonObject
        when (val read = readSettings(file)) {
            Read.Newer -> {
                tally.newer = true
                return start
            }
            Read.Damaged -> {
                // Not a settings file any more: what this device has replaces it.
                val repaired = remote.update(file, settingsBytes(mine, null))
                return agreed(repaired.md5, mine, localBody, null)
            }
            is Read.Ok -> {
                remoteBody = read.value
                extra = read.extra
            }
        }
        // A device that never agreed with the folder takes the folder's settings wherever its own differ: finding one's settings
        // on a new device is the point. After that, what was changed on the device in hand wins over what was changed elsewhere.
        val merged = if (base == null) Merge.json(DefaultBody, mine, remoteBody, Prefer.REMOTE) else Merge.json(base, mine, remoteBody, Prefer.LOCAL)

        val mergedSettings =
            try {
                SyncJson.decodeFromJsonElement(AppSettings.serializer(), merged[SettingsFile.SETTINGS] as? JsonObject ?: JsonObject(emptyMap()))
            } catch (_: Exception) {
                // A setting changed its shape without the file saying it is of a newer format: left alone.
                tally.newer = true
                return start
            }
        val wanted = merged[SettingsFile.PRONUNCIATION] as? JsonObject ?: JsonObject(emptyMap())
        // A word the person added to the dictionary while this was talking to the Drive must not be taken for one that was removed
        // elsewhere: nothing is touched, and the next pass starts from what they wrote.
        if (wanted != dictionary && dictionaryOf(pronunciation.all()) != dictionary) return start

        // The folder first, this device second, the ledger last. Stopped after the first step, the next pass finds in the folder
        // what it was about to take, and takes it. In the other order this device would hold a value that the ledger does not
        // know came from the folder: the next pass would take it for a change made here, and prefer it to a newer one from elsewhere.
        val written = if (merged == remoteBody) file else remote.update(file, settingsBytes(merged, extra))
        // What follows is short and touches only this device: once started, it goes to its end even if the pass is being stopped,
        // so that what was taken from the folder is never held here without the ledger saying where it came from.
        return withContext(NonCancellable) {
            var settingsNow = localSettings
            if (encode(mergedSettings) != encode(localSettings)) {
                // Null: the person changed a setting while this was going on. The next pass starts from what they chose.
                settingsNow = library.applyPortableSettings(localSettings, mergedSettings) ?: return@withContext start
            }
            val dictionaryNow = if (wanted != dictionary) applyDictionary(wanted, dictionary) else dictionary
            agreed(written.md5, merged, SettingsFile.bodyOf(encode(settingsNow), dictionaryNow), extra)
        }
    }

    private suspend fun readSettings(file: RemoteFile): Read<JsonObject> {
        val json = parse(remote.read(file)) ?: return Read.Damaged
        if (formatOf(json) > SettingsFile.FORMAT) return Read.Newer
        return try {
            val shape = SettingsFile.serializer().descriptor
            val file = SyncJson.decodeFromJsonElement(SettingsFile.serializer(), json)
            Read.Ok(
                SettingsFile.bodyOf(file.settings, canonical(file.pronunciation)),
                JsonObject(json.filterKeys { shape.getElementIndex(it) == CompositeDecoder.UNKNOWN_NAME }),
            )
        } catch (_: Exception) {
            Read.Damaged
        }
    }

    private fun encode(settings: AppSettings): JsonObject = SyncJson.encodeToJsonElement(AppSettings.serializer(), settings).jsonObject

    /** The file as this version writes it, with what a newer version keeps beside the settings and this one does not know. */
    private fun settingsBytes(body: JsonObject, extra: JsonObject?): ByteArray {
        val known =
            SyncJson.encodeToJsonElement(
                SettingsFile.serializer(),
                SettingsFile(
                    updatedAt = clock(),
                    device = deviceName,
                    settings = body[SettingsFile.SETTINGS] as? JsonObject ?: JsonObject(emptyMap()),
                    pronunciation = body[SettingsFile.PRONUNCIATION] as? JsonObject ?: JsonObject(emptyMap()),
                ),
            ).jsonObject
        return JsonObject(extra.orEmpty() + known).toString().toByteArray(Charsets.UTF_8)
    }

    private fun keyOf(written: String, language: String?): String = "${language.orEmpty()}|$written"

    private fun dictionaryOf(entries: List<PronunciationEntry>): JsonObject =
        JsonObject(
            entries.associate { entry ->
                keyOf(entry.written, entry.language) to
                    buildJsonObject {
                        put("written", entry.written)
                        put("spoken", entry.spoken)
                        entry.language?.let { put("language", it) }
                    }
            },
        )

    private fun text(entry: JsonObject, name: String): String? = (entry[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()

    /**
     * A dictionary read from the folder, each entry under the key this app gives it (its language and its written form, without
     * the spaces around them). A file edited by hand may name the same word under another key: left as it is, the same word
     * would be two entries, and a correction made here would be undone by the other one. An entry that is not one (no written
     * form, no spoken form) is left out; what an entry holds beside the three fields is kept.
     */
    private fun canonical(dictionary: JsonObject): JsonObject {
        val out = LinkedHashMap<String, JsonObject>()
        for (value in dictionary.values) {
            val entry = value as? JsonObject ?: continue
            val written = text(entry, "written").orEmpty()
            val spoken = text(entry, "spoken") ?: continue
            if (written.isEmpty()) continue
            val language = text(entry, "language")?.ifEmpty { null }
            val fields = buildJsonObject {
                put("written", written)
                put("spoken", spoken)
                language?.let { put("language", it) }
            }
            out[keyOf(written, language)] = JsonObject(entry - "language" + fields)
        }
        return JsonObject(out)
    }

    /**
     * Brings the dictionary to [wanted]: entries that are gone are removed, new ones added, changed ones said the new way.
     * [snapshot] is the dictionary as it was when the pass read it: an entry that the person added, changed or removed since is
     * theirs, and is left exactly as they put it. Returns the dictionary as this device holds it once [wanted] is taken, without
     * what the person did meanwhile: the next pass sees that as the change it is, and sends it.
     */
    private suspend fun applyDictionary(wanted: JsonObject, snapshot: JsonObject): JsonObject {
        val target = LinkedHashMap<String, PronunciationEntry>()
        for (entry in canonical(wanted).values) {
            val item = entry as JsonObject
            val written = text(item, "written").orEmpty()
            val language = text(item, "language")?.ifEmpty { null }
            target[keyOf(written, language)] = PronunciationEntry(written = written, spoken = text(item, "spoken").orEmpty(), language = language)
        }
        fun spokenThen(key: String): String? = ((snapshot[key] as? JsonObject)?.get("spoken") as? JsonPrimitive)?.content

        // The same word can be there twice on a device (nothing forbids it): the rows of one key are taken together.
        val rows = pronunciation.all().groupBy { keyOf(it.written, it.language) }
        for ((key, same) in rows) {
            val before = spokenThen(key)
            // Not in the snapshot: added meanwhile. No row says it as the snapshot did: changed meanwhile. Both are left alone.
            if (before == null || same.none { it.spoken == before }) continue
            val want = target[key]
            when {
                want == null -> same.forEach { pronunciation.delete(it.id) }
                want.spoken != before || same.size > 1 && same.any { it.spoken != want.spoken } -> {
                    // One row is said the wanted way, and the others of the same word go: two ways of saying one word, of which
                    // the folder only ever knew one, would come back as a change at every pass.
                    pronunciation.save(same.first().copy(spoken = want.spoken))
                    same.drop(1).forEach { pronunciation.delete(it.id) }
                }
            }
        }
        // A wanted entry that this device does not have is added, unless the person removed it meanwhile (it was in the snapshot).
        for ((key, entry) in target) if (key !in rows && key !in snapshot) pronunciation.save(entry)
        return dictionaryOf(target.values.toList())
    }

    // ---- Documents: the small state files -------------------------------------------------------------------------------------

    private suspend fun document(
        id: String,
        folder: String,
        /** The state of the document as the library says it, or null when the library does not have it. */
        stored: DocumentState?,
        file: RemoteFile?,
        book: RemoteFile?,
        start: Ledger,
        present: MutableMap<String, DocumentState>,
        toReceive: MutableList<String>,
        tally: Tally,
    ): Ledger {
        val mark = start.documents[id]
        // The library does not keep when the position moved. Still on the block of the last agreement: it has not moved since, and
        // is as old as it was then. Elsewhere: it moved since, at the latest when the document was last opened.
        val here = stored?.let { state -> state.copy(positionAt = if (mark?.base != null && state.lastBlock == mark.base.lastBlock) mark.base.positionAt ?: mark.base.lastOpenedAt else state.lastOpenedAt) }

        /** Both sides now hold [base]. */
        fun marked(md5: String?, base: DocumentState, extra: JsonObject?): Ledger =
            start.copy(documents = start.documents + (id to DocumentMark(md5, base, extra?.takeIf { it.isNotEmpty() }))).also(ledgers::save)

        fun forgotten(): Ledger = if (mark == null) start else start.copy(documents = start.documents - id).also(ledgers::save)

        if (here == null) {
            if (mark != null) {
                // The person deleted it on this device since the last pass: the other devices are told, and the book goes to the bin.
                if (file != null && !file.deleted) remote.update(file, stateBytes(DocumentState(deleted = true), mark.extra), deleted = true)
                if (book != null) remote.trash(book)
                return forgotten()
            }
            // Never seen here. With its book it is one to receive; a state alone is a book another device is still sending.
            if (file != null && !file.deleted && book != null) toReceive += id
            return start
        }

        if (file == null) {
            // Not in the folder yet, or its state file was thrown away there: what this device has is sent.
            val created = remote.create(folder, "$id.json", RemoteKind.STATE, id, stateBytes(here, mark?.extra))
            return marked(created.md5, here, mark?.extra)
        }

        if (file.md5 != null && file.md5 == mark?.stateMd5 && mark.base != null && !file.deleted) {
            if (here == mark.base) return start
            val updated = remote.update(file, stateBytes(here, mark.extra))
            return marked(updated.md5, here, mark.extra)
        }

        // The mark of a deleted document is on the file itself: its content is not even asked for.
        val read = if (file.deleted) Read.Ok(DocumentState(deleted = true), JsonObject(emptyMap())) else readState(file)
        val there: DocumentState
        val extra: JsonObject
        when (read) {
            Read.Newer -> {
                tally.newer = true
                return start
            }
            Read.Damaged -> {
                // Not a state file any more: the state this device has replaces it.
                val repaired = remote.update(file, stateBytes(here, null))
                return marked(repaired.md5, here, null)
            }
            is Read.Ok -> {
                there = read.value
                extra = read.extra
            }
        }
        if (there.deleted) {
            if (mark != null) {
                // Deleted on another device, and this one had it from the synchronisation: it goes here too.
                library.delete(id)
                present.remove(id)
                tally.removed++
                return forgotten()
            }
            // This device never synchronised it: what the person has here is not deleted on the word of a folder. It is put back.
            val revived = remote.update(file, stateBytes(here, null), deleted = false)
            return marked(revived.md5, here, null)
        }

        val merged = Merge.states(mark?.base, here, there)
        // The folder first, this device second, the ledger last: see the settings, for the same reason.
        val written = if (merged == there.copy(format = DocumentState.FORMAT)) file else remote.update(file, stateBytes(merged, extra))
        return withContext(NonCancellable) {
            // Only what a row holds is compared: when the position moved is not something the library keeps.
            if (merged.copy(positionAt = null) != stored) {
                // What the person changed since the state was read is kept by the library itself; the next pass sends it.
                library.applyState(id, merged, seenHere = stored)
                present[id] = merged
            }
            // What is remembered is the merged state as this library can hold it (see LibrarySync.asHeld).
            marked(written.md5, library.asHeld(merged, stored), extra)
        }
    }

    private suspend fun readState(file: RemoteFile): Read<DocumentState> {
        val json = parse(remote.read(file)) ?: return Read.Damaged
        if (formatOf(json) > DocumentState.FORMAT) return Read.Newer
        return try {
            val shape = DocumentState.serializer().descriptor
            Read.Ok(
                SyncJson.decodeFromJsonElement(DocumentState.serializer(), json),
                JsonObject(json.filterKeys { shape.getElementIndex(it) == CompositeDecoder.UNKNOWN_NAME }),
            )
        } catch (_: Exception) {
            Read.Damaged
        }
    }

    /** The state as this version writes it, with what a newer version keeps in the same file and this one does not know. */
    private fun stateBytes(state: DocumentState, extra: JsonObject?): ByteArray {
        val known = SyncJson.encodeToJsonElement(DocumentState.serializer(), state).jsonObject
        return JsonObject(extra.orEmpty() + known).toString().toByteArray(Charsets.UTF_8)
    }

    private fun parse(bytes: ByteArray): JsonObject? =
        try {
            SyncJson.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
        } catch (_: Exception) {
            null
        }

    /** The format a file says it is of; a file that does not say is of the first. */
    private fun formatOf(json: JsonObject): Int = (json["format"] as? JsonPrimitive)?.intOrNull ?: 1

    // ---- Documents: the books -------------------------------------------------------------------------------------------------

    private suspend fun receive(
        ids: List<String>,
        states: Map<String, RemoteFile>,
        books: Map<String, RemoteFile>,
        start: Ledger,
        present: MutableMap<String, DocumentState>,
        wifiOnly: Boolean,
        tally: Tally,
        onProgress: (SyncProgress) -> Unit,
    ): Ledger {
        var ledger = start
        ids.forEachIndexed { index, id ->
            val file = states[id] ?: return@forEachIndexed
            val book = books[id] ?: return@forEachIndexed
            if (wifiOnly && !unmetered()) {
                tally.waiting++
                return@forEachIndexed
            }
            val archive = File(workDirectory, "$id.zip")
            try {
                val state: DocumentState
                val extra: JsonObject
                when (val read = readState(file)) {
                    Read.Newer -> {
                        tally.newer = true
                        return@forEachIndexed
                    }
                    Read.Damaged -> {
                        tally.failed++
                        return@forEachIndexed
                    }
                    is Read.Ok -> {
                        state = read.value
                        extra = read.extra
                    }
                }
                if (state.deleted) return@forEachIndexed
                onProgress(SyncProgress(SyncStep.RECEIVING, index, ids.size, state.title))
                remote.download(book, archive)
                if (library.importBook(id, archive, state)) {
                    tally.received++
                    present[id] = state
                    ledger = ledger.copy(documents = ledger.documents + (id to DocumentMark(file.md5, library.asHeld(state, null), extra.takeIf { it.isNotEmpty() })))
                    ledgers.save(ledger)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                if (e.failure != RemoteFailure.NOT_FOUND && e.failure != RemoteFailure.FAILED) throw e
                tally.failed++
            } catch (_: DamagedBookException) {
                tally.failed++
            } catch (e: IOException) {
                // A phone that is full stops everything; anything else is this one book's trouble, and the others still come.
                if (e is LocalStorageException || isNoSpace(e)) throw e
                tally.failed++
            } finally {
                archive.delete()
            }
        }
        return ledger
    }

    private suspend fun send(
        folder: String,
        present: Map<String, DocumentState>,
        books: Map<String, RemoteFile>,
        wifiOnly: Boolean,
        tally: Tally,
        onProgress: (SyncProgress) -> Unit,
    ) {
        // The books read last go first: they are the ones the person is most likely to look for on another device.
        val ids =
            present.entries
                .filter { (id, _) -> id !in books && library.hasFiles(id) }
                .sortedWith(compareByDescending<Map.Entry<String, DocumentState>> { it.value.lastOpenedAt ?: 0L }.thenBy { it.key })
        ids.forEachIndexed { index, (id, state) ->
            if (wifiOnly && !unmetered()) {
                tally.waiting++
                return@forEachIndexed
            }
            onProgress(SyncProgress(SyncStep.SENDING, index, ids.size, state.title))
            val archive = File(workDirectory, "$id.zip")
            try {
                library.exportBook(id, archive)
                remote.upload(folder, bookName(state.title, id), id, archive)
                tally.sent++
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                if (e.failure != RemoteFailure.NOT_FOUND && e.failure != RemoteFailure.FAILED) throw e
                tally.failed++
            } catch (_: NoSuchElementException) {
                // Deleted while the pass was running: the next pass tells the other devices.
            } catch (e: IOException) {
                // No room left to write the archive stops everything; a file of this book that cannot be read is this book's trouble.
                if (isNoSpace(e)) throw e
                tally.failed++
            } finally {
                archive.delete()
            }
        }
    }

    /** A name the person can recognise in Drive. What says which book it is, for the app, is a mark on the file, not its name. */
    private fun bookName(title: String, id: String): String {
        val clean = title.map { if (it.isLetterOrDigit() || it in " -_.,'’()") it else ' ' }.joinToString("").replace(Regex("\\s+"), " ").trim().take(80)
        return "${clean.ifEmpty { "Document" }} (${id.take(8)}).lectio.zip"
    }

    /** The file of this kind both devices use when two of them created one at the same moment: the older, then the smaller id. */
    private fun List<RemoteFile>.canonical(kind: RemoteKind): RemoteFile? = filter { it.kind == kind }.takeIf { it.isNotEmpty() }?.oldest()

    private fun List<RemoteFile>.oldest(): RemoteFile = minWith(compareBy<RemoteFile> { it.createdTime.orEmpty() }.thenBy { it.id })

    private companion object {
        const val SETTINGS_NAME = "reglages.json"

        /** What a device that changed nothing has: the base of a first merge. */
        val DefaultBody: JsonObject =
            SettingsFile.bodyOf(SyncJson.encodeToJsonElement(AppSettings.serializer(), AppSettings()).jsonObject, JsonObject(emptyMap()))
    }
}
