package io.github.benidrissa.lectio.speech.audio

import io.github.benidrissa.lectio.model.SpeechKind
import java.io.File
import java.security.MessageDigest

/**
 * The generated sentences, as WAV files under `cacheDir/audio/<documentId>/` (this exact root: `:core:data` deletes the directory of
 * a document with the document). A file is named after a hash of the voice and of the text, so that a sentence is generated once.
 *
 * Names are `<voice key>_<text key>.wav`: the voice key lets a voice's files be found when the voice is deleted, and the text key
 * covers the kind of item (a heading is padded with a longer pause than a sentence).
 *
 * The total is kept under [maxBytes], least recently used files first. [touch] marks a file as used.
 */
internal class AudioCache(val root: File, val maxBytes: Long = DEFAULT_MAX_BYTES) {
    private val lock = Any()
    private var knownTotal: Long = -1

    fun documentDir(documentId: String): File = File(root, safeName(documentId))

    fun fileFor(documentId: String, voiceId: String, kind: SpeechKind, text: String): File =
        File(documentDir(documentId), "${voiceKey(voiceId)}_${textKey(kind, text)}.wav")

    /** The cue sound does not depend on the voice: one file per document. */
    fun cueFile(documentId: String): File = File(documentDir(documentId), "cue.wav")

    /** Where a file is written before being renamed, so that a half-written file is never taken for a generated sentence. */
    fun tempFor(file: File): File = File(file.parentFile, file.name + TEMP_SUFFIX)

    /** A cached file that can really be played, or null. */
    fun valid(file: File): Boolean = file.isFile && file.length() > 44 && Wav.parse(file) != null

    fun touch(file: File) {
        file.setLastModified(System.currentTimeMillis())
    }

    /** Moves a finished temporary file into place and counts it. */
    fun commit(temp: File, target: File): Boolean {
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        val ok = temp.renameTo(target)
        if (ok) synchronized(lock) { if (knownTotal >= 0) knownTotal += target.length() }
        return ok
    }

    fun totalBytes(): Long =
        synchronized(lock) {
            if (knownTotal < 0) knownTotal = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            knownTotal
        }

    /**
     * Deletes the least recently used files until the cache fits in [maxBytes] with [reserve] bytes to spare. Files in [protect] are
     * kept. Returns the number of bytes now used, which is above the limit only when everything left is protected.
     */
    fun trim(reserve: Long = 0, protect: Set<File> = emptySet()): Long {
        val protectedPaths = protect.map { it.absolutePath }.toSet()
        val files = root.walkTopDown().filter { it.isFile }.toList()
        var total = files.sumOf { it.length() }
        val now = System.currentTimeMillis()
        // Half-written files left by a crash are garbage as soon as they are an hour old.
        for (f in files) {
            if (f.name.endsWith(TEMP_SUFFIX) && now - f.lastModified() > ONE_HOUR) {
                val size = f.length()
                if (f.delete()) total -= size
            }
        }
        // A file still being written (".tmp") is never taken for an old sentence: only the hour-old ones above are garbage.
        val candidates =
            files.filter { it.exists() && it.absolutePath !in protectedPaths && !it.name.endsWith(TEMP_SUFFIX) }.sortedBy { it.lastModified() }
        for (f in candidates) {
            if (total + reserve <= maxBytes) break
            val size = f.length()
            if (f.delete()) total -= size
        }
        root.walkBottomUp().filter { it.isDirectory && it != root && it.list().isNullOrEmpty() }.forEach { it.delete() }
        synchronized(lock) { knownTotal = total.coerceAtLeast(0) }
        return total
    }

    fun deleteDocument(documentId: String) {
        documentDir(documentId).deleteRecursively()
        synchronized(lock) { knownTotal = -1 }
    }

    /** Frees the cached sentences of one voice, in every document. Returns how many files were deleted. */
    fun deleteVoice(voiceId: String): Int {
        val prefix = voiceKey(voiceId) + "_"
        var count = 0
        root.walkTopDown().filter { it.isFile && it.name.startsWith(prefix) }.forEach { if (it.delete()) count++ }
        synchronized(lock) { knownTotal = -1 }
        return count
    }

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 400L * 1024 * 1024
        const val TEMP_SUFFIX = ".tmp"
        private const val ONE_HOUR = 60L * 60 * 1000

        /** Eight hex digits that tell the voices apart. */
        fun voiceKey(voiceId: String): String = sha256Hex(voiceId).take(8)

        fun textKey(kind: SpeechKind, text: String): String = sha256Hex(kind.name + "\u0000" + text).take(16)

        // Document ids are normally safe file names. Anything else is escaped, never allowed to climb out of the cache.
        fun safeName(documentId: String): String {
            if (documentId.isNotEmpty() && documentId != "." && documentId != ".." && documentId.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }) {
                return documentId
            }
            return "d_" + sha256Hex(documentId).take(24)
        }

        private fun sha256Hex(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
