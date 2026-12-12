package io.github.benidrissa.lectio.model

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** The two choices the person has about the sentences an AI puts forward in skim mode. */
@Serializable
data class KeySentenceSettings(
    /**
     * True: in skim mode the app asks by itself as the reading advances, for the screen and a little ahead. Off until the person
     * turns it on, and never brought by a backup: text leaves the phone by itself only where the person said so on that phone.
     */
    val auto: Boolean = false,
    /** The cloud model that chooses. */
    val model: CloudModel = CloudModel.MAIN,
)

/** What an AI chose in one paragraph, as it is kept with the document. */
@Serializable
data class KeyPick(
    /**
     * The sentences to put forward: indices in the block, the main one first. Empty when the paragraph was sent and no usable answer
     * came back: it keeps its first sentence and is not sent a second time.
     */
    val sentences: List<Int> = emptyList(),
    /** [keyTextMark] of the block's text when it was sent: a paragraph whose text is no longer that one is not believed. */
    val text: Int = 0,
    /** The model that chose, as the service names it. */
    val model: String = "",
)

/** Everything kept about the AI's sentences in one document: the choices, and what they have cost. */
@Serializable
data class DocumentKeySentences(
    /** By block index. */
    val picks: Map<Int, KeyPick> = emptyMap(),
    /** US dollars spent on this document's choices, added up from what the service said each request used. Erasing the choices keeps it. */
    val spentUsd: Double = 0.0,
    /** What was spent the last time the person said to carry on: the automatic requests pause one step above it. */
    val acceptedUsd: Double = 0.0,
    /** Requests the service answered and billed. */
    val requests: Int = 0,
    /**
     * How many times the person erased the choices of this document. It follows them to their other devices: choices kept there
     * from before the last erasing are erased too, instead of coming back from there.
     */
    val erased: Int = 0,
)

/** What tells one text from another in [KeyPick.text]. Stable from one run to the next and from one phone to another. */
fun keyTextMark(text: String): Int = text.hashCode()

/**
 * Where the AI's sentences of each document are kept, so that a page already paid for is never asked about again. Implemented in
 * `:core:data`, in the document's own directory: deleting the document deletes them.
 */
interface KeySentenceStore {
    /** What is kept for the document; the empty value when there is nothing, or nothing readable. */
    suspend fun read(documentId: String): DocumentKeySentences

    /** Atomic: [change] sees what is kept and its result replaces it. Returns what is now kept. */
    suspend fun update(documentId: String, change: (DocumentKeySentences) -> DocumentKeySentences): DocumentKeySentences
}

/** The same in memory: for the tests, and for a reader built without storage, where the choices live as long as the object. */
class MemoryKeySentenceStore : KeySentenceStore {
    private val mutex = Mutex()
    private val kept = HashMap<String, DocumentKeySentences>()

    override suspend fun read(documentId: String): DocumentKeySentences = mutex.withLock { kept[documentId] ?: DocumentKeySentences() }

    override suspend fun update(documentId: String, change: (DocumentKeySentences) -> DocumentKeySentences): DocumentKeySentences =
        mutex.withLock { change(kept[documentId] ?: DocumentKeySentences()).also { kept[documentId] = it } }
}
