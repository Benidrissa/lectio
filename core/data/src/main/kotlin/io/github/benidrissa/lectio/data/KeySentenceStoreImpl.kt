package io.github.benidrissa.lectio.data

import io.github.benidrissa.lectio.model.DocumentKeySentences
import io.github.benidrissa.lectio.model.KeyPick
import io.github.benidrissa.lectio.model.KeySentenceStore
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

private const val MAX_SENTENCES = 2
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
    )
}
