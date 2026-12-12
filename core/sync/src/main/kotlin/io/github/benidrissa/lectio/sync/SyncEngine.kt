package io.github.benidrissa.lectio.sync

import io.github.benidrissa.lectio.data.sync.DamagedBookException
import io.github.benidrissa.lectio.data.sync.DocumentState
import io.github.benidrissa.lectio.data.sync.LibrarySync
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.LibraryWork
import io.github.benidrissa.lectio.model.PortableSecret
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.PronunciationRepository
import io.github.benidrissa.lectio.model.SecretsPort
import io.github.benidrissa.lectio.model.SyncProgress
import io.github.benidrissa.lectio.model.SyncReport
import io.github.benidrissa.lectio.model.SyncStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.spec.SecretKeySpec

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

/** The secrets file of the folder: [sealed] is [SecretsBody] as JSON, sealed with the file's private mark, in Base64. */
@Serializable
internal data class SecretsFile(val format: Int = FORMAT, val sealed: String = "") {
    companion object {
        const val FORMAT = 1
    }
}

/** What the secrets file seals. A newer version may keep more in it: what this one does not know is written back as it came. */
@Serializable
internal data class SecretsBody(
    /** The key of the cloud AI, or null when the person removed it. */
    val cloudKey: String? = null,
    /** When the person gave it or removed it. */
    val cloudKeyAt: Long = 0,
    val device: String = "",
) {
    // Never printed: it holds the key.
    override fun toString(): String = "SecretsBody"
}

/** The first entry of the archive that holds what an AI wrote for one document. */
@Serializable
internal data class WorkManifest(val format: Int = FORMAT, val document: String = "", val device: String = "", val at: Long = 0) {
    companion object {
        const val FORMAT = 1
    }
}

