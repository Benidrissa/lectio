package io.github.benidrissa.lectio.data

import io.github.benidrissa.lectio.model.DocumentSocratic
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.SocraticChapter
import io.github.benidrissa.lectio.model.SocraticPages
import io.github.benidrissa.lectio.model.SocraticSpeaker
import io.github.benidrissa.lectio.model.SocraticStore
import io.github.benidrissa.lectio.model.WorkMerge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * The conversations with the Socratic tutor, one small file in each document's directory (`socratic.json`): deleting the document
 * deletes it, and a backup carries it, so that a chapter is taken up where it was left on a new phone.
 *
 * The file is written whole each time (a book worked from end to end holds a few thousand short messages), to a temporary file
 * first and then renamed: a crash leaves the old file or the new one. A file that cannot be read is the empty value, and what it
 * holds is checked before it is believed (see [sensible]): it may come from a backup or from another device.
 */
internal class SocraticStoreImpl(
    private val files: DocumentFiles,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SocraticStore {
    // One lock for every document: a write is a few milliseconds, and two conversations at once do not happen.
    private val mutex = Mutex()

    override suspend fun read(documentId: String): DocumentSocratic = mutex.withLock { withContext(io) { load(documentId) } }

    override suspend fun update(documentId: String, change: (DocumentSocratic) -> DocumentSocratic): DocumentSocratic =
        mutex.withLock {
            withContext(io) {
                val next = change(load(documentId)).sensible()
                save(documentId, next)
                next
            }
        }

    /**
     * The references of the pictures that the kept conversations of the document refer to: what tells the picture store which
     * pictures still serve. Null when the conversations cannot be read: a file that is damaged is not a document without
     * conversations, and nothing must be erased on the strength of it. What is read is the file as it is, before anything is
     * left out of it for not making sense.
     */
    suspend fun pictureReferences(documentId: String): Set<String>? =
        mutex.withLock {
            withContext(io) {
                val file = files.socraticFile(documentId)
                if (!file.isFile) return@withContext emptySet()
                try {
                    if (file.length() > MAX_BYTES) null else LectioJson.decodeFromString(DocumentSocratic.serializer(), file.readText()).chapters.values.flatMap { it.turns }.mapNotNull { it.picture }.toSet()
                } catch (_: Exception) {
                    null
                }
            }
        }

    /**
     * The conversations as the synchronisation carries them from device to device (see [DocumentWork]). A chapter worked on one
     * device only is taken by the other, with what it cost. A chapter worked on both keeps one of the two conversations, the same
     * on both devices: the one that changed last; what that chapter cost is the larger of the two figures. The pages a
     * conversation was given travel with it, by the name of their deposit: the other device names it and sends nothing again.
     */
    val work: DocumentWork =
        object : DocumentWork {
            override val name: String = "socratic"

            override suspend fun stamp(documentId: String): String =
                withContext(io) { files.socraticFile(documentId).takeIf { it.isFile }?.let { "${it.length()}:${it.lastModified()}" }.orEmpty() }

            override suspend fun export(documentId: String, directory: File) {
                val kept = read(documentId)
                if (kept != DocumentSocratic()) withContext(io) { File(directory, DocumentFiles.SOCRATIC).writeText(LectioJson.encodeToString(DocumentSocratic.serializer(), kept)) }
            }

            override suspend fun merge(documentId: String, directory: File): WorkMerge =
                mutex.withLock {
                    withContext(io) {
                        val theirs = foreign(File(directory, DocumentFiles.SOCRATIC))
                        val mine = load(documentId)
                        val merged = mergedSocratic(mine, theirs).sensible()
                        // Nothing is written when nothing was taken: the file keeps its date, and the next synchronisation its rest.
                        if (merged != mine) save(documentId, merged)
                        WorkMerge(took = merged != mine, ahead = merged.isAheadOf(theirs))
                    }
                }
        }

    /** What another device keeps, as its file says it: the empty value when it has no file, or one that cannot be believed. */
    private fun foreign(file: File): DocumentSocratic =
        try {
            if (file.isFile && file.length() <= MAX_BYTES) LectioJson.decodeFromString(DocumentSocratic.serializer(), file.readText()).sensible() else DocumentSocratic()
        } catch (_: Exception) {
            DocumentSocratic()
        }

    private fun load(documentId: String): DocumentSocratic {
        val file = files.socraticFile(documentId)
        return try {
            if (!file.isFile || file.length() > MAX_BYTES) return DocumentSocratic()
            LectioJson.decodeFromString(DocumentSocratic.serializer(), file.readText()).sensible()
        } catch (_: Exception) {
            DocumentSocratic()
        }
    }

    private fun save(documentId: String, value: DocumentSocratic) {
        val file = files.socraticFile(documentId)
        // A document deleted while the tutor was answering is not brought back by that answer.
        val directory = file.parentFile?.takeIf { it.isDirectory } ?: return
        val temporary = File(directory, "${file.name}.tmp")
        try {
            temporary.writeText(LectioJson.encodeToString(DocumentSocratic.serializer(), value))
            if (!temporary.renameTo(file)) throw IOException("Cannot put the conversations in place")
        } catch (_: IOException) {
            // The disk refused: the conversation stays on screen for this visit.
        } finally {
            temporary.delete()
        }
    }

    private companion object {
        /** Far above what a real document gives: a file this large was not written by the app. */
        const val MAX_BYTES = 16L * 1024 * 1024
    }
}

/** [mine] and [theirs] as one: see [SocraticStoreImpl.work]. The same on both devices, whichever of them merges. */
internal fun mergedSocratic(mine: DocumentSocratic, theirs: DocumentSocratic): DocumentSocratic {
    val chapters = HashMap(mine.chapters)
    for ((key, chapter) in theirs.chapters) chapters[key] = chapters[key]?.let { keptChapter(it, chapter) } ?: chapter
    return DocumentSocratic(chapters = chapters.toSortedMap())
}

/**
 * Of two conversations on one chapter, the one both devices keep: the one that changed last (a chapter started again on one
 * device is the newer one, even empty), then the longer one, then something both work out alike.
 */
private fun keptChapter(a: SocraticChapter, b: SocraticChapter): SocraticChapter {
    val kept =
        when {
            a == b -> a
            a.updatedAt != b.updatedAt -> if (a.updatedAt > b.updatedAt) a else b
            a.turns.size != b.turns.size -> if (a.turns.size > b.turns.size) a else b
            else -> if (LectioJson.encodeToString(SocraticChapter.serializer(), a) >= LectioJson.encodeToString(SocraticChapter.serializer(), b)) a else b
        }
    // A conversation carried on from the other device's already counts what that device spent: the larger figure is the whole.
    return kept.copy(spentUsd = maxOf(a.spentUsd, b.spentUsd), requests = maxOf(a.requests, b.requests))
}

/** True when this value holds something [other] lacks: a chapter, a later conversation, a larger figure. */
internal fun DocumentSocratic.isAheadOf(other: DocumentSocratic): Boolean = chapters.any { (key, chapter) -> other.chapters[key] != chapter }

private const val MAX_CHAPTERS = 5_000
private const val MAX_TURNS = 400
private const val MAX_TURN_CHARS = 20_000
private val CHAPTER_KEY = Regex("\\d{1,9}-\\d{1,9}")

/** What makes sense in a kept value: keys that name blocks, conversations that start as the app starts them, amounts that are amounts. The rest is dropped, not repaired. */
internal fun DocumentSocratic.sensible(): DocumentSocratic =
    copy(
        chapters =
            chapters
                .filter { (key, chapter) -> CHAPTER_KEY.matches(key) && chapter.isSensible() }
                .entries
                .sortedBy { it.key }
                .take(MAX_CHAPTERS)
                .associate { (key, chapter) ->
                    key to
                        chapter.copy(
                            updatedAt = chapter.updatedAt.coerceAtLeast(0),
                            spentUsd = chapter.spentUsd.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                            requests = chapter.requests.coerceAtLeast(0),
                            // A name the service could not have given never reaches a request: the pages are deposited again.
                            pages = chapter.pages?.let { if (DEPOSIT_NAME.matches(it.fileId)) it else it.copy(fileId = "") },
                        )
                },
    )

/** Pages a file can have, in their order, and no more of them than a chapter is ever given with. */
private fun SocraticPages.isSensible(): Boolean = first in 1..MAX_PAGE && last in first..MAX_PAGE && last - first < MAX_PAGES_GIVEN

private const val MAX_PAGE = 100_000
private const val MAX_PAGES_GIVEN = 200
private val DEPOSIT_NAME = Regex("[A-Za-z0-9_-]{0,128}")

private fun SocraticChapter.isSensible(): Boolean {
    if (turns.size > MAX_TURNS) return false
    // A conversation held with pages that cannot be is not one the app wrote: it is not carried on as if it had been held without them.
    if (pages?.isSensible() == false) return false
    if (turns.any { it.text.length > MAX_TURN_CHARS || it.app.length > MAX_TURN_CHARS }) return false
    // The app's line belongs under a message of the reader, and nowhere else.
    if (turns.any { it.app.isNotEmpty() && it.speaker != SocraticSpeaker.READER }) return false
    // A conversation that is kept starts with the app and never has the tutor speak first, nor twice in a row.
    if (turns.isNotEmpty() && turns.first().speaker != SocraticSpeaker.APP) return false
    for (i in 1 until turns.size) if (turns[i].speaker == SocraticSpeaker.TUTOR && turns[i - 1].speaker == SocraticSpeaker.TUTOR) return false
    // A chapter is closed by the tutor: a closed chapter ends on its words.
    return !done || turns.lastOrNull()?.speaker == SocraticSpeaker.TUTOR
}
