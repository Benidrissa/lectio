package io.github.benidrissa.lectio.importer

import io.github.benidrissa.lectio.model.DocumentParseException
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportProgress
import java.io.IOException

/** An import that cannot go on, with the error the person will see and, when it comes from a server answer, its HTTP status. */
internal class ImportFailure(
    val error: ImportError,
    val detail: String? = null,
    cause: Throwable? = null,
    val status: Int? = null,
) : Exception(detail ?: error.name, cause)

/** True when [error] or one of its causes says that the disk (or the database) is full. */
internal fun isNoSpace(error: Throwable): Boolean {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < 6) {
        val message = current.message?.lowercase().orEmpty()
        if ("no space left" in message || "enospc" in message || "disk is full" in message || current.javaClass.simpleName == "SQLiteFullException") {
            return true
        }
        current = current.cause
        depth++
    }
    return false
}

/** The last word on any throwable that escapes an import: what the person is told. Never called for a cancellation. */
internal fun Throwable.toFailed(messages: Messages): ImportProgress.Failed =
    when {
        this is ImportFailure -> ImportProgress.Failed(error, detail)
        this is DocumentParseException -> ImportProgress.Failed(error, message)
        isNoSpace(this) -> ImportProgress.Failed(ImportError.STORAGE_FULL)
        this is OutOfMemoryError -> ImportProgress.Failed(ImportError.TOO_LARGE, messages.lowMemory())
        this is java.io.FileNotFoundException || this is SecurityException -> ImportProgress.Failed(ImportError.NOT_FOUND)
        this is IOException -> ImportProgress.Failed(ImportError.UNKNOWN, messages.technical(javaClass.simpleName))
        else -> ImportProgress.Failed(ImportError.UNKNOWN, messages.technical(javaClass.simpleName))
    }
