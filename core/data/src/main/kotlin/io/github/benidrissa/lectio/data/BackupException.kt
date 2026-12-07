package io.github.benidrissa.lectio.data

import java.io.IOException

/** Why a backup operation failed. Each has a message in French in [BackupException.message]. */
enum class BackupFailure {
    /** No password was given. */
    EMPTY_PASSWORD,

    /** The password does not open the file. */
    WRONG_PASSWORD,

    /** The file is not a Lectio backup at all. */
    NOT_A_BACKUP,

    /** The backup was written by a newer version of the app. */
    TOO_NEW,

    /** The file ends too early: an interrupted copy or download. Nothing was imported. */
    TRUNCATED,

    /** The file was modified or damaged. Nothing was imported. */
    CORRUPTED,

    /** The source could not be opened or read (permission lost, file gone). */
    CANNOT_READ,

    /** The target could not be opened or written. */
    CANNOT_WRITE,

    /** The phone ran out of space. */
    STORAGE_FULL,

    /** Anything else. */
    FAILED,
}

/**
 * The failure inside the `Result` returned by [io.github.benidrissa.lectio.model.BackupService]. [message] is a sentence in French that
 * the screen can show as it is; [failure] tells the cases apart.
 */
class BackupException(val failure: BackupFailure, message: String, cause: Throwable? = null) : Exception(message, cause)

/** Thrown inside the backup code, and turned into a [BackupException] with its French message at the boundary. */
internal class BackupFailureException(val failure: BackupFailure, cause: Throwable? = null) : IOException(failure.name, cause)
