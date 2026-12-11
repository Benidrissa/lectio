package io.github.benidrissa.lectio.data.backup

import android.content.Context
import android.database.sqlite.SQLiteFullException
import android.net.Uri
import androidx.room.withTransaction
import io.github.benidrissa.lectio.data.BackupException
import io.github.benidrissa.lectio.data.BackupFailure
import io.github.benidrissa.lectio.data.BackupFailureException
import io.github.benidrissa.lectio.data.Clock
import io.github.benidrissa.lectio.data.DocumentFiles
import io.github.benidrissa.lectio.data.LectioJson
import io.github.benidrissa.lectio.data.R
import io.github.benidrissa.lectio.data.ReadingStateTracker
import io.github.benidrissa.lectio.data.SettingsRepositoryImpl
import io.github.benidrissa.lectio.data.db.DocumentEntity
import io.github.benidrissa.lectio.data.db.LectioDatabase
import io.github.benidrissa.lectio.data.db.SeenEntity
import io.github.benidrissa.lectio.model.BackupReport
import io.github.benidrissa.lectio.model.BackupService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Encrypted export and import of the whole library (the container is described in [BackupCrypto], the payload in [BackupRows]).
 *
 * Export streams every file through ZIP and encryption, one buffer at a time. Import unpacks into a staging directory first and
 * only merges once the whole file has been read and authenticated, so a wrong password, a truncated or a tampered file changes
 * nothing. Merging adds the documents whose id is not in the library yet, with their rows and files, and skips the others.
 */