/**
 * One synchronisation, from start to end, between this device's library and the folder.
 *
 * In order: the settings and the person's secrets; then each document's small state file (reading position, blocks seen, title,
 * deletions), which is quick; then the books the folder has and this device has not; then what an AI wrote for the documents
 * and what the person did with them (see [DocumentWork] and [Shelf]); then the books this device has and the folder has not,
 * which is the slow part. Each step leaves the ledger true, so that a pass cut short (no more network, the app closed) loses
 * nothing and the next one carries on.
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
    /** What an AI wrote for the documents and the person paid for: brought up to date on both sides at every pass. */
    private val works: List<DocumentWork> = emptyList(),
    /** The person's secrets, or null when this pass has none to carry. */
    private val secrets: SecretsPort? = null,
    /** What the person did with the documents (answers, review cards, sessions): brought up to date on both sides at every pass. */
    private val history: List<DocumentWork> = emptyList(),
    /** The logs the app keeps for the person as a whole (the game's): brought up to date part by part. */
    private val journals: List<LibraryWork> = emptyList(),
) {
    private class Tally {
        var sent = 0
        var received = 0
        var removed = 0
        var waiting = 0
        var failed = 0
        var newer = false
        var aiSent = 0
        var aiReceived = 0
        var historySent = 0
        var historyReceived = 0
        var gameSent = 0
        var gameReceived = 0
    }

    /**
     * One kind of small archive the folder keeps for each document, which every device completes with what it has and takes
     * what it lacks from (see [shelf]). There are two: what an AI wrote for the document, which changes when the person pays for
     * more; and what the person did with it, which changes every day. Kept apart, a review made on the phone does not send the
     * translations of a whole book again.
     */
    private class Shelf(
        val kind: RemoteKind,
        val parts: List<DocumentWork>,
        val step: SyncStep,
        /** How the archive's name ends in the folder, where the person can read it. */
        val ending: String,
        /** What the ledger remembers of the archive of one document, and how it is noted there. */
        val md5: (DocumentMark) -> String?,
        val stamp: (DocumentMark) -> String?,
        val repeats: (DocumentMark) -> Int,
        val marked: (mark: DocumentMark, md5: String?, stamp: String?, repeats: Int) -> DocumentMark,
        val sent: (Tally) -> Unit,
        val received: (Tally) -> Unit,
    )

    private val aiShelf =
        Shelf(
            RemoteKind.WORK, works, SyncStep.AI_WORK, "ia",
            md5 = { it.workMd5 },
            stamp = { it.workStamp },
            repeats = { it.workRepeats },
            marked = { mark, md5, stamp, repeats -> mark.copy(workMd5 = md5, workStamp = stamp, workRepeats = repeats) },
            sent = { it.aiSent++ },
            received = { it.aiReceived++ },
        )

    private val historyShelf =
        Shelf(
            RemoteKind.HISTORY, history, SyncStep.HISTORY, "historique",
            md5 = { it.historyMd5 },
            stamp = { it.historyStamp },
            repeats = { it.historyRepeats },
            marked = { mark, md5, stamp, repeats -> mark.copy(historyMd5 = md5, historyStamp = stamp, historyRepeats = repeats) },
            sent = { it.historySent++ },
            received = { it.historyReceived++ },
        )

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
            val sealed = listing.canonical(RemoteKind.SECRETS)
            ledger = secrets(folder, sealed, ledger, tally)
            // Two devices that gave the key at the same moment each created a file, and every device uses the older one. The
            // other is never read again, and would keep a key sealed in the folder after the person removed it: it goes.
            if (secrets != null && sealed != null) for (file in listing) if (file.kind == RemoteKind.SECRETS && file.id != sealed.id) remote.trash(file)

            onProgress(SyncProgress(SyncStep.DOCUMENTS))
            // A file that names no document, or names one in a way no document is ever named, is not one of the app's.
            fun byDocument(kind: RemoteKind): Map<String, RemoteFile> =
                listing.filter { it.kind == kind && it.document != null && library.isDocumentId(it.document) }.groupBy { it.document!! }.mapValues { it.value.oldest() }
            val books = byDocument(RemoteKind.BOOK)
            val states = byDocument(RemoteKind.STATE)
            val written = byDocument(RemoteKind.WORK)
            val histories = byDocument(RemoteKind.HISTORY)
            val local = library.states()
            val present = HashMap(local)
            val toReceive = ArrayList<String>()
            for (id in (local.keys + states.keys + ledger.documents.keys).sorted()) {
                ledger = document(id, folder, local[id], states[id], books[id], listOfNotNull(written[id], histories[id]), ledger, present, toReceive, tally)
            }

            ledger = receive(toReceive, states, books, ledger, present, wifiOnly, tally, onProgress)
            // Before the books are sent, which is the slow part: what was paid for is small, and is what must not be lost. So is
            // what the person did, which the other device needs today, not when the last book has gone.
            ledger = shelf(aiShelf, folder, written, listing.filter { it.kind == RemoteKind.WORK }, states, ledger, present, wifiOnly, tally, onProgress)
            ledger = shelf(historyShelf, folder, histories, listing.filter { it.kind == RemoteKind.HISTORY }, states, ledger, present, wifiOnly, tally, onProgress)
            journals(folder, listing, ledger, wifiOnly, tally)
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
                aiSent = tally.aiSent,
                aiReceived = tally.aiReceived,
                historySent = tally.historySent,
                historyReceived = tally.historyReceived,
                gameSent = tally.gameSent,
                gameReceived = tally.gameReceived,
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

    // ---- The person's secrets ---------------------------------------------------------------------------------------------------

    /**
     * The key of the cloud AI follows the person: typed once, it is on every device they link. Whoever heard the person last
     * wins (the key was given, changed or removed there at a later moment), and a removal is a wish like another: it reaches the
     * other devices. A device that merely lost its key (a phone restored, a key storage reset) removes nothing: it takes the
     * key back from the folder.
     *
     * The key is never in the folder in clear. The file's content is sealed (AES-256-GCM) and what opens it is a private mark
     * of the file, which Drive gives to this app only: the file as the person sees it in Drive, as another tool copies it or as
     * another application reads it does not give the key. Whoever can sign in to the Google account and authorise this app
     * can read it: the account is what protects it, as it protects the books.
     *
     * The agreement to send text to the cloud is not carried: it is given on each device.
     */
    private suspend fun secrets(folder: String, file: RemoteFile?, start: Ledger, tally: Tally): Ledger {
        val port = secrets ?: return start
        val mine =
            try {
                port.cloudKey()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The key cannot be read just now: nothing is said about it, in either direction.
                return start
            }
        val held = fingerprint(mine)

        fun agreed(md5: String?, mark: String): Ledger =
            if (start.secretsMd5 == md5 && start.secretsMark == mark) start else start.copy(secretsMd5 = md5, secretsMark = mark).also(ledgers::save)

        suspend fun created(): Ledger {
            val seal = newSeal()
            val made = remote.create(folder, SECRETS_NAME, RemoteKind.SECRETS, null, secretsBytes(mine, seal, null), seal = seal)
            return agreed(made.md5, held)
        }

        if (file == null) {
            // A removal is not announced to a folder that holds no key: there is nothing to remove there.
            return if (mine.value == null) start else created()
        }
        if (file.md5 != null && file.md5 == start.secretsMd5 && held == start.secretsMark) return start

        val theirs: PortableSecret
        val extra: JsonObject
        when (val read = readSecrets(file)) {
            Read.Newer -> {
                tally.newer = true
                return start
            }
            Read.Damaged -> {
                // Not something this app sealed, or what opened it is gone. With a key to keep, this device writes the file anew.
                if (mine.value == null) return start
                remote.trash(file)
                return created()
            }
            is Read.Ok -> {
                theirs = read.value
                extra = read.extra
            }
        }
        val seal = file.seal ?: return start
        return when {
            mine.value == theirs.value -> agreed(file.md5, held)
            heardLast(mine, theirs) -> agreed(remote.update(file, secretsBytes(mine, seal, extra)).md5, held)
            else -> {
                val taken =
                    try {
                        port.adoptCloudKey(theirs)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                // Refused by this device's key storage: it is offered again at the next pass.
                if (taken) agreed(file.md5, fingerprint(theirs)) else start
            }
        }
    }

    /** True when [mine] is what the person said last, and so what the folder must hold. Both devices answer alike. */
    private fun heardLast(mine: PortableSecret, theirs: PortableSecret): Boolean =
        when {
            // Nothing is known here: never given, or lost. That is not something the person said.
            mine.value == null && mine.at == 0L -> false
            theirs.value == null && theirs.at == 0L -> true
            mine.at != theirs.at -> mine.at > theirs.at
            else -> fingerprint(mine) > fingerprint(theirs)
        }

    /** Tells one secret from another without being one: what the ledger keeps, since the ledger is not sealed. */
    private fun fingerprint(secret: PortableSecret): String =
        MessageDigest.getInstance("SHA-256").digest("${secret.at}\u0000${secret.value.orEmpty()}\u0000${secret.value == null}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun newSeal(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(SEAL_BYTES).also { SecureRandom().nextBytes(it) })

    private fun boxOf(seal: String): AesGcmBox {
        val key = Base64.getUrlDecoder().decode(seal)
        require(key.size == SEAL_BYTES) { "Not a seal" }
        return AesGcmBox { SecretKeySpec(key, "AES") }
    }

    private suspend fun readSecrets(file: RemoteFile): Read<PortableSecret> {
        val json = parse(remote.read(file)) ?: return Read.Damaged
        if (formatOf(json) > SecretsFile.FORMAT) return Read.Newer
        val seal = file.seal ?: return Read.Damaged
        return try {
            val sealed = SyncJson.decodeFromJsonElement(SecretsFile.serializer(), json).sealed
            val body = parse(boxOf(seal).open(Base64.getDecoder().decode(sealed))) ?: return Read.Damaged
            val known = SyncJson.decodeFromJsonElement(SecretsBody.serializer(), body)
            val shape = SecretsBody.serializer().descriptor
            // A date in the future (a device whose clock was wrong) would win over everything the person says from now on. It is
            // not believed at all: such a key yields to any key whose date is known.
            val at = known.cloudKeyAt.takeIf { it in 0L..clock() + ONE_DAY_MS } ?: 0L
            // Only the absence of a key is a removal. A key that cannot be one (empty, far too long, with a character no key
            // has) is not the person's wish to have none: the file is not believed, and no device loses its key over it.
            val key = known.cloudKey
            if (key != null && (key.isEmpty() || key.length > MAX_SECRET_LENGTH || !key.all { it in '!'..'~' })) return Read.Damaged
            Read.Ok(PortableSecret(key, at), JsonObject(body.filterKeys { shape.getElementIndex(it) == CompositeDecoder.UNKNOWN_NAME }))
        } catch (_: Exception) {
            // Altered, cut short, or sealed with something else than its mark.
            Read.Damaged
        }
    }

    private fun secretsBytes(secret: PortableSecret, seal: String, extra: JsonObject?): ByteArray {
        val known = SyncJson.encodeToJsonElement(SecretsBody.serializer(), SecretsBody(cloudKey = secret.value, cloudKeyAt = secret.at, device = deviceName)).jsonObject
        val sealed = boxOf(seal).seal(JsonObject(extra.orEmpty() + known).toString().toByteArray(Charsets.UTF_8))
        return SyncJson.encodeToString(SecretsFile.serializer(), SecretsFile(sealed = Base64.getEncoder().encodeToString(sealed))).toByteArray(Charsets.UTF_8)
    }

    // ---- Documents: the small state files -------------------------------------------------------------------------------------

    private suspend fun document(
        id: String,
        folder: String,
        /** The state of the document as the library says it, or null when the library does not have it. */
        stored: DocumentState?,
        file: RemoteFile?,
        book: RemoteFile?,
        /** The small archives the folder keeps beside the book: what an AI wrote for it, what the person did with it. */
        archives: List<RemoteFile>,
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
        // What is remembered of the document's small archives stays as it was: this is about the state file only.
        fun marked(md5: String?, base: DocumentState, extra: JsonObject?): Ledger =
            start.copy(documents = start.documents + (id to (mark ?: DocumentMark()).copy(stateMd5 = md5, base = base, extra = extra?.takeIf { it.isNotEmpty() }))).also(ledgers::save)

        fun forgotten(): Ledger = if (mark == null) start else start.copy(documents = start.documents - id).also(ledgers::save)

        if (here == null) {
            if (mark != null) {
                // The person deleted it on this device since the last pass: the other devices are told, and the book goes to the bin.
                if (file != null && !file.deleted) remote.update(file, stateBytes(DocumentState(deleted = true), mark.extra), deleted = true)
                if (book != null) remote.trash(book)
                for (archive in archives) remote.trash(archive)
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

    // ---- Documents: what an AI wrote for them, what the person did with them ------------------------------------------------------

    /**
     * What an AI wrote for each document and the person paid for is kept the same on every device: one small archive per
     * document in the folder, which each device completes with what it has and takes what it lacks from. A book's own archive
     * is written once and holds the work as it was that day; this one follows it afterwards. What the person did with each
     * document (see [Shelf]) is kept the same on every device in the very same way, in an archive of its own.
     *
     * Nothing is ever sent before the folder's archive has been read and merged into this device (see [DocumentWork.merge]): what
     * goes up always holds everything that was there, so a device can only add to the folder. Two devices that write at the same
     * moment overwrite one another, as for every file of the folder; neither has lost anything, and the next pass of the one
     * whose archive was replaced puts its part back.
     */
    private suspend fun shelf(
        shelf: Shelf,
        folder: String,
        /** The archive every device uses for each document. */
        files: Map<String, RemoteFile>,
        /** Every archive of the folder, the ones nobody uses included. */
        all: List<RemoteFile>,
        states: Map<String, RemoteFile>,
        start: Ledger,
        present: Map<String, DocumentState>,
        wifiOnly: Boolean,
        tally: Tally,
        onProgress: (SyncProgress) -> Unit,
    ): Ledger {
        val works = shelf.parts
        if (works.isEmpty()) return start
        var ledger = start
        onProgress(SyncProgress(shelf.step))
        for (id in present.keys.sorted()) {
            // A document the folder and this device have not agreed on yet waits for the pass that settles it.
            val mark = ledger.documents[id] ?: continue
            val directory = File(workDirectory, "${shelf.kind.tag}-$id")
            try {
                currentCoroutineContext().ensureActive()
                val noted =
                    exchange(
                        shelf.kind, works, id, files[id], Noted(shelf.md5(mark), shelf.stamp(mark), shelf.repeats(mark)), directory, folder,
                        { archiveName(present[id]?.title.orEmpty(), id, shelf.ending) }, wifiOnly, tally, shelf.sent, shelf.received,
                    ) ?: continue
                ledger = ledger.copy(documents = ledger.documents + (id to shelf.marked(ledger.documents[id] ?: mark, noted.md5, noted.stamp, noted.repeats)))
                ledgers.save(ledger)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                if (e.failure != RemoteFailure.NOT_FOUND && e.failure != RemoteFailure.FAILED) throw e
                tally.failed++
            } catch (e: IOException) {
                // A phone that is full stops everything; anything else is this one document's trouble, and the others still go.
                // Nothing was sent: an archive this device could not unpack and merge is never written over.
                if (e is LocalStorageException || isNoSpace(e)) throw e
                tally.failed++
            } catch (_: Exception) {
                // A part of the app that could not read or write its own work: the pass goes on, and tries again next time.
                tally.failed++
            } finally {
                directory.deleteRecursively()
            }
        }
        // The work of a document that was deleted goes to the bin with it (a version of the app from before this one deletes
        // the book and leaves this file behind). So does a second archive of a document, made when two devices sent their first
        // one at the same moment: every device uses the older, and what the other held is still on the device that wrote it,
        // which puts it into the older one at its next pass.
        for (file in all) {
            val id = file.document ?: continue
            val gone = id !in present && states[id]?.deleted == true
            val second = files[id]?.let { it.id != file.id } ?: false
            if (gone || second) remote.trash(file)
        }
        return ledger
    }

    // ---- What the app keeps for the person as a whole -------------------------------------------------------------------------

    /**
     * The logs the app keeps for the person as a whole and not for one document (see [LibraryWork]): each part of one is a
     * small archive of its own in the folder, brought up to date as the small archives of a document are. A part another
     * device wrote and this one has nothing for is taken like any other.
     */
    private suspend fun journals(folder: String, listing: List<RemoteFile>, start: Ledger, wifiOnly: Boolean, tally: Tally): Ledger {
        if (journals.isEmpty()) return start
        var ledger = start
        // A file that names its part in a way no part is ever named is not one of the app's.
        val all = listing.filter { it.kind == RemoteKind.JOURNAL && it.document != null && JOURNAL_KEY.matches(it.document) }
        val files = all.groupBy { it.document!! }.mapValues { it.value.oldest() }
        for (work in journals) {
            if (!WORK_NAME.matches(work.name)) continue
            val prefix = work.name + "."
            val known = files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
            // A log this device cannot read (its own file is damaged) is left for another day: the library still synchronises.
            val held =
                try {
                    work.parts().filter { JOURNAL_PART.matches(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    continue
                }
            for (part in (held + known).distinct().sorted()) {
                val key = prefix + part
                val directory = File(workDirectory, "journal-$key")
                try {
                    currentCoroutineContext().ensureActive()
                    val mark = ledger.journals[key] ?: JournalMark()
                    val noted =
                        exchange(
                            RemoteKind.JOURNAL, listOf(work), part, files[key], Noted(mark.md5, mark.stamp, mark.repeats), directory, folder,
                            { "${work.name.replaceFirstChar { it.uppercase() }} $part.journal.zip" }, wifiOnly, tally, { it.gameSent++ }, { it.gameReceived++ },
                            label = key,
                        ) ?: continue
                    ledger = ledger.copy(journals = ledger.journals + (key to JournalMark(noted.md5, noted.stamp, noted.repeats)))
                    ledgers.save(ledger)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RemoteException) {
                    if (e.failure != RemoteFailure.NOT_FOUND && e.failure != RemoteFailure.FAILED) throw e
                } catch (e: IOException) {
                    if (e is LocalStorageException || isNoSpace(e)) throw e
                    // Not counted with the books that failed: the screen would speak of a book. It is tried again next time.
                } catch (_: Exception) {
                    // The same.
                } finally {
                    directory.deleteRecursively()
                }
            }
        }
        // A second archive of a part, made when two devices sent their first one at the same moment: every device uses the older.
        for (file in all) if (files[file.document]?.id != file.id) remote.trash(file)
        return ledger
    }

    /** What this device remembers of one small archive: the file as it was, what this device held, and how often it sent it again. */
    private data class Noted(val md5: String?, val stamp: String?, val repeats: Int)

    /**
     * One small archive, brought up to date on both sides: the folder's is taken and merged first, then this device's is sent
     * if it holds more. Returns what to remember of it, or null when there is nothing to note (it waits for an unmetered
     * network, neither side keeps anything, or nothing changed on either).
     */
    private suspend fun exchange(
        kind: RemoteKind,
        works: List<DocumentWork>,
        /** The document, or the part of a log, the archive is about: what the works are asked for. */
        id: String,
        file: RemoteFile?,
        noted: Noted,
        directory: File,
        folder: String,
        name: () -> String,
        wifiOnly: Boolean,
        tally: Tally,
        sent: (Tally) -> Unit,
        received: (Tally) -> Unit,
        /** What the archive is marked with in the folder, and what its manifest says: the document, or the log and its part. */
        label: String = id,
    ): Noted? {
        val stamp = stampOf(works, id)
        if (file == null && stamp.isEmpty()) return null
        // An archive of a newer version, met at an earlier pass and unchanged since: it is not fetched again, and the
        // screen still says that another device is ahead.
        if (file != null && file.md5 != null && file.md5 == noted.md5 && noted.stamp == NEWER_STAMP) {
            tally.newer = true
            return null
        }
        // The same file as at the last pass, and the same work here: nothing is new on either side.
        if (file != null && file.md5 != null && file.md5 == noted.md5 && stamp == noted.stamp.orEmpty()) return null

        var ahead = true
        var took = false
        var theirs: File? = null
        if (file != null) {
            if (wifiOnly && !unmetered() && (file.size ?: 0L) > LIGHT_BYTES) {
                tally.waiting++
                return null
            }
            val archive = File(directory, "in.zip")
            remote.download(file, archive)
            val unpacked = File(directory, "in")
            when (unpack(archive, unpacked, label)) {
                Unpacked.NEWER -> {
                    tally.newer = true
                    return Noted(file.md5, NEWER_STAMP, 0)
                }
                // Not an archive this app wrote: what this device has replaces it.
                Unpacked.DAMAGED -> Unit
                Unpacked.OK -> {
                    theirs = unpacked
                    ahead = false
                }
            }
            archive.delete()
        }
        if (theirs != null) {
            for (work in works) {
                val merged = work.merge(id, File(theirs, work.name))
                took = took || merged.took
                ahead = ahead || merged.ahead
            }
        }
        // Read once what was taken is in place and before anything is packed: what the person has translated by then is
        // in what is sent; what they translate afterwards changes the stamp, and the next pass sends it.
        val held = stampOf(works, id)
        var md5 = file?.md5
        // This device holds what it held when it last agreed with the folder, and took nothing: whatever it is ahead
        // with, it has sent before. Sending it again puts back what a device that wrote at the same moment replaced.
        // Sending it for ever would be two devices that each keep something the other refuses, and replace each
        // other's archive at every pass: after a few times it is not sent again until something changes here.
        val same = !took && held == noted.stamp.orEmpty()
        var repeats = if (same) noted.repeats else 0
        if (ahead && held.isNotEmpty() && repeats < MAX_REPEATS) {
            val outgoing = File(directory, "out")
            for (work in works) work.export(id, File(outgoing, work.name).apply { mkdirs() })
            // What a newer version of the app keeps there, and this one does not know, goes back as it came.
            theirs?.listFiles()?.filter { kept -> kept.isDirectory && works.none { it.name == kept.name } }?.forEach { it.copyRecursively(File(outgoing, it.name), overwrite = true) }
            // Something changed here that is not worth a file (see `DocumentWork.export`): an archive that would hold
            // nothing is not sent.
            if (outgoing.walkTopDown().any { it.isFile }) {
                val archive = File(directory, "out.zip")
                pack(outgoing, archive, label)
                if (wifiOnly && !unmetered() && archive.length() > LIGHT_BYTES) {
                    // Nothing is noted: the next pass finds the same thing to send, and sends it when the network allows.
                    if (took) received(tally)
                    tally.waiting++
                    return null
                }
                md5 = remote.upload(folder, name(), label, archive, kind, replace = file).md5
                sent(tally)
                if (same) repeats++
            }
        }
        if (took) received(tally)
        return Noted(md5, held, repeats)
    }

    /** The stamps of every part that keeps something for the document; empty when none does. */
    private suspend fun stampOf(works: List<DocumentWork>, id: String): String =
        works.map { it.name to it.stamp(id) }.filter { it.second.isNotEmpty() }.joinToString(";") { "${it.first}=${it.second}" }

    private enum class Unpacked { OK, NEWER, DAMAGED }

    /** Writes the archive: its manifest first, then `<name of the work>/<file>` for everything under [directory]. */
    private fun pack(directory: File, target: File, id: String) {
        ZipOutputStream(target.outputStream().buffered(BUFFER)).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(SyncJson.encodeToString(WorkManifest.serializer(), WorkManifest(document = id, device = deviceName, at = clock())).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for (file in directory.walkTopDown().filter { it.isFile }.sortedBy { it.path }) {
                zip.putNextEntry(ZipEntry(file.relativeTo(directory).invariantSeparatorsPath))
                file.inputStream().use { copy(it, zip, Long.MAX_VALUE) }
                zip.closeEntry()
            }
        }
    }

    /**
     * Unpacks the archive of document [id] into [target]. Only names this app could have written are written, whatever the
     * archive claims, and an archive that unpacks to many times its size, or to a crowd of files, is not one of the app's.
     */
    private fun unpack(archive: File, target: File, id: String): Unpacked {
        var manifest = false
        var room = archive.length() * MAX_GROWTH + SLACK_BYTES
        var entries = 0
        // Opened apart: a file this device cannot read back is this device's trouble, not an archive that is not one.
        val input = archive.inputStream()
        try {
            ZipInputStream(input.buffered(BUFFER)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    if (++entries > MAX_ENTRIES) return Unpacked.DAMAGED
                    if (entry.name == MANIFEST) {
                        val bytes = java.io.ByteArrayOutputStream()
                        copy(zip, bytes, MAX_MANIFEST_BYTES)
                        val json = parse(bytes.toByteArray()) ?: return Unpacked.DAMAGED
                        if (formatOf(json) > WorkManifest.FORMAT) return Unpacked.NEWER
                        if (SyncJson.decodeFromJsonElement(WorkManifest.serializer(), json).document != id) return Unpacked.DAMAGED
                        manifest = true
                        continue
                    }
                    // The manifest comes first in every archive this app writes: files met before it cannot be trusted.
                    if (!manifest) return Unpacked.DAMAGED
                    val parts = entry.name.split('/')
                    if (parts.size !in 2..MAX_DEPTH || !WORK_NAME.matches(parts[0]) || parts.drop(1).any { !WORK_PART.matches(it) || it == "." || it == ".." }) continue
                    val file = File(target, parts.joinToString(File.separator))
                    val out =
                        try {
                            file.parentFile?.mkdirs()
                            file.outputStream()
                        } catch (e: IOException) {
                            throw LocalFailure(e)
                        }
                    room -= out.use { copy(zip, it, room) }
                }
            }
        } catch (_: NotOurs) {
            return Unpacked.DAMAGED
        } catch (_: java.util.zip.ZipException) {
            return Unpacked.DAMAGED
        } catch (_: java.io.EOFException) {
            // Cut short. The bytes are those the folder holds (their size and fingerprint were checked when they arrived).
            return Unpacked.DAMAGED
        } catch (_: IllegalArgumentException) {
            return Unpacked.DAMAGED
        } catch (_: kotlinx.serialization.SerializationException) {
            return Unpacked.DAMAGED
        }
        return if (manifest) Unpacked.OK else Unpacked.DAMAGED
    }

    /**
     * What an archive holds is not something this app wrote (far too big). Told apart from what this device could not do: an
     * archive that is not one may be replaced by what this device has, and an archive this device merely failed to unpack must
     * never be, or what another device paid for would be written over without having been taken first.
     */
    private class NotOurs : IOException("The archive is not one this app wrote")

    /** This device could not write what it was unpacking. */
    private class LocalFailure(cause: IOException) : IOException(cause.message, cause)

    /** Copies everything, and returns how many bytes that was. More than [limit] is not something the app wrote. */
    private fun copy(from: InputStream, to: OutputStream, limit: Long): Long {
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val n = from.read(buffer)
            if (n < 0) return total
            total += n
            if (total > limit) throw NotOurs()
            try {
                to.write(buffer, 0, n)
            } catch (e: IOException) {
                throw LocalFailure(e)
            }
        }
    }

    /** A name the person can recognise in Drive. What says which book it is, for the app, is a mark on the file, not its name. */
    private fun bookName(title: String, id: String): String = "${readable(title)} (${id.take(8)}).lectio.zip"

    private fun archiveName(title: String, id: String, ending: String): String = "${readable(title)} (${id.take(8)}).$ending.zip"

    private fun readable(title: String): String =
        title.map { if (it.isLetterOrDigit() || it in " -_.,'’()") it else ' ' }.joinToString("").replace(Regex("\\s+"), " ").trim().take(80).ifEmpty { "Document" }

    /** The file of this kind both devices use when two of them created one at the same moment: the older, then the smaller id. */
    private fun List<RemoteFile>.canonical(kind: RemoteKind): RemoteFile? = filter { it.kind == kind }.takeIf { it.isNotEmpty() }?.oldest()

    private fun List<RemoteFile>.oldest(): RemoteFile = minWith(compareBy<RemoteFile> { it.createdTime.orEmpty() }.thenBy { it.id })

    private companion object {
        const val SETTINGS_NAME = "reglages.json"
        const val SECRETS_NAME = "cles.json"
        const val MANIFEST = "work.json"

        /**
         * Noted in place of a stamp for an archive this version could not read. It names the format this version does read: a
         * later version of the app, on this same device, reads another one, does not find its own note, and looks again.
         */
        const val NEWER_STAMP = "?newer-than-${WorkManifest.FORMAT}"

        /** How many times in a row a device sends an archive again without anything having changed on it. */
        const val MAX_REPEATS = 3

        /** A 256-bit key. */
        const val SEAL_BYTES = 32
        const val MAX_SECRET_LENGTH = 512
        const val ONE_DAY_MS = 24L * 60 * 60 * 1000

        /**
         * Under this size, what an AI wrote goes over any network, like the reading positions: it is text, and the price of not
         * sending it is paying for it again. Above it (a very large book, translated nearly whole), it follows the rule of the books.
         */
        const val LIGHT_BYTES = 2L * 1024 * 1024
        const val BUFFER = 64 * 1024
        const val MAX_MANIFEST_BYTES = 64L * 1024
        const val MAX_GROWTH = 50L
        const val SLACK_BYTES = 16L * 1024 * 1024
        const val MAX_ENTRIES = 20_000
        const val MAX_DEPTH = 6
        val WORK_NAME = Regex("[a-z]{1,24}")

        /** How a part of a log is named, and how its archive is marked in the folder: the name of the log, a dot, the part. */
        val JOURNAL_PART = Regex("[a-z0-9-]{1,20}")
        val JOURNAL_KEY = Regex("[a-z]{1,24}\\.[a-z0-9-]{1,20}")
        val WORK_PART = Regex("[A-Za-z0-9._-]{1,80}")

        /** What a device that changed nothing has: the base of a first merge. */
        val DefaultBody: JsonObject =
            SettingsFile.bodyOf(SyncJson.encodeToJsonElement(AppSettings.serializer(), AppSettings()).jsonObject, JsonObject(emptyMap()))
    }
}
