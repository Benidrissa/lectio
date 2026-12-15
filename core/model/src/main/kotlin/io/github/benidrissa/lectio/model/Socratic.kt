package io.github.benidrissa.lectio.model

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File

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

    /**
     * The reference of the picture the reader joined to this message, or null. It is read from the first line the app wrote
     * under the message, which must be that line and nothing else: what the person typed, what the tutor said and what the
     * rest of the app's lines quote (an idea of the plan, written by the model) can never join a picture.
     */
    val picture: String?
        get() = if (speaker != SocraticSpeaker.READER) null else PICTURE_LINE.matchEntire(app.lineSequence().firstOrNull().orEmpty())?.groupValues?.get(1)

    companion object {
        /** The line the app writes first under a message that comes with the picture [reference]: it tells the tutor so, and is how the picture is found again. */
        fun pictureLine(reference: String): String = "[Application : image jointe à ce message (réf. $reference).]"

        private val PICTURE_LINE = Regex("\\[Application : image jointe à ce message \\(réf\\. ([a-z0-9]{8,32})\\)\\.]")
    }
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

/**
 * A picture the reader joined to an answer: the photo of a sheet, a drawing. The picture itself is a file kept with the
 * document; this is what is known about it, under the reference its message carries.
 */
@Serializable
data class SocraticPicture(
    /** The name the cloud service gave the deposit of the picture; blank until it is deposited, and when it has to be deposited again. */
    val fileId: String = "",
    val width: Int = 0,
    val height: Int = 0,
    /** When the picture was kept, in milliseconds: one that no message refers to is let go of once it is a day old. */
    val keptAt: Long = 0,
    /** When [fileId] was given: of two names for one picture, the later one is the one the service still holds. */
    val depositedAt: Long = 0,
)

/**
 * The pictures joined to the answers of one document, by reference. A picture lives as long as a message of a kept
 * conversation refers to it. [removed] notes the pictures that were erased, with when: an erased picture does not come back
 * from another device, and is erased there too. The conversations have the last word: a picture that a kept conversation
 * still refers to is not an erased one, whatever another device did to its own copy.
 */
@Serializable
data class DocumentPictures(
    val pictures: Map<String, SocraticPicture> = emptyMap(),
    val removed: Map<String, Long> = emptyMap(),
)

/**
 * Where the pictures joined to the reader's answers are kept, document by document, apart from the conversations: a version
 * of the app that does not know them carries them back as they came. Implemented in `:core:data`, in the document's own
 * directory: deleting the document deletes them.
 */
interface SocraticPictureStore {
    /** What is known of the pictures of the document; the empty value when there is none. */
    suspend fun read(documentId: String): DocumentPictures

    /**
     * Makes of the picture at [source] (a `content:` or `file:` address) what is kept and sent: upright, reduced, a JPEG that
     * carries nothing of where or with what it was taken. It waits in a temporary file, which the caller hands to [keep] or
     * deletes. Null when [source] is not a picture that can be read.
     */
    suspend fun prepare(source: String): File?

    /** Keeps [prepared] with the document under a new reference, which is returned; the temporary file is gone. Null when it could not be kept. */
    suspend fun keep(documentId: String, prepared: File): String?

    /** The file of the picture [reference]; it may not exist (a picture erased, or not yet come from another device). */
    fun file(documentId: String, reference: String): File

    /** Notes the name the cloud service gave the deposit of [reference]; blank forgets it. */
    suspend fun deposited(documentId: String, reference: String, fileId: String)

    /**
     * Erases the pictures [references], at once on this device and, through the synchronisation, on the person's other
     * devices: the person took them back, or started their chapter again.
     */
    suspend fun remove(documentId: String, references: Collection<String>)

    /**
     * Erases the pictures that no message of a kept conversation refers to any more, once they are a day old: a picture kept a
     * moment ago for a message that is leaving is not one of them. Nothing is erased when the conversations cannot be read.
     */
    suspend fun prune(documentId: String)

    /** Says that the picture [reference] is in use now: one that waits beside the field for another try is not let go of meanwhile. */
    suspend fun touch(documentId: String, reference: String)

    companion object {
        /** What a reference is made of: it names a file, and goes into a message as it is. */
        val REFERENCE = Regex("[a-z0-9]{8,32}")
    }
}

/** For an app built without storage, and for the screens shown on their own: no picture can be kept. */
object NoSocraticPictures : SocraticPictureStore {
    override suspend fun read(documentId: String): DocumentPictures = DocumentPictures()

    override suspend fun prepare(source: String): File? = null

    override suspend fun keep(documentId: String, prepared: File): String? = null

    override fun file(documentId: String, reference: String): File = File("/nonexistent/$reference.jpg")

    override suspend fun deposited(documentId: String, reference: String, fileId: String) = Unit

    override suspend fun remove(documentId: String, references: Collection<String>) = Unit

    override suspend fun prune(documentId: String) = Unit

    override suspend fun touch(documentId: String, reference: String) = Unit
}