internal class BackupServiceImpl(
    private val context: Context,
    private val database: LectioDatabase,
    private val files: DocumentFiles,
    private val settings: SettingsRepositoryImpl,
    private val tracker: ReadingStateTracker,
    private val clock: Clock,
    /** The start-up clean-up of staging directories: an import must not start before it is over. */
    private val startupSweep: Job,
    private val iterations: Int = BackupCrypto.DEFAULT_ITERATIONS,
    /**
     * One export or import at a time: both touch the same files and the same rows. The synchronisation holds the same lock while
     * it adds a book it received, so that the two never put the same document in place at the same moment.
     */
    private val lock: Mutex = Mutex(),
) : BackupService {

    override suspend fun export(targetUri: String, password: CharArray): Result<BackupReport> =
        guarded(writing = true) { exportNow(targetUri, password) }

    override suspend fun import(sourceUri: String, password: CharArray): Result<BackupReport> =
        guarded(writing = false) { importNow(sourceUri, password) }

    private suspend fun guarded(writing: Boolean, block: suspend () -> BackupReport): Result<BackupReport> =
        try {
            Result.success(withContext(Dispatchers.IO) { lock.withLock { block() } })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(toException(e, writing))
        } catch (e: OutOfMemoryError) {
            Result.failure(toException(e, writing))
        }

    // ---- Export --------------------------------------------------------------------------------------------------------------

    private suspend fun exportNow(targetUri: String, password: CharArray): BackupReport {
        if (password.isEmpty()) throw BackupFailureException(BackupFailure.EMPTY_PASSWORD)
        tracker.flush()
        val rows = snapshot()
        val job = currentCoroutineContext()[Job]

        val raw = openTarget(Uri.parse(targetUri))
        val encrypting =
            try {
                BackupCrypto.encrypt(BufferedOutputStream(raw, BUFFER), password, iterations)
            } catch (t: Throwable) {
                raw.close()
                throw t
            }
        val zip = ZipOutputStream(encrypting)
        var complete = false
        try {
            zip.setLevel(Deflater.DEFAULT_COMPRESSION)
            zip.putNextEntry(ZipEntry(BackupLayout.ROWS))
            zip.write(LectioJson.encodeToString(BackupRows.serializer(), rows).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for (document in rows.documents) writeDocumentFiles(zip, document.id, job)
            zip.close() // finishes the ZIP, writes the last encrypted chunk and closes the target
            complete = true
        } finally {
            if (!complete) {
                // A failed export must not leave a file that looks finished: no last chunk is written.
                // Neither may hide the failure that brought us here (a full disk makes closing fail too).
                runCatching { encrypting.abort() }
                runCatching { zip.close() } // only to release the compressor
            }
        }
        return BackupReport(documents = rows.documents.size, cards = rows.cards.size)
    }

    /** Opens the chosen document for writing, replacing what it held. Some providers refuse the truncating mode: then plain write. */
    private fun openTarget(uri: Uri): OutputStream {
        val resolver = context.contentResolver
        val stream =
            try {
                resolver.openOutputStream(uri, "wt")
            } catch (_: FileNotFoundException) {
                resolver.openOutputStream(uri, "w")
            } catch (_: IllegalArgumentException) {
                resolver.openOutputStream(uri, "w")
            }
        return stream ?: throw BackupFailureException(BackupFailure.CANNOT_WRITE)
    }

    /** A consistent picture of the rows. Documents whose text is missing on disk are left out, with everything attached to them. */
    private suspend fun snapshot(): BackupRows {
        val appSettings = settings.current()
        return database.withTransaction {
            val documents = database.documents().all().filter { files.contentFile(it.id).isFile }
            val ids = documents.mapTo(HashSet()) { it.id }
            BackupRows(
                createdAt = clock(),
                documents = documents,
                seen = database.documents().allSeen().filter { it.documentId in ids }.map { SeenRow(it.documentId, Base64.getEncoder().encodeToString(it.bits)) },
                sessions = database.sessions().all().filter { it.documentId in ids },
                questions = database.questions().all().filter { it.documentId in ids },
                recalls = database.recalls().all().filter { it.documentId in ids },
                cards = database.reviews().all().filter { it.documentId in ids },
                reviewLog = database.reviews().allLog().filter { it.documentId in ids },
                pronunciation = database.pronunciations().all(),
                settings = appSettings,
            )
        }
    }

    private fun writeDocumentFiles(zip: ZipOutputStream, id: String, job: Job?) {
        val directory = files.directory(id)
        for (file in directory.walkTopDown().filter { it.isFile }) {
            val relative = file.relativeTo(directory).invariantSeparatorsPath
            if (!BackupLayout.isDocumentFile(relative)) continue
            job?.ensureActive()
            val input =
                try {
                    // Null: a cover the person replaced while the backup ran. The backup goes on without the one they left.
                    DocumentFiles.openToPack(file, relative) ?: continue
                } catch (e: FileNotFoundException) {
                    throw BackupFailureException(BackupFailure.FAILED, e) // the document was deleted while the backup ran
                }
            input.use {
                // The text is already compressed on the phone, like pictures and PDFs: do not spend the phone's time on them again.
                zip.setLevel(Deflater.BEST_SPEED)
                zip.putNextEntry(ZipEntry(BackupLayout.entryName(id, relative)))
                copy(it, zip, job)
                zip.closeEntry()
            }
        }
    }

    // ---- Import --------------------------------------------------------------------------------------------------------------

    private suspend fun importNow(sourceUri: String, password: CharArray): BackupReport {
        if (password.isEmpty()) throw BackupFailureException(BackupFailure.EMPTY_PASSWORD)
        startupSweep.join()
        tracker.flush()
        val job = currentCoroutineContext()[Job]
        val input = context.contentResolver.openInputStream(Uri.parse(sourceUri)) ?: throw BackupFailureException(BackupFailure.CANNOT_READ)
        val staging = File(files.stagingRoot, UUID.randomUUID().toString())
        try {
            input.use { raw ->
                val decrypting = BackupCrypto.decrypt(raw.buffered(BUFFER), password)
                staging.mkdirs()
                val unpacked = unpack(decrypting, staging, job)
                return merge(unpacked, staging)
            }
        } finally {
            withContext(NonCancellable) { staging.deleteRecursively() }
        }
    }

    /** The rows of a backup, and the ids of its documents that the library did not have when it was read. */
    private class Unpacked(val rows: BackupRows, val wanted: Set<String>)

    /** Reads the whole payload into [staging], skipping the documents that the library already has. */
    private suspend fun unpack(decrypting: BackupCrypto.DecryptingInputStream, staging: File, job: Job?): Unpacked {
        var rows: BackupRows? = null
        var wanted: Set<String> = emptySet()
        ZipInputStream(decrypting).use { zip ->
            while (true) {
                job?.ensureActive()
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                if (entry.name == BackupLayout.ROWS) {
                    val parsed = readRows(zip)
                    val existing = database.documents().ids().toSet()
                    wanted = parsed.documents.map { it.id }.filter { DocumentFiles.isSafeId(it) && it !in existing }.toSet()
                    rows = parsed
                } else {
                    val (id, relative) = BackupLayout.parse(entry.name) ?: continue
                    // The rows come first in every file this app writes: files met before them cannot be placed.
                    if (rows == null) throw BackupFailureException(BackupFailure.CORRUPTED)
                    if (id !in wanted) continue
                    val target = File(File(staging, id), relative)
                    target.parentFile?.mkdirs()
                    target.outputStream().use { copy(zip, it, job) }
                }
            }
            // Reading to the very end is what authenticates the last chunk: a file cut short fails here.
            decrypting.drain()
        }
        return Unpacked(rows ?: throw BackupFailureException(BackupFailure.NOT_A_BACKUP), wanted)
    }

    private fun readRows(zip: ZipInputStream): BackupRows {
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        while (true) {
            val n = zip.read(buffer)
            if (n < 0) break
            bytes.write(buffer, 0, n)
            if (bytes.size() > MAX_ROWS_BYTES) throw BackupFailureException(BackupFailure.CORRUPTED)
        }
        val rows = LectioJson.decodeFromString(BackupRows.serializer(), bytes.toString(Charsets.UTF_8.name()))
        if (rows.format > BackupRows.FORMAT) throw BackupFailureException(BackupFailure.TOO_NEW)
        return rows
    }

    /** Adds the new documents and what belongs to them, all or nothing. */
    private suspend fun merge(unpacked: Unpacked, staging: File): BackupReport {
        val rows = unpacked.rows
        val existing = database.documents().ids().toSet()
        val added = rows.documents.filter { it.id in unpacked.wanted && it.id !in existing }
        // Rows for a document without its text would be a library entry that cannot be opened: the file is damaged.
        if (added.any { !File(File(staging, it.id), DocumentFiles.CONTENT).isFile }) throw BackupFailureException(BackupFailure.CORRUPTED)
        val ids = added.mapTo(HashSet()) { it.id }
        val entities = added.map { document ->
            val directory = File(staging, document.id)
            document.copy(
                coverFile = DocumentFiles.coverIn(directory, document.coverFile),
                hasOriginal = document.hasOriginal && File(directory, DocumentFiles.ORIGINAL).isFile,
                lastBlock = document.lastBlock.coerceAtLeast(0),
                progress = document.progress.coerceIn(0f, 1f),
                coverage = document.coverage.coerceIn(0f, 1f),
            )
        }

        val moved = ArrayList<String>()
        var cards = 0
        try {
            for (document in entities) {
                files.directory(document.id).deleteRecursively() // a leftover of a document that has no row
                files.move(File(staging, document.id), files.directory(document.id))
                moved += document.id
            }
            cards = database.withTransaction { insertRows(rows, entities, ids) }
        } catch (t: Throwable) {
            withContext(NonCancellable) { moved.forEach { files.directory(it).deleteRecursively() } }
            throw t
        }
        settings.applyBackup(rows.settings)
        return BackupReport(documents = entities.size, cards = cards)
    }

    /** Inserts the rows of the added documents with new ids, and links them again. Returns how many cards were added. */
    private suspend fun insertRows(rows: BackupRows, documents: List<DocumentEntity>, ids: Set<String>): Int {
        val documentDao = database.documents()
        for (document in documents) documentDao.insert(document)
        for (seen in rows.seen) {
            if (seen.documentId !in ids) continue
            val bits = try {
                Base64.getDecoder().decode(seen.bits)
            } catch (_: IllegalArgumentException) {
                continue
            }
            documentDao.putSeen(SeenEntity(seen.documentId, bits))
        }

        val sessionIds = HashMap<Long, Long>()
        for (session in rows.sessions) if (session.documentId in ids) sessionIds[session.id] = database.sessions().insert(session.copy(id = 0))

        val questionIds = HashMap<Long, Long>()
        for (question in rows.questions) if (question.documentId in ids) questionIds[question.id] = database.questions().insert(question.copy(id = 0))

        for (recall in rows.recalls) {
            if (recall.documentId !in ids) continue
            database.recalls().insert(recall.copy(id = 0, sessionId = recall.sessionId?.let { sessionIds[it] }))
        }

        // A card whose question is gone keeps working (it carries its own text); 0 never matches a question.
        val cardIds = HashMap<Long, Long>()
        for (card in rows.cards) {
            if (card.documentId in ids) cardIds[card.id] = database.reviews().insert(card.copy(id = 0, questionId = questionIds[card.questionId] ?: 0))
        }
        for (entry in rows.reviewLog) {
            if (entry.documentId in ids) database.reviews().insertLog(entry.copy(id = 0, cardId = cardIds[entry.cardId] ?: 0))
        }

        val known = database.pronunciations().all().mapTo(HashSet()) { Triple(it.written, it.spoken, it.language) }
        for (entry in rows.pronunciation) {
            if (known.add(Triple(entry.written, entry.spoken, entry.language))) database.pronunciations().save(entry.copy(id = 0))
        }
        return cardIds.size
    }

    // ---- Shared --------------------------------------------------------------------------------------------------------------

    private fun copy(from: InputStream, to: OutputStream, job: Job?) {
        val buffer = ByteArray(BUFFER)
        while (true) {
            val n = from.read(buffer)
            if (n < 0) return
            to.write(buffer, 0, n)
            job?.ensureActive()
        }
    }

    private fun toException(error: Throwable, writing: Boolean): BackupException {
        if (error is BackupException) return error
        val failure =
            when {
                error is BackupFailureException -> error.failure
                error is ZipException || error is SerializationException -> BackupFailure.CORRUPTED
                isNoSpace(error) || error is SQLiteFullException -> BackupFailure.STORAGE_FULL
                error is IOException || error is SecurityException || error is IllegalArgumentException ->
                    if (writing) BackupFailure.CANNOT_WRITE else BackupFailure.CANNOT_READ
                else -> BackupFailure.FAILED
            }
        val message = if (failure == BackupFailure.EMPTY_PASSWORD && !writing) R.string.data_backup_empty_password_import else messageFor(failure)
        return BackupException(failure, context.getString(message), error)
    }

    private fun isNoSpace(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.take(8).any { cause ->
            val text = cause.message.orEmpty()
            text.contains("ENOSPC") || text.contains("No space left", ignoreCase = true)
        }

    private fun messageFor(failure: BackupFailure): Int =
        when (failure) {
            BackupFailure.EMPTY_PASSWORD -> R.string.data_backup_empty_password
            BackupFailure.WRONG_PASSWORD -> R.string.data_backup_wrong_password
            BackupFailure.NOT_A_BACKUP -> R.string.data_backup_not_a_backup
            BackupFailure.TOO_NEW -> R.string.data_backup_too_new
            BackupFailure.TRUNCATED -> R.string.data_backup_truncated
            BackupFailure.CORRUPTED -> R.string.data_backup_corrupted
            BackupFailure.CANNOT_READ -> R.string.data_backup_cannot_read
            BackupFailure.CANNOT_WRITE -> R.string.data_backup_cannot_write
            BackupFailure.STORAGE_FULL -> R.string.data_backup_storage_full
            BackupFailure.FAILED -> R.string.data_backup_failed
        }

    private companion object {
        const val BUFFER = 64 * 1024
        const val MAX_ROWS_BYTES = 256 * 1024 * 1024
    }
}
