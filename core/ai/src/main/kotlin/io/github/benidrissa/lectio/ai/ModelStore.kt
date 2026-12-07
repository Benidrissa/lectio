package io.github.benidrissa.lectio.ai

import android.os.StatFs
import io.github.benidrissa.lectio.model.AiModelInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream

/** What is recorded about the installed model. */
@Serializable
internal data class InstalledMeta(val id: String, val name: String, val bytes: Long)

/** What is recorded about a download in progress, so that it can resume after the app was closed. */
@Serializable
internal data class PartMeta(val id: String, val url: String, val etag: String?, val total: Long)

internal sealed interface CommitResult {
    data class Done(val meta: InstalledMeta) : CommitResult

    /** The file does not start the way a LiteRT-LM model does. */
    data object NotAModel : CommitResult

    /** The file is not as long as announced. */
    data object WrongSize : CommitResult

    data object Failed : CommitResult
}

/**
 * The one model kept on the phone, in [directory] (which belongs in `noBackupFilesDir`: 2 GB of model must not go to a backup).
 * A new model is written beside the old one as `model.litertlm.part` and only takes its place when it is whole, so a failed or
 * cancelled transfer leaves things as they were.
 */
internal class ModelStore(
    val directory: File,
    private val freeBytes: (File) -> Long = { StatFs(it.path).availableBytes },
) {
    /** LiteRT-LM goes by the name's ending as well as by what is inside. */
    val modelFile: File get() = File(directory, MODEL_FILE)
    val partFile: File get() = File(directory, "$MODEL_FILE$PART_SUFFIX")

    /** Where the engine keeps what it works out once and reuses. It is useless for another model. */
    val cacheDirectory: File get() = File(directory, CACHE_DIRECTORY)

    private val metaFile: File get() = File(directory, META_FILE)
    private val partMetaFile: File get() = File(directory, PART_META_FILE)

    fun installed(): InstalledMeta? {
        val model = modelFile
        if (!model.isFile) return null
        val recorded = readJson(metaFile, InstalledMeta.serializer())
        // A model whose record is missing or stale (a crash between the two steps of installing) is still a model.
        return recorded?.takeIf { it.bytes == model.length() } ?: InstalledMeta(ModelCatalog.IMPORTED_ID, MODEL_FILE, model.length())
    }

    /** The unfinished download and how far it got, or null when there is none. */
    fun partial(): Pair<PartMeta, Long>? {
        val meta = readJson(partMetaFile, PartMeta.serializer()) ?: return null
        val part = partFile
        return if (part.isFile) meta to part.length() else null
    }

    /** Drops a download left unfinished for longer than [maxAgeMillis]: nobody is coming back for it, and it holds gigabytes. */
    fun discardStalePartial(maxAgeMillis: Long) {
        val meta = partMetaFile
        if (meta.isFile && System.currentTimeMillis() - meta.lastModified() > maxAgeMillis) discardPartial()
    }

    fun writePartial(meta: PartMeta) {
        directory.mkdirs()
        partMetaFile.writeText(Json.encodeToString(PartMeta.serializer(), meta))
    }

    fun discardPartial() {
        partFile.delete()
        partMetaFile.delete()
    }

    fun freeSpace(): Long = freeBytes(directory.also { it.mkdirs() })

    /** True when [bytes] more can be written and some room is left for the engine's cache. */
    fun hasRoomFor(bytes: Long): Boolean = freeSpace() >= bytes + SPARE_BYTES

    /** Bytes to find free for [bytes] more, spare included, for the message that says how much is missing. */
    fun neededFor(bytes: Long): Long = bytes + SPARE_BYTES

    /**
     * Makes the finished part file the model, under [meta]. The file must start with LiteRT-LM's magic bytes and be exactly
     * `meta.bytes` long (when that is known: a negative size means the source did not say, and the copied length is recorded).
     */
    fun commit(meta: InstalledMeta): CommitResult {
        val part = partFile
        return try {
            val length = part.length()
            if (!part.isFile || length <= MAGIC.size) return CommitResult.NotAModel
            if (meta.bytes >= 0 && length != meta.bytes) return CommitResult.WrongSize
            val header = ByteArray(MAGIC.size)
            part.inputStream().use { if (readFully(it, header) < header.size) return CommitResult.NotAModel }
            if (!header.contentEquals(MAGIC)) return CommitResult.NotAModel

            val recorded = meta.copy(bytes = length)
            cacheDirectory.deleteRecursively()
            metaFile.delete()
            modelFile.delete()
            if (!part.renameTo(modelFile)) throw IOException("The finished file could not take the model's place")
            partMetaFile.delete()
            metaFile.writeText(Json.encodeToString(InstalledMeta.serializer(), recorded))
            CommitResult.Done(recorded)
        } catch (_: IOException) {
            CommitResult.Failed
        } catch (_: SecurityException) {
            CommitResult.Failed
        }
    }

    /** Removes the model, anything half downloaded, and everything the engine worked out from it. */
    fun delete(): Boolean {
        val removed = (!modelFile.exists() || modelFile.delete())
        metaFile.delete()
        discardPartial()
        cacheDirectory.deleteRecursively()
        return removed
    }

    fun info(meta: InstalledMeta, catalog: List<CatalogEntry>, texts: AiTexts): AiModelInfo {
        catalog.firstOrNull { it.info.id == meta.id }?.let { return it.info }
        return AiModelInfo(
            id = ModelCatalog.IMPORTED_ID,
            name = meta.name,
            sizeBytes = meta.bytes,
            license = texts.get(R.string.ai_model_imported_license),
            note = texts.get(R.string.ai_model_imported_note),
            minRamGb = 0,
        )
    }

    private fun <T> readJson(file: File, serializer: kotlinx.serialization.KSerializer<T>): T? =
        try {
            if (file.isFile) Json.decodeFromString(serializer, file.readText()) else null
        } catch (_: IOException) {
            null
        } catch (_: kotlinx.serialization.SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    companion object {
        /** Every LiteRT-LM model file starts with these bytes. */
        internal val MAGIC: ByteArray = "LITERTLM".toByteArray(Charsets.US_ASCII)
        private const val MODEL_FILE = "model.litertlm"
        private const val META_FILE = "model.json"
        private const val PART_META_FILE = "model.part.json"
        private const val CACHE_DIRECTORY = "cache"
        private const val PART_SUFFIX = ".part"

        /** Room to leave free once the model is in, for the engine's cache and for the rest of the phone. */
        internal const val SPARE_BYTES = 300L shl 20

        internal fun readFully(input: InputStream, into: ByteArray): Int {
            var total = 0
            while (total < into.size) {
                val read = input.read(into, total, into.size - total)
                if (read < 0) break
                total += read
            }
            return total
        }
    }
}
