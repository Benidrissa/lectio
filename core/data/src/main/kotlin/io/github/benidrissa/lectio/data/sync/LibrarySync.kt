package io.github.benidrissa.lectio.data.sync

import androidx.room.withTransaction
import io.github.benidrissa.lectio.data.DocumentFiles
import io.github.benidrissa.lectio.data.DocumentRepositoryImpl
import io.github.benidrissa.lectio.data.LectioJson
import io.github.benidrissa.lectio.data.ReadingStateTracker
import io.github.benidrissa.lectio.data.SettingsRepositoryImpl
import io.github.benidrissa.lectio.data.backup.BackupLayout
import io.github.benidrissa.lectio.data.db.DocumentEntity
import io.github.benidrissa.lectio.data.db.LectioDatabase
import io.github.benidrissa.lectio.data.db.SeenEntity
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.LibraryLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.BitSet
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * What is synchronised of one document's row: what the person can change (title, language, type, finished) and where they are in
 * it (position, blocks seen). The book itself never changes once imported and travels apart, in its archive.
 *
 * It is the content of the small state file each document has in the Drive folder. Rule for later versions: a new field always
 * gets a default value, and [format] goes up only when an older version must leave the file alone.
 */
@Serializable
data class DocumentState(
    val format: Int = FORMAT,
    val title: String = "",
    val language: String = "fr",
    /** The person's correction of the detected type, or null. */
    val docTypeOverride: String? = null,
    val finishedAt: Long? = null,
    /** When the document was last opened, on whichever device: opening stamps it even when the person does not move in it. */
    val lastOpenedAt: Long? = null,
    val lastBlock: Int = 0,
    /**
     * When [lastBlock] last really changed, on the device that changed it. It is what decides between two devices that both moved,
     * and it travels with the position from device to device. The library does not keep it (it is null in what the library
     * says of a document): the synchronisation works it out from what it remembers of its last agreement with the folder. Null
     * in a file means "as [lastOpenedAt]".
     */
    val positionAt: Long? = null,
    /** The blocks that have been on screen: a bit set in Base64 (bit n is block n). Two sets merge by union. */
    val seen: String = "",
    /** The document was deleted by the person on one of their devices. */
    val deleted: Boolean = false,
) {
    companion object {
        const val FORMAT = 1

        /** The union of two sets of seen blocks, as they are written in [seen]. Unreadable text counts as an empty set. */
        fun unionOfSeen(first: String, second: String): String {
            val bits = decodeSeen(first)
            bits.or(decodeSeen(second))
            return encodeSeen(bits)
        }

        internal fun decodeSeen(text: String): BitSet =
            try {
                if (text.isEmpty()) BitSet() else BitSet.valueOf(Base64.getDecoder().decode(text))
            } catch (_: IllegalArgumentException) {
                BitSet()
            }

        internal fun encodeSeen(bits: BitSet): String = Base64.getEncoder().encodeToString(bits.toByteArray())
    }
}

/** The archive of a book is not one this app wrote, or it was cut short. Nothing was added to the library. */
class DamagedBookException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * The library as the synchronisation sees it: the state of each document, a book as one archive to send, an archive to add as a
 * book, and the settings that make sense on another device. It reads and writes this phone only; the network is the business of
 * `:core:sync`.
 */
