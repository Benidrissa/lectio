package io.github.benidrissa.lectio.data

import android.content.res.Resources
import androidx.room.withTransaction
import io.github.benidrissa.lectio.data.db.DocumentEntity
import io.github.benidrissa.lectio.data.db.LectioDatabase
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.NewDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException
import java.util.UUID

internal class DocumentRepositoryImpl(
    private val database: LectioDatabase,
    private val files: DocumentFiles,
    private val tracker: ReadingStateTracker,
    private val resources: Resources,
    private val clock: Clock,
    /** Completes when the start-up clean-up of orphan directories is over: an add must not start before it. */
    private val startupSweep: Job,
) : DocumentRepository {
    private val dao get() = database.documents()

    // A few documents at most: the reader, the voice and the question generator all ask for the one being read.
    private val cache = object : LinkedHashMap<String, DocumentContent>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DocumentContent>?): Boolean = size > CACHE_SIZE
    }
    private val cacheLock = Mutex()

    /** Test seam: runs once the files are written and before the row is inserted. */
    @Volatile internal var beforeInsert: (() -> Unit)? = null

    // Collecting starts by writing the reading state that is still waiting, so that a new collector never starts from stale values.
    override fun observeAll(): Flow<List<DocumentInfo>> =
        flow {
            tracker.flush()
            emitAll(dao.observeAll().map { rows -> rows.map { it.toInfo(files) } })
        }

    override fun observe(id: String): Flow<DocumentInfo?> =
        flow {
            tracker.flush()
            emitAll(dao.observe(id).map { it?.toInfo(files) })
        }

    override suspend fun get(id: String): DocumentInfo? {
        tracker.flush()
        return dao.get(id)?.toInfo(files)
    }

    override suspend fun content(id: String): DocumentContent =
        cacheLock.withLock {
            cache[id]?.let { return it }
            val loaded = withContext(Dispatchers.IO) { load(id) }
            cache[id] = loaded
            loaded
        }

    private fun load(id: String): DocumentContent {
        try {
            return decode(id)
        } catch (_: OutOfMemoryError) {
            // The other cached document may be what is in the way: let it go and try once more.
            cache.clear() // called with the cache lock held
        }
        try {
            return decode(id)
        } catch (e: OutOfMemoryError) {
            throw NoSuchElementException("Not enough memory to open document $id").apply { initCause(e) }
        }
    }

    private fun decode(id: String): DocumentContent =
        try {
            files.readContent(id)
        } catch (e: IOException) {
            throw NoSuchElementException("No content for document $id").apply { initCause(e) }
        } catch (e: SerializationException) {
            throw NoSuchElementException("Unreadable content for document $id").apply { initCause(e) }
        } catch (e: IllegalArgumentException) {
            throw NoSuchElementException("Unreadable content for document $id").apply { initCause(e) }
        }

    override fun imagePath(id: String, relative: String): String = files.imageFile(id, relative).absolutePath

    override suspend fun add(document: NewDocument): DocumentInfo =
        withContext(Dispatchers.IO) {
            startupSweep.join()
            val id = UUID.randomUUID().toString()
            val directory = files.directory(id)
            try {
                if (!directory.mkdirs()) throw IOException("Cannot create the directory of the document")
                files.writeContent(directory, document.content)
                val images = document.imagesDir?.takeIf { it.isDirectory }
                if (images != null) files.move(images, File(directory, DocumentFiles.IMAGES))
                val cover = if (images != null) document.cover?.let { files.installCover(directory, it) } else null
                val original = document.original?.takeIf { it.isFile }
                if (original != null) files.move(original, files.originalFile(id))
                val entity = newEntity(id, document, cover, hasOriginal = original != null)
                beforeInsert?.invoke()
                dao.insert(entity)
                entity.toInfo(files)
            } catch (t: Throwable) {
                // Includes cancellation: an add that does not complete leaves neither files nor a row. The row is removed too, because a
                // cancelled insert may still have been committed by the database thread.
                withContext(NonCancellable) {
                    runCatching { dao.delete(id) }
                    directory.deleteRecursively()
                }
                throw t
            }
        }

    private fun newEntity(id: String, document: NewDocument, cover: String?, hasOriginal: Boolean): DocumentEntity {
        val stats = document.stats
        return DocumentEntity(
            id = id,
            title = document.title.trim().ifEmpty { resources.getString(R.string.data_untitled_document) },
            author = document.author?.trim()?.ifEmpty { null },
            language = document.language,
            format = document.format.name,
            source = document.source.name,
            sourceLabel = document.sourceLabel,
            detectedType = document.detectedType.name,
            wordCount = stats.wordCount,
            sectionCount = stats.sectionCount,
            headingCount = stats.headingCount,
            paragraphCount = stats.paragraphCount,
            figureCount = stats.figureCount,
            headingsPer1000Words = stats.headingsPer1000Words,
            hasAbstract = stats.hasAbstract,
            hasConclusion = stats.hasConclusion,
            hasReferences = stats.hasReferences,
            dialogueShare = stats.dialogueShare,
            pageCount = document.pageCount,
            blockCount = document.content.blocks.size,
            addedAt = clock(),
            coverFile = cover,
            hasOriginal = hasOriginal,
            warnings = document.warnings.joinToString(",") { it.name },
        )
    }

    override suspend fun setPosition(id: String, block: Int) = tracker.setPosition(id, block)

    override suspend fun markSeen(id: String, blocks: Collection<Int>) = tracker.markSeen(id, blocks)

    override suspend fun seenBlocks(id: String): Set<Int> = tracker.seenBlocks(id)

    override suspend fun setDocType(id: String, type: DocType?) = dao.setTypeOverride(id, type?.name)

    override suspend fun setLanguage(id: String, language: String) = dao.setLanguage(id, language)

    override suspend fun setFinished(id: String, finished: Boolean) = dao.setFinished(id, finished, clock())

    override suspend fun rename(id: String, title: String) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        database.withTransaction {
            dao.setTitle(id, clean)
            // The review cards carry the title of their document.
            database.reviews().setDocumentTitle(id, clean)
        }
    }

    // Under the lock that a delete takes, so that a cover is never written into the directory of a document that is being removed.
    override suspend fun setCover(id: String, picture: File): Boolean =
        withContext(Dispatchers.IO) {
            cacheLock.withLock {
                if (dao.get(id) == null || !picture.isFile) return@withLock false
                val directory = files.directory(id)
                val name = files.installChosenCover(directory, picture) ?: return@withLock false
                // The file first, the row second: the row is what the screens watch, and they must find the picture it names.
                if (dao.setCover(id, name) == 0) {
                    File(directory, name).delete()
                    return@withLock false
                }
                files.dropChosenCovers(directory, keep = name)
                true
            }
        }

    override suspend fun resetCover(id: String) {
        withContext(Dispatchers.IO) {
            cacheLock.withLock {
                val directory = files.directory(id)
                if (dao.setCover(id, files.importCover(directory)) > 0) files.dropChosenCovers(directory)
            }
        }
    }

    override suspend fun delete(id: String) {
        // A delete that has started always finishes: half a document (a row without files, or files without a row) helps nobody.
        withContext(NonCancellable + Dispatchers.IO) {
            dao.delete(id)
            tracker.forget(id)
            // Under the cache lock, so that a read in progress cannot put the text of a deleted document back in the cache.
            cacheLock.withLock {
                cache.remove(id)
                files.deleteAll(id)
            }
        }
    }
}

private const val CACHE_SIZE = 2
