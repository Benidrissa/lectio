package io.github.benidrissa.lectio.sync

import io.github.benidrissa.lectio.model.SyncAccount
import java.io.File
import java.io.IOException

/** What a file of the folder is, as the app marked it when it created it. A file without a mark is not the app's and is left alone. */
internal enum class RemoteKind(val tag: String) {
    /** The folder itself. */
    ROOT("root"),

    /** The archive of one book: written once, never changed. */
    BOOK("book"),

    /** The small state file of one document (see `DocumentState`). */
    STATE("state"),

    /** The settings and the pronunciation dictionary. */
    SETTINGS("settings"),

    /** What an AI wrote for one document and the person paid for (translations, sentences put forward): replaced when it grows. */
    WORK("work"),

    /** The person's secrets (the key of the cloud AI), sealed: the file alone cannot be read. */
    SECRETS("secrets"),

    /** What the person did with one document (answers, review cards and their calendar, sessions, recalls): replaced when it grows. */
    HISTORY("history"),

    /** One part of a log the app keeps for the person as a whole (a month of the game's answers): replaced when it grows. */
    JOURNAL("journal"),
    ;

    companion object {
        fun of(tag: String?): RemoteKind? = entries.firstOrNull { it.tag == tag }
    }
}

/** One file of the folder, as a listing describes it. */
internal data class RemoteFile(
    val id: String,
    val name: String = "",
    val kind: RemoteKind? = null,
    /** The document a book or a state file belongs to. */
    val document: String? = null,
    /** A state file that says "this document was deleted": marked on the file itself, so that a listing is enough to know. */
    val deleted: Boolean = false,
    /** MD5 of the content, as the store computes it: it changes when, and only when, the content does. */
    val md5: String? = null,
    val size: Long? = null,
    /** RFC 3339 time, which sorts as text. When two devices created the same file at once, the older one is the one both use. */
    val createdTime: String? = null,
    /**
     * For the secrets file: what opens its content. It is a private mark of the file, which only this app, authorised by the
     * person, is given: it is not in the content, not shown in Drive, and not in a copy of the file made by another tool.
     */
    val seal: String? = null,
) {
    // The seal opens the person's secrets: it never goes into a text that could be printed.
    override fun toString(): String = "RemoteFile($id, ${kind?.tag}, ${document.orEmpty()})"
}

/** Why the store could not do what it was asked. */
internal enum class RemoteFailure {
    /** The network, or the service itself, could not be reached. Worth trying again later. */
    OFFLINE,

    /** The authorisation is no longer accepted: the person must link the account again. */
    AUTH,

    /** The Drive is full. */
    QUOTA,

    /** The file is not there any more. */
    NOT_FOUND,

    /** The Drive API is not turned on for the Google client the app was given. */
    NOT_ENABLED,

    /** The service answered something else. */
    FAILED,
}

internal class RemoteException(val failure: RemoteFailure, message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * The folder in the person's Drive, reduced to what the synchronisation needs. The real one talks to Google Drive
 * ([DriveStore]); the tests use one in memory, shared by two "devices".
 *
 * Every call may throw [RemoteException].
 */
internal interface RemoteStore {
    /** Whose Drive this is. */
    suspend fun account(): SyncAccount

    /**
     * The id of the app's folder: the one it created earlier (from any device), or a new one. [known] is the folder this device
     * used last: it is still the folder when a search does not show it yet, as long as it exists and is not in the bin.
     */
    suspend fun openFolder(known: String?): String

    /** Every file of the folder that is not in the bin. */
    suspend fun list(folderId: String): List<RemoteFile>

    /** The content of a small file. */
    suspend fun read(file: RemoteFile): ByteArray

    /** Writes the content of a file to [target]. */
    suspend fun download(file: RemoteFile, target: File)

    /** Creates a small file. [seal] is kept as a private mark of the file (see [RemoteFile.seal]), never in its content. */
    suspend fun create(folderId: String, name: String, kind: RemoteKind, document: String?, bytes: ByteArray, seal: String? = null): RemoteFile

    /**
     * Replaces the content of a small file. [deleted] true marks it as the trace of a deleted document, false removes that mark,
     * and null leaves the mark as it is: a device that writes a reading position at the very moment another one deletes the
     * document must not erase the trace of the deletion, and the store has no way to say "only if nobody wrote since".
     */
    suspend fun update(file: RemoteFile, bytes: ByteArray, deleted: Boolean? = null): RemoteFile

    /**
     * Sends an archive that belongs to [document]: its book, or ([kind]) what an AI wrote for it or what the person did with it.
     * With [replace], the content of that file is replaced instead of a new file being created.
     */
    suspend fun upload(folderId: String, name: String, document: String, archive: File, kind: RemoteKind = RemoteKind.BOOK, replace: RemoteFile? = null): RemoteFile

    /** Moves a file to the Drive's bin, where the person can still take it back for a while. */
    suspend fun trash(file: RemoteFile)
}

/** True when what failed is the phone having no room left, wherever in the chain of causes that is said. */
internal fun isNoSpace(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(8).any { cause ->
        val text = cause.message.orEmpty()
        text.contains("ENOSPC") || text.contains("No space left", ignoreCase = true)
    }
