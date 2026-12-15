package io.github.benidrissa.lectio.model

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** Who wrote a message of a conversation with the Socratic tutor. */
@Serializable
enum class SocraticSpeaker {
    /** The app, speaking to the tutor in the reader's place: the start of a chapter, the wish to end it. Never shown. */
    APP,
    READER,
    TUTOR,
}

/**
 * One message of a conversation with the Socratic tutor, kept as it was sent or received: the tutor's messages hold the plan and
 * the marks the model wrote (the screen takes them out), so that the conversation can be sent again exactly as it was held.
 */
@Serializable
data class SocraticTurn(
    val speaker: SocraticSpeaker,
    val text: String,
    /** For the reader's messages: the line the app added under it when it was sent (where the work stands). Never shown. */
    val app: String = "",
) {
    /** The message as the tutor received it. */
    val sent: String get() = if (app.isBlank()) text else "$text\n\n$app"
}

/**
 * The pages of the original PDF that the tutor is given with a chapter: [first] to [last] as the file counts them, from 1, and
 * the name the cloud service gave their deposit ([fileId], blank until they are deposited). Kept with the conversation, so that
 * another phone names the same deposit instead of sending the pages again.
 */
@Serializable
data class SocraticPages(val first: Int, val last: Int, val fileId: String = "") {
    val count: Int get() = last - first + 1
}

/** The conversation held on one chapter of a document. */
@Serializable
data class SocraticChapter(
    /** Oldest first. The first is the app's (the start of the chapter); then the tutor and the reader take turns. */
    val turns: List<SocraticTurn> = emptyList(),
    /** True once the tutor closed the chapter. */
    val done: Boolean = false,
    /** [keyTextMark] of the chapter's text when the conversation started: a conversation about another text is not believed. */
    val text: Int = 0,
    /** When the conversation last changed, in milliseconds: of two versions of one conversation, the later one is kept. */
    val updatedAt: Long = 0,
    /**
     * US dollars spent on this chapter, added up from what the service said each request used. It outlives the conversation: a
     * chapter started again keeps what the talks before it cost.
     */
    val spentUsd: Double = 0.0,
    /** Requests the service answered and billed for this chapter. */
    val requests: Int = 0,
    /**
     * The original pages the tutor reads with this chapter; null for a conversation held on the text alone. A chapter started
     * again keeps them, without its conversation: the same deposit serves the next one.
     */
    val pages: SocraticPages? = null,
)

/** Everything kept about the Socratic tutor in one document: the conversations, chapter by chapter, each with what it has cost. */
@Serializable
data class DocumentSocratic(
    /** By chapter: the key is the chapter's first and last block, as `12-48`. */
    val chapters: Map<String, SocraticChapter> = emptyMap(),
) {
    /** US dollars spent on this document with the Socratic tutor: the sum of its chapters, so that what two devices spent on two chapters adds up. */
    val spentUsd: Double get() = chapters.values.sumOf { it.spentUsd }

    /** Requests the service answered and billed for this document. */
    val requests: Int get() = chapters.values.sumOf { it.requests }
}

/**
 * Where the conversations with the Socratic tutor are kept, document by document, so that a chapter is taken up where it was
 * left, on this phone or on another. Implemented in `:core:data`, in the document's own directory: deleting the document deletes
 * them.
 */
interface SocraticStore {
    /** What is kept for the document; the empty value when there is nothing, or nothing readable. */
    suspend fun read(documentId: String): DocumentSocratic

    /** Atomic: [change] sees what is kept and its result replaces it. Returns what is now kept. */
    suspend fun update(documentId: String, change: (DocumentSocratic) -> DocumentSocratic): DocumentSocratic
}

/** The same in memory: for the tests, and for an app built without storage, where the conversations live as long as the object. */
class MemorySocraticStore : SocraticStore {
    private val mutex = Mutex()
    private val kept = HashMap<String, DocumentSocratic>()

    override suspend fun read(documentId: String): DocumentSocratic = mutex.withLock { kept[documentId] ?: DocumentSocratic() }

    override suspend fun update(documentId: String, change: (DocumentSocratic) -> DocumentSocratic): DocumentSocratic =
        mutex.withLock { change(kept[documentId] ?: DocumentSocratic()).also { kept[documentId] = it } }
}