class LibrarySync internal constructor(
    private val database: LectioDatabase,
    private val files: DocumentFiles,
    private val tracker: ReadingStateTracker,
    private val documents: DocumentRepositoryImpl,
    private val settings: SettingsRepositoryImpl,
    /** The start-up clean-up of orphan directories: a book must not be added before it is over. */
    private val startupSweep: Job,
    /**
     * Held while a book is added. The import of a backup holds the same one: both check that the library does not have the
     * document, put its files in place and insert its row, and two of them doing that for the same document at once could leave
     * a row whose files the other one removed.
     */
    private val adding: Mutex,
) {
    private val dao get() = database.documents()

    /** The state of every document of the library, by id, as it is right now (what the reader still held in memory is written first). */
    suspend fun states(): Map<String, DocumentState> {
        tracker.flush()
        return database.withTransaction {
            val seen = dao.allSeen().associate { it.documentId to it.bits }
            dao.all().associate { row -> row.id to row.toState(seen[row.id]) }
        }
    }

    /**
     * True when [id] can name a document of this library. What a folder says is never used to build a path before this was asked:
     * an id is letters, digits, dashes and underscores, and nothing that could lead out of the documents directory.
     */
    fun isDocumentId(id: String): Boolean = DocumentFiles.isSafeId(id)

    /**
     * [state] as this library holds it once it has taken it, [held] being what the library held before (null for a book that
     * arrives). A text that comes from elsewhere is cut when it is of unreasonable length (see [applyState] and [importBook]);
     * a text that was already this library's own is never touched, whatever its length. The synchronisation remembers this, not
     * what the folder said, as what this device agreed to: otherwise the cut would look like a change made here, and be sent
     * back over the full text of the device that wrote it.
     */
    fun asHeld(state: DocumentState, held: DocumentState?): DocumentState =
        state.copy(
            title = if (state.title == held?.title) state.title else state.title.take(MAX_TITLE),
            language = if (state.language == held?.language) state.language else state.language.take(MAX_CODE),
            docTypeOverride = if (held != null && state.docTypeOverride == held.docTypeOverride) state.docTypeOverride else state.docTypeOverride?.take(MAX_CODE),
        )

    /** True when the document's text is on the phone: a row whose files were lost cannot be sent. */
    fun hasFiles(id: String): Boolean = files.contentFile(id).isFile

    /**
     * Writes the archive of a document to [target]: a ZIP with `book.json` (its row) first, then `files/…`, the files of its
     * directory exactly as they are on the phone (text, pictures, cover, original PDF, stored translations and AI sentences).
     */
    suspend fun exportBook(id: String, target: File) =
        withContext(Dispatchers.IO) {
            tracker.flush()
            val row = dao.get(id) ?: throw NoSuchElementException("No document $id")
            val directory = files.directory(id)
            if (!files.contentFile(id).isFile) throw NoSuchElementException("No content for document $id")
            val job = currentCoroutineContext()[Job]
            target.parentFile?.mkdirs()
            try {
                ZipOutputStream(target.outputStream().buffered(BUFFER)).use { zip ->
                    zip.setLevel(Deflater.DEFAULT_COMPRESSION)
                    zip.putNextEntry(ZipEntry(BOOK_ENTRY))
                    zip.write(LectioJson.encodeToString(DocumentEntity.serializer(), row).toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                    // The text is already compressed on the phone, like pictures and PDFs: the phone's time is not spent on them again.
                    zip.setLevel(Deflater.BEST_SPEED)
                    var text = false
                    for (file in directory.walkTopDown().filter { it.isFile }) {
                        val relative = file.relativeTo(directory).invariantSeparatorsPath
                        if (!BackupLayout.isDocumentFile(relative)) continue
                        job?.ensureActive()
                        // Null: a cover the person replaced while the book was being packed. The one they left is not sent.
                        val input = DocumentFiles.openToPack(file, relative) ?: continue
                        input.use {
                            zip.putNextEntry(ZipEntry(FILES_PREFIX + relative))
                            copy(it, zip, job)
                            zip.closeEntry()
                        }
                        if (relative == DocumentFiles.CONTENT) text = true
                    }
                    // The document was deleted while it was being packed: an archive without its text is never sent.
                    if (!text) throw NoSuchElementException("No content for document $id")
                }
            } catch (t: Throwable) {
                target.delete()
                throw t
            }
        }

    /**
     * Adds the book of [archive] to the library under [id], in the state [state]. Returns false, and changes nothing, when the
     * library already has a document with that id. Throws [DamagedBookException] when the archive is not a whole book of that id.
     *
     * The archive is unpacked apart first and only put in place once it has been read to its end, so that an archive cut short
     * never leaves half a book.
     */
    suspend fun importBook(id: String, archive: File, state: DocumentState): Boolean =
        withContext(Dispatchers.IO) { adding.withLock { importNow(id, archive, asHeld(state, null)) } }

    private suspend fun importNow(id: String, archive: File, state: DocumentState): Boolean =
        run {
            if (!DocumentFiles.isSafeId(id)) throw DamagedBookException("Unsafe document id")
            startupSweep.join()
            if (dao.get(id) != null) return@run false
            val job = currentCoroutineContext()[Job]
            val staging = File(files.stagingRoot, UUID.randomUUID().toString())
            try {
                val row = unpack(archive, staging, id, job)
                if (!File(staging, DocumentFiles.CONTENT).isFile) throw DamagedBookException("The archive has no text")
                val seen = DocumentState.decodeSeen(state.seen).apply { if (length() > row.blockCount) clear(row.blockCount, length()) }
                val entity = row.inState(state, seen, staging)
                var placed = false
                try {
                    // Between the check above and here, the same book may have come by another way.
                    if (dao.get(id) != null) return@run false
                    files.directory(id).deleteRecursively() // a leftover of a document that has no row
                    files.move(staging, files.directory(id))
                    placed = true
                    database.withTransaction {
                        dao.insert(entity)
                        if (!seen.isEmpty) dao.putSeen(SeenEntity(id, seen.toByteArray()))
                    }
                } catch (t: Throwable) {
                    // The files only go when no row points at them: a row means somebody else's add won.
                    withContext(NonCancellable) { if (placed && runCatching { dao.get(id) }.getOrNull() == null) files.directory(id).deleteRecursively() }
                    throw t
                }
                true
            } catch (e: DamagedBookException) {
                throw e
            } catch (e: kotlinx.serialization.SerializationException) {
                throw DamagedBookException("The archive does not describe a book", e)
            } catch (e: IllegalArgumentException) {
                throw DamagedBookException("The archive does not describe a book", e)
            } catch (e: IOException) {
                // A phone that is full is the phone's problem, and stops everything. Anything else (an archive cut short, two
                // entries that cannot both exist, a name the file system refuses) is this one book's: the others must still come.
                if (isNoSpace(e)) throw e
                throw DamagedBookException("The archive cannot be unpacked", e)
            } finally {
                withContext(NonCancellable) { staging.deleteRecursively() }
            }
        }

    private fun unpack(archive: File, staging: File, id: String, job: Job?): DocumentEntity {
        var row: DocumentEntity? = null
        // What a book's files weigh is close to what its archive weighs (text, pictures and PDFs are compressed already): an
        // archive that unpacks to many times its size, or to a crowd of files, is not a book.
        var room = archive.length() * MAX_GROWTH + SLACK_BYTES
        var entries = 0
        ZipInputStream(archive.inputStream().buffered(BUFFER)).use { zip ->
            while (true) {
                job?.ensureActive()
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                if (++entries > MAX_ENTRIES) throw DamagedBookException("The archive holds too many files")
                if (entry.name == BOOK_ENTRY) {
                    val bytes = ByteArrayOutputStream()
                    copy(zip, bytes, job, limit = MAX_ROW_BYTES)
                    val parsed = LectioJson.decodeFromString(DocumentEntity.serializer(), bytes.toString(Charsets.UTF_8.name()))
                    if (parsed.id != id) throw DamagedBookException("The archive holds another book")
                    row = parsed
                    continue
                }
                if (!entry.name.startsWith(FILES_PREFIX)) continue
                val relative = entry.name.removePrefix(FILES_PREFIX)
                // Only what a document directory is made of is written, whatever the archive claims.
                if (!BackupLayout.isDocumentFile(relative)) continue
                // The row comes first in every archive this app writes: files met before it cannot be trusted.
                if (row == null) throw DamagedBookException("The archive does not start with its book")
                val target = File(staging, relative)
                target.parentFile?.mkdirs()
                room -= target.outputStream().use { copy(zip, it, job, limit = room) }
            }
        }
        return row ?: throw DamagedBookException("The archive holds no book")
    }

    /** The row of the archive as it enters this library: only what its files really hold, and the reading state of [state]. */
    private fun DocumentEntity.inState(state: DocumentState, seen: BitSet, directory: File): DocumentEntity {
        val blocks = blockCount.coerceAtLeast(0)
        val block = state.lastBlock.coerceIn(0, maxOf(blocks - 1, 0))
        return copy(
            title = state.title.trim().ifEmpty { title },
            language = state.language.ifBlank { language },
            docTypeOverride = state.docTypeOverride,
            finishedAt = state.finishedAt,
            lastOpenedAt = state.lastOpenedAt,
            lastBlock = block,
            progress = if (blocks <= 1) 0f else block.toFloat() / (blocks - 1),
            coverage = if (blocks == 0) 0f else seen.cardinality().toFloat() / blocks,
            coverFile = DocumentFiles.coverIn(directory, coverFile),
            hasOriginal = hasOriginal && File(directory, DocumentFiles.ORIGINAL).isFile,
        )
    }

    /**
     * Brings a document of this library to [state], which the synchronisation worked out from [seenHere] (the state this device
     * had when the synchronisation read it) and another device's. What the person did here since is never undone: a title, a
     * language, a type, a "finished" or a position that is no longer the one of [seenHere] was changed in the meantime and is
     * kept; the blocks seen are added to those already seen. A document that is gone is left alone.
     *
     * Which position is the right one is the business of the merge, not of this: a position that only another device moved is
     * taken even though this device opened the document later without moving in it.
     */
    suspend fun applyState(id: String, state: DocumentState, seenHere: DocumentState) {
        // What differs from what this library had comes from elsewhere, and is not trusted to be of a reasonable length.
        val wanted = asHeld(state, seenHere)
        tracker.replacing(id) {
            database.withTransaction {
                val row = dao.get(id) ?: return@withTransaction
                val blocks = row.blockCount.coerceAtLeast(0)
                val title = if (row.title == seenHere.title) wanted.title.trim().ifEmpty { row.title } else row.title
                val language = if (row.language == seenHere.language) wanted.language.ifBlank { row.language } else row.language
                val docType = if (row.docTypeOverride == seenHere.docTypeOverride) wanted.docTypeOverride else row.docTypeOverride
                val finishedAt = if (row.finishedAt == seenHere.finishedAt) wanted.finishedAt else row.finishedAt
                dao.setSynced(id, title, language, docType, finishedAt)
                // The review cards carry the title of their document.
                if (title != row.title) database.reviews().setDocumentTitle(id, title)

                // The time kept is the later of the two: the document was last opened then, on one device or the other.
                val openedAt = listOfNotNull(wanted.lastOpenedAt, row.lastOpenedAt).maxOrNull()
                if (row.lastBlock == seenHere.lastBlock && openedAt != null) {
                    val block = wanted.lastBlock.coerceIn(0, maxOf(blocks - 1, 0))
                    if (block != row.lastBlock || openedAt != row.lastOpenedAt) {
                        dao.updatePosition(id, block, if (blocks <= 1) 0f else block.toFloat() / (blocks - 1), openedAt)
                    }
                }

                val seen = dao.seenBits(id)?.let { BitSet.valueOf(it) } ?: BitSet()
                val before = seen.cardinality()
                seen.or(DocumentState.decodeSeen(wanted.seen))
                if (seen.length() > blocks) seen.clear(blocks, seen.length())
                if (seen.cardinality() != before) {
                    dao.putSeen(SeenEntity(id, seen.toByteArray()))
                    dao.updateCoverage(id, if (blocks == 0) 0f else seen.cardinality().toFloat() / blocks)
                }
            }
        }
    }

    // A title of several megabytes, written in the folder by hand or by a fault, would make the row too big for the library's
    // list to be read at all: what comes from the folder is cut to MAX_TITLE and MAX_CODE (see asHeld).

    /** Deletes a document that was deleted on another device, with everything attached to it, as the library's own delete does. */
    suspend fun delete(id: String) = documents.delete(id)

    /** The settings as they make sense on another device: what belongs to this one (its voices, its one-time notes) is left out. */
    suspend fun portableSettings(): AppSettings = settings.current().portable()

    /**
     * Takes [merged] as the settings, keeping what belongs to this device, and returns the settings as this device now holds them
     * (they may differ from [merged]: a value is kept inside the range its screen offers). Nothing is written, and null is
     * returned, when the settings are no longer [expected] (the person changed one while the synchronisation was talking to the
     * Drive): the next synchronisation starts again from what they chose.
     */
    suspend fun applyPortableSettings(expected: AppSettings, merged: AppSettings): AppSettings? = settings.applySynced(expected, merged)

    private fun DocumentEntity.toState(seenBits: ByteArray?): DocumentState {
        val seen = seenBits?.let { BitSet.valueOf(it) } ?: BitSet()
        if (seen.length() > blockCount) seen.clear(blockCount.coerceAtLeast(0), seen.length())
        return DocumentState(
            title = title,
            language = language,
            docTypeOverride = docTypeOverride,
            finishedAt = finishedAt,
            lastOpenedAt = lastOpenedAt,
            lastBlock = lastBlock,
            seen = DocumentState.encodeSeen(seen),
        )
    }

    /** Copies everything, and returns how many bytes that was. More than [limit] is not a book. */
    private fun copy(from: InputStream, to: OutputStream, job: Job?, limit: Long = Long.MAX_VALUE): Long {
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val n = from.read(buffer)
            if (n < 0) return total
            total += n
            if (total > limit) throw DamagedBookException("The archive is not a book")
            to.write(buffer, 0, n)
            job?.ensureActive()
        }
    }

    private fun isNoSpace(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.take(8).any { cause ->
            val text = cause.message.orEmpty()
            text.contains("ENOSPC") || text.contains("No space left", ignoreCase = true)
        }

    private companion object {
        const val BOOK_ENTRY = "book.json"
        const val FILES_PREFIX = "files/"
        const val BUFFER = 64 * 1024
        const val MAX_ROW_BYTES = 4L * 1024 * 1024
        const val MAX_GROWTH = 50L
        const val SLACK_BYTES = 16L * 1024 * 1024
        const val MAX_ENTRIES = 100_000
        // Far above any real title (a long one, from the metadata of a PDF, is a few hundred characters), so that no title a person
        // could have is ever cut; and far below what would make a row too big to be read.
        const val MAX_TITLE = 10_000
        const val MAX_CODE = 40
    }
}

/** What of the settings is the same on every device of the person. The rest is put back to its default, so that two devices compare equal. */
internal fun AppSettings.portable(): AppSettings =
    copy(
        onboardingDone = false,
        // The voices belong to the engines and the models of each device.
        selectedVoices = emptyMap(),
        validatedVoices = emptySet(),
        // One-time notes are shown once on each device, and one of them is an agreement given on each device.
        hintsSeen = emptySet(),
        // Text leaves a device by itself only where the person turned that on, on that device.
        keySentences = keySentences.copy(auto = false),
        // "Never send my text to the cloud for translation" is said device by device: another device must not be able to undo it.
        translation = translation.copy(phoneOnly = false),
        // Covers side by side or a list: chosen for the screen of each device.
        libraryLayout = LibraryLayout.GRID,
        // Like the sentences of the skim mode: an ISBN leaves a device by itself only where the person turned that on.
        coverLookup = false,
    )

/** [merged] with what belongs to this device taken from [local]. */
internal fun AppSettings.withDeviceOf(local: AppSettings): AppSettings =
    copy(
        onboardingDone = local.onboardingDone,
        selectedVoices = local.selectedVoices,
        validatedVoices = local.validatedVoices,
        hintsSeen = local.hintsSeen,
        keySentences = keySentences.copy(auto = local.keySentences.auto),
        translation = translation.copy(phoneOnly = local.translation.phoneOnly),
        libraryLayout = local.libraryLayout,
        coverLookup = local.coverLookup,
    )
