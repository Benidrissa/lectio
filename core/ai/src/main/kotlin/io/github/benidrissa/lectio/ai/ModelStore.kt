package io.github.benidrissa.lectio.ai

import android.os.StatFs
import io.github.benidrissa.lectio.model.AiModelInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream

/** What is recorded about an installed model. */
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
 * The models kept on the phone, in [directory] (which belongs in `noBackupFilesDir`: gigabytes of models must not go to a backup),
 * and which of them answers. Each model has a folder of its own under `models/`, named after its id, with its file, its record
 * and what the engine worked out from it; a file picked by the person lives under the id [ModelCatalog.IMPORTED_ID], one at a time.
 *
 * A model being transferred is written as `model.litertlm.part` and only takes its place when it is whole, so a failed or
 * cancelled transfer leaves things as they were. One transfer at a time.
 *
 * Until 0.4.26 there was one model, straight in [directory]: it is moved to its folder the first time the store is read.
 */
internal class ModelStore(
    val directory: File,
    private val freeBytes: (File) -> Long = { StatFs(it.path).availableBytes },
) {
    /** The file of the model that answers. LiteRT-LM goes by the name's ending as well as by what is inside. */
    val modelFile: File get() = activeId()?.let { modelFile(it) } ?: legacyModel

    val partFile: File get() = File(directory, "$MODEL_FILE$PART_SUFFIX")

    /** Where the engine keeps what it works out once from the model that answers. It is useless for another model. */
    val cacheDirectory: File get() = File(modelFile.parentFile, CACHE_DIRECTORY)

    private val modelsDirectory: File get() = File(directory, MODELS_DIRECTORY)
    private val legacyModel: File get() = File(directory, MODEL_FILE)
    private val legacyMeta: File get() = File(directory, META_FILE)
    private val activeFile: File get() = File(directory, ACTIVE_FILE)
    private val partMetaFile: File get() = File(directory, PART_META_FILE)

    // No name made of dots: such a folder would be this directory or its parent.
    private fun folder(id: String): File = File(modelsDirectory, id.replace(UNSAFE, "_").trimStart('.').ifEmpty { "_" })

    fun modelFile(id: String): File = File(folder(id), MODEL_FILE)

    /** Every model on the phone, in no particular order. */
    @Synchronized
    fun installedAll(): List<InstalledMeta> {
        adoptLegacy()
        val folders = modelsDirectory.listFiles { file -> file.isDirectory } ?: return emptyList()
        return folders.sortedBy { it.name }.mapNotNull { folder ->
            val model = File(folder, MODEL_FILE)
            // A replacement cut short between its two moves left the model set aside: it comes back.
            val aside = File(folder, "$MODEL_FILE$OLD_SUFFIX")
            if (aside.isFile) {
                if (model.isFile) aside.delete() else aside.renameTo(model)
            }
            if (!model.isFile) return@mapNotNull null
            val recorded = readJson(File(folder, META_FILE), InstalledMeta.serializer())
            // A model whose record is missing or stale (a crash between the two steps of installing) is still a model.
            recorded?.takeIf { it.bytes == model.length() && folder(it.id) == folder }
                ?: InstalledMeta(folder.name, MODEL_FILE, model.length())
        }
    }

    /** The model that answers, or null when none is installed. */
    @Synchronized
    fun installed(): InstalledMeta? {
        val all = installedAll()
        val chosen = readActive()
        return all.firstOrNull { it.id == chosen } ?: all.firstOrNull()
    }

    @Synchronized
    fun activeId(): String? = installed()?.id

    /** Makes [id] the model that answers. False when it is not installed: nothing changes then. */
    @Synchronized
    fun select(id: String): Boolean {
        if (installedAll().none { it.id == id }) return false
        return writeActive(id)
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
     * Makes the finished part file a model, under [meta], and the one that answers: the person has just asked for it. The other
     * models stay; a model of the same id is replaced. The file must start with LiteRT-LM's magic bytes and be exactly
     * `meta.bytes` long (when that is known: a negative size means the source did not say, and the copied length is recorded).
     */
    @Synchronized
    fun commit(meta: InstalledMeta): CommitResult {
        val part = partFile
        return try {
            val length = part.length()
            if (!part.isFile || length <= MAGIC.size) return CommitResult.NotAModel
            if (meta.bytes >= 0 && length != meta.bytes) return CommitResult.WrongSize
            val header = ByteArray(MAGIC.size)
            part.inputStream().use { if (readFully(it, header) < header.size) return CommitResult.NotAModel }
            if (!header.contentEquals(MAGIC)) return CommitResult.NotAModel

            adoptLegacy()
            val recorded = meta.copy(bytes = length)
            place(part, recorded)
            partMetaFile.delete()
            writeActive(recorded.id)
            CommitResult.Done(recorded)
        } catch (_: IOException) {
            CommitResult.Failed
        } catch (_: SecurityException) {
            CommitResult.Failed
        }
    }

    /**
     * Removes one model and everything the engine worked out from it: the one named, or the one that answers when [id] is null.
     * When it was the one that answers, another installed model takes over. A transfer in progress is left alone.
     */
    @Synchronized
    fun delete(id: String? = null): Boolean {
        val target = id ?: activeId() ?: return true
        val folder = folder(target)
        val removed = !folder.exists() || folder.deleteRecursively()
        if (readActive() == target) activeFile.delete()
        return removed
    }

    fun info(meta: InstalledMeta, catalog: List<CatalogEntry>, texts: AiTexts): AiModelInfo {
        catalog.firstOrNull { it.info.id == meta.id }?.let { return it.info }
        // A file picked by the person, or a model that an earlier version listed and this one no longer does. It keeps its own
        // id: it is by that id that it is chosen and deleted.
        val picked = meta.id == ModelCatalog.IMPORTED_ID
        return AiModelInfo(
            id = meta.id,
            name = meta.name,
            sizeBytes = meta.bytes,
            license = texts.get(if (picked) R.string.ai_model_imported_license else R.string.ai_model_unlisted_license),
            note = texts.get(if (picked) R.string.ai_model_imported_note else R.string.ai_model_unlisted_note),
            minRamGb = 0,
        )
    }

    /**
     * Puts [source] in its folder as the model [meta], in place of a model of the same id if there is one. The model it replaces
     * is only let go once the new one is in: a move that fails leaves it where it was. What the engine worked out from the old
     * file is useless for the new one and goes with it.
     */
    private fun place(source: File, meta: InstalledMeta) {
        val folder = folder(meta.id)
        if (!folder.mkdirs() && !folder.isDirectory) throw IOException("The model's folder could not be made")
        val target = File(folder, MODEL_FILE)
        val aside = File(folder, "$MODEL_FILE$OLD_SUFFIX")
        aside.delete()
        val replaces = target.isFile
        if (replaces && !target.renameTo(aside)) throw IOException("The model in place could not be set aside")
        if (!source.renameTo(target)) {
            if (replaces) aside.renameTo(target)
            throw IOException("The finished file could not take the model's place")
        }
        aside.delete()
        File(folder, CACHE_DIRECTORY).deleteRecursively()
        File(folder, META_FILE).writeText(Json.encodeToString(InstalledMeta.serializer(), meta))
    }

    /**
     * The one model of the versions up to 0.4.26, moved to its folder with its record and the engine's cache: a rename, so it
     * costs nothing. What a move cut short left behind (the record, the cache) is finished or cleared at the next read.
     */
    private fun adoptLegacy() {
        val old = legacyModel
        val oldMeta = legacyMeta
        val oldCache = File(directory, CACHE_DIRECTORY)
        if (!old.isFile && !oldMeta.isFile && !oldCache.exists()) return
        try {
            val recorded = readJson(oldMeta, InstalledMeta.serializer())
            if (old.isFile) {
                val meta = recorded?.takeIf { it.bytes == old.length() } ?: InstalledMeta(ModelCatalog.IMPORTED_ID, MODEL_FILE, old.length())
                // It is what the version run last had installed: it takes the place of a model of the same id, should one be there.
                place(old, meta)
                if (oldCache.isDirectory && !oldCache.renameTo(File(folder(meta.id), CACHE_DIRECTORY))) oldCache.deleteRecursively()
                if (readActive() == null) writeActive(meta.id)
            } else if (recorded != null) {
                // The file was moved and the move stopped there: its record is still where it was.
                val folder = folder(recorded.id)
                val model = File(folder, MODEL_FILE)
                val record = File(folder, META_FILE)
                if (model.isFile && model.length() == recorded.bytes && !record.isFile) {
                    record.writeText(Json.encodeToString(InstalledMeta.serializer(), recorded))
                }
            }
            oldMeta.delete()
            // Whatever is left of the old cache belongs to no model any more.
            if (oldCache.exists()) oldCache.deleteRecursively()
        } catch (_: IOException) {
            // Tried again at the next read.
        } catch (_: SecurityException) {
            // Tried again at the next read.
        }
    }

    private fun readActive(): String? =
        try {
            activeFile.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: IOException) {
            null
        }

    private fun writeActive(id: String): Boolean =
        try {
            directory.mkdirs()
            activeFile.writeText(id)
            true
        } catch (_: IOException) {
            false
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
        private const val MODELS_DIRECTORY = "models"
        private const val ACTIVE_FILE = "active"
        private const val CACHE_DIRECTORY = "cache"
        private const val PART_SUFFIX = ".part"
        private const val OLD_SUFFIX = ".old"

        /** A model's id names its folder: anything a file name could not safely hold is replaced. */
        private val UNSAFE = Regex("[^A-Za-z0-9._-]")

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
