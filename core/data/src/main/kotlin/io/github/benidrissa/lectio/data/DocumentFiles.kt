package io.github.benidrissa.lectio.data

import io.github.benidrissa.lectio.model.DocumentContent
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Where a document's files live: `<root>/documents/<id>/` holding `content.json`, `images/`, `cover.<ext>` and `original.pdf`.
 * [audioRoot] is the speech module's cache, `cacheDir/audio`, with one directory per document.
 *
 * Every path is built from an id that is checked first, so that an id can never lead out of the documents directory.
 */
internal class DocumentFiles(
    val root: File,
    private val audioRoot: File,
    private val rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
) {
    val documentsRoot: File = File(root, "documents")

    /** Where an import unpacks a backup before anything is merged. Emptied at start-up. */
    val stagingRoot: File = File(root, "backup-staging")

    fun directory(id: String): File = File(documentsRoot, if (isSafeId(id)) id else INVALID)

    fun contentFile(id: String): File = File(directory(id), CONTENT)

    /** Where the translations of a document are kept. It lives inside the document's directory: deleting the document deletes them. */
    fun translationsDirectory(id: String): File = File(directory(id), TRANSLATIONS)

    fun originalFile(id: String): File = File(directory(id), ORIGINAL)

    /** Where the sentences an AI chose for the skim mode are kept: inside the document's directory, deleted with it. */
    fun keySentencesFile(id: String): File = File(directory(id), KEY_SENTENCES)

    /** A file directly inside the document's directory, such as the cover. */
    fun fileIn(id: String, name: String): File = File(directory(id), if (isSafeName(name)) name else INVALID)

    fun audioCache(id: String): File = File(audioRoot, if (isSafeId(id)) id else INVALID)

    /**
     * The picture named by a block. The parsers name pictures relative to the images directory, while the model says "relative to the
     * document's directory": both spellings work (`pic1.png`, `images/pic1.png`). No disk access, and never a path outside the document.
     */
    fun imageFile(id: String, relative: String): File {
        val dir = directory(id)
        val rel = relative.replace('\\', '/').trimStart('/')
        val target = if (rel.startsWith("$IMAGES/")) File(dir, rel) else File(File(dir, IMAGES), rel)
        val normalized = target.normalize()
        val inside = normalized.path.startsWith(dir.normalize().path + File.separator) && rel.isNotEmpty()
        return if (inside) normalized else File(File(dir, IMAGES), INVALID)
    }

    /**
     * Writes `content.json` compressed (a 50 000-block textbook is 5 to 10 MB of JSON, a tenth of that once compressed), to a
     * temporary file first and then renamed into place: a crash or a full disk never leaves a half-written `content.json`.
     */
    @OptIn(ExperimentalSerializationApi::class)
    fun writeContent(directory: File, content: DocumentContent) {
        val target = File(directory, CONTENT)
        val temporary = File(directory, "$CONTENT.tmp")
        try {
            // Fastest level: the text is still much smaller, and the import does not wait for the compressor.
            val gzip = object : GZIPOutputStream(temporary.outputStream(), STREAM_BUFFER) {
                init {
                    def.setLevel(Deflater.BEST_SPEED)
                }
            }
            gzip.buffered(STREAM_BUFFER).use { LectioJson.encodeToStream(DocumentContent.serializer(), content, it) }
            if (!rename(temporary, target)) throw IOException("Cannot put the content of the document in place")
        } finally {
            temporary.delete()
        }
    }

    /** Reads `content.json` as a stream, compressed or not (plain JSON is accepted so that nothing written by hand or earlier is lost). */
    @OptIn(ExperimentalSerializationApi::class)
    fun readContent(id: String): DocumentContent =
        openContent(contentFile(id)).use { LectioJson.decodeFromStream(DocumentContent.serializer(), it) }

    private fun openContent(file: File): InputStream {
        val raw = BufferedInputStream(file.inputStream(), STREAM_BUFFER)
        try {
            raw.mark(2)
            val first = raw.read()
            val second = raw.read()
            raw.reset()
            if (first == 0x1f && second == 0x8b) return BufferedInputStream(GZIPInputStream(raw, STREAM_BUFFER), STREAM_BUFFER)
            return raw
        } catch (t: Throwable) {
            raw.close()
            throw t
        }
    }

    /** Moves a file or a directory: a rename when both are on the same file system, else a copy followed by a delete. */
    fun move(source: File, target: File) {
        target.parentFile?.mkdirs()
        if (rename(source, target)) return
        if (source.isDirectory) {
            source.copyRecursively(target, overwrite = false) { _, error -> throw error }
            if (!source.deleteRecursively()) source.deleteOnExit()
        } else {
            source.copyTo(target, overwrite = false)
            if (!source.delete()) source.deleteOnExit()
        }
    }

    /** Copies the cover (named relative to the images directory) to `cover.<ext>`. Returns the file name, or null when there is none. */
    fun installCover(directory: File, relative: String): String? {
        val images = File(directory, IMAGES).normalize()
        val source = File(images, relative).normalize()
        if (!source.path.startsWith(images.path + File.separator) || !source.isFile) return null
        val extension = source.extension.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.take(5).ifEmpty { "jpg" }
        val name = "cover.$extension"
        try {
            source.copyTo(File(directory, name), overwrite = true)
        } catch (_: IOException) {
            return null // a missing cover is not worth losing the document
        }
        return name
    }

    /** Removes the document's files and its cached audio. */
    fun deleteAll(id: String) {
        directory(id).deleteRecursively()
        audioCache(id).deleteRecursively()
    }

    /**
     * Removes directories of documents that have no row any more (an add or a delete that the process did not survive), and the
     * leftovers of an interrupted import. Only directories named like a generated id are touched.
     */
    fun sweepOrphans(known: Set<String>) {
        documentsRoot.listFiles()?.forEach { entry ->
            if (entry.isDirectory && UUID_NAME.matches(entry.name) && entry.name !in known) entry.deleteRecursively()
        }
        stagingRoot.deleteRecursively()
    }

    companion object {
        const val CONTENT = "content.json"
        const val ORIGINAL = "original.pdf"
        const val IMAGES = "images"
        const val TRANSLATIONS = "translations"
        const val KEY_SENTENCES = "key-sentences.json"
        private const val INVALID = ".invalid"
        private const val STREAM_BUFFER = 64 * 1024
        private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,80}")
        private val UUID_NAME = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

        fun isSafeId(id: String): Boolean = SAFE_ID.matches(id)

        private fun isSafeName(name: String): Boolean = name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\\' !in name
    }
}
