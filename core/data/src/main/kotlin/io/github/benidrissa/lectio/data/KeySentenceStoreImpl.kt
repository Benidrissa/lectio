package io.github.benidrissa.lectio.data

import io.github.benidrissa.lectio.model.DocumentKeySentences
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.KeyPick
import io.github.benidrissa.lectio.model.KeySentenceStore
import io.github.benidrissa.lectio.model.WorkMerge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * The sentences an AI chose for the skim mode, one small file in each document's directory (`key-sentences.json`): deleting the
 * document deletes it, and a backup carries it, so that what the person paid for follows them to a new phone.
 *
 * The file is written whole each time (a textbook read from end to end holds a few thousand short entries), to a temporary file
 * first and then renamed: a crash leaves the old file or the new one. A file that cannot be read is the empty value, and what it
 * holds is checked before it is believed (see [sensible]): it may come from a backup.
 */
internal class KeySentenceStoreImpl(
    private val files: DocumentFiles,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : KeySentenceStore {
    // One lock for every document: a write is a few milliseconds, and two readers of two documents at once do not happen.
    private val mutex = Mutex()

    override suspend fun read(documentId: String): DocumentKeySentences = mutex.withLock { withContext(io) { load(documentId) } }

    override suspend fun update(documentId: String, change: (DocumentKeySentences) -> DocumentKeySentences): DocumentKeySentences =
        mutex.withLock {
            withContext(io) {
                val next = change(load(documentId)).sensible()
                save(documentId, next)
                next
            }
        }

    /**
     * The sentences as the synchronisation carries them from device to device (see [DocumentWork]). A paragraph chosen on one
     * device only is taken by the other. A paragraph chosen on both keeps one of the two choices, the same on both devices: an
     * answer rather than none, and otherwise whichever both work out alike. What was spent is the larger of the two figures.
     * Choices from before the person last erased them are dropped, wherever they are kept.
     */
    val work: DocumentWork =
        object : DocumentWork {
            override val name: String = "keysentences"

            override suspend fun stamp(documentId: String): String =
                withContext(io) { files.keySentencesFile(documentId).takeIf { it.isFile }?.let { "${it.length()}:${it.lastModified()}" }.orEmpty() }

            override suspend fun export(documentId: String, directory: File) {
                val kept = read(documentId)
                if (kept != DocumentKeySentences()) withContext(io) { File(directory, DocumentFiles.KEY_SENTENCES).writeText(LectioJson.encodeToString(DocumentKeySentences.serializer(), kept)) }
            }

            override suspend fun merge(documentId: String, directory: File): WorkMerge =
                mutex.withLock {
                    withContext(io) {
                        val theirs = foreign(File(directory, DocumentFiles.KEY_SENTENCES))
                        val mine = load(documentId)
                        val merged = merged(mine, theirs).sensible()
                        // Nothing is written when nothing was taken: the file keeps its date, and the next synchronisation its rest.
                        if (merged != mine) save(documentId, merged)
                        WorkMerge(took = merged != mine, ahead = merged.isAheadOf(theirs))
                    }
                }
        }

    /** What another device keeps, as its file says it: the empty value when it has no file, or one that cannot be believed. */
    private fun foreign(file: File): DocumentKeySentences =
        try {
            if (file.isFile && file.length() <= MAX_BYTES) LectioJson.decodeFromString(DocumentKeySentences.serializer(), file.readText()).sensible() else DocumentKeySentences()
        } catch (_: Exception) {
            DocumentKeySentences()
        }

    private fun load(documentId: String): DocumentKeySentences {
        val file = files.keySentencesFile(documentId)
        return try {
            if (!file.isFile || file.length() > MAX_BYTES) return DocumentKeySentences()
            LectioJson.decodeFromString(DocumentKeySentences.serializer(), file.readText()).sensible()
        } catch (_: Exception) {
            DocumentKeySentences()
        }
    }

    private fun save(documentId: String, value: DocumentKeySentences) {
        val file = files.keySentencesFile(documentId)
        // A document deleted while its last answer was on its way is not brought back by that answer.
        val directory = file.parentFile?.takeIf { it.isDirectory } ?: return
        val temporary = File(directory, "${file.name}.tmp")
        try {
            temporary.writeText(LectioJson.encodeToString(DocumentKeySentences.serializer(), value))
            if (!temporary.renameTo(file)) throw IOException("Cannot put the key sentences in place")
        } catch (_: IOException) {
            // The disk refused: the choices stay on screen for this visit, and would be asked for again at the next.
        } finally {
            temporary.delete()
        }
    }

    private companion object {
        /** Far above what a real document gives: a file this large was not written by the app. */
        const val MAX_BYTES = 8L * 1024 * 1024
    }
}

/** [mine] and [theirs] as one: see [KeySentenceStoreImpl.work]. The same on both devices, whichever of them merges. */
internal fun merged(mine: DocumentKeySentences, theirs: DocumentKeySentences): DocumentKeySentences {
    val erased = maxOf(mine.erased, theirs.erased)
    // Choices kept from before the last erasing are the erased ones, on whichever device they still are.
    val here = if (mine.erased < erased) emptyMap() else mine.picks
    val there = if (theirs.erased < erased) emptyMap() else theirs.picks
    val picks = HashMap(here)
    for ((block, pick) in there) picks[block] = picks[block]?.let { kept(it, pick) } ?: pick
    val spent = maxOf(mine.spentUsd, theirs.spentUsd)
    return DocumentKeySentences(
        picks = picks.toSortedMap(),
        spentUsd = spent,
        acceptedUsd = maxOf(mine.acceptedUsd, theirs.acceptedUsd).coerceAtMost(spent),
        requests = maxOf(mine.requests, theirs.requests),
        erased = erased,
    )
}

/** Of two choices for one paragraph, the one both devices keep: an answer rather than none, then something both work out alike. */
private fun kept(a: KeyPick, b: KeyPick): KeyPick =
    when {
        a == b -> a
        a.sentences.isEmpty() != b.sentences.isEmpty() -> if (a.sentences.isEmpty()) b else a
        else -> if (LectioJson.encodeToString(KeyPick.serializer(), a) >= LectioJson.encodeToString(KeyPick.serializer(), b)) a else b
    }

/** True when this value holds something [other] lacks: a choice, a later erasing, a larger figure. */
internal fun DocumentKeySentences.isAheadOf(other: DocumentKeySentences): Boolean =
    erased > other.erased || spentUsd > other.spentUsd || acceptedUsd > other.acceptedUsd || requests > other.requests ||
        picks.any { (block, pick) -> other.picks[block] != pick }

private const val MAX_SENTENCES = 2
private const val MAX_ERASED = 1_000_000
private const val MAX_SENTENCE_INDEX = 10_000
private const val MAX_MODEL_NAME = 80

/** What makes sense in a kept value: indices that can exist, amounts that are amounts. The rest is dropped, not repaired. */
internal fun DocumentKeySentences.sensible(): DocumentKeySentences {
    val spent = spentUsd.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
    return copy(
        picks =
            picks
                .filter { (index, pick) -> index >= 0 && pick.sentences.all { it in 0..MAX_SENTENCE_INDEX } }
                .mapValues { (_, pick) -> KeyPick(pick.sentences.distinct().take(MAX_SENTENCES), pick.text, pick.model.take(MAX_MODEL_NAME)) },
        spentUsd = spent,
        acceptedUsd = (acceptedUsd.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0).coerceAtMost(spent),
        requests = requests.coerceAtLeast(0),
        erased = erased.coerceIn(0, MAX_ERASED),
    )
}
