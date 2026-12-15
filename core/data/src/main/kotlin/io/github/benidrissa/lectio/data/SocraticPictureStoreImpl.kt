package io.github.benidrissa.lectio.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import io.github.benidrissa.lectio.model.DocumentPictures
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.SocraticPicture
import io.github.benidrissa.lectio.model.SocraticPictureStore
import io.github.benidrissa.lectio.model.WorkMerge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlin.math.max

/**
 * The pictures the reader joins to an answer for the Socratic tutor (the photo of a sheet, a drawing): one JPEG each in the
 * document's directory (`socratic-pictures/<reference>.jpg`), and a small file beside them that says what is known of each
 * (`socratic-pictures.json`). Deleting the document deletes them, and a backup carries them.
 *
 * A picture is never kept as it was taken. It is set upright, reduced to what a sheet needs to be read, laid on white and
 * written again as a JPEG: nothing of where, when or with what it was taken is left in the file ([prepare]).
 *
 * They are kept apart from the conversations, under a name of their own in the synchronisation ([work]): a version of the app
 * that does not know them carries them back as they came. A message finds its picture by the reference the app wrote under it.
 *
 * A picture lives as long as a message of a kept conversation refers to it. One that nothing refers to any more is let go of
 * when the person erased it ([remove]: it is noted as erased, so that it does not come back from another device and is
 * erased there too), or once it is a day old ([prune]: its message never left): the day is what protects a picture that was
 * kept a moment ago for a message that is still leaving. The conversations have the last word: a picture that a kept
 * conversation refers to is never let go of, even one noted as erased (the same chapter was started again on one device and
 * carried on on another, and the conversation that is kept is the one that went on). [referenced] says which references the
 * kept conversations hold, or null when they cannot be read: then nothing is let go of.
 */
internal class SocraticPictureStoreImpl(
    private val files: DocumentFiles,
    private val context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val newReference: () -> String = { UUID.randomUUID().toString().replace("-", "").take(REFERENCE_LENGTH) },
    private val referenced: (suspend (documentId: String) -> Set<String>?)? = null,
    private val now: () -> Long = System::currentTimeMillis,
) : SocraticPictureStore {
    // One lock for every document, as for the conversations: a write is a few milliseconds.
    private val mutex = Mutex()

    private val waiting: File get() = File(context.cacheDir, WAITING)

    override suspend fun read(documentId: String): DocumentPictures = mutex.withLock { withContext(io) { load(documentId) } }

    override suspend fun prepare(source: String): File? =
        withContext(io) {
            val target = File(waiting.apply { mkdirs() }, "picture-${UUID.randomUUID()}.jpg")
            try {
                // What an earlier visit prepared and never sent.
                waiting.listFiles()?.forEach { if (now() - it.lastModified() > STALE_MILLIS) it.delete() }
                val upright = uprightAndReduced(source) ?: return@withContext null
                try {
                    target.outputStream().use { if (!upright.compress(Bitmap.CompressFormat.JPEG, QUALITY, it)) throw IOException("The picture could not be written") }
                } finally {
                    upright.recycle()
                }
                target.takeIf { isPicture(it) } ?: run {
                    target.delete()
                    null
                }
            } catch (e: CancellationException) {
                target.delete()
                throw e
            } catch (_: Exception) {
                // Not a picture, a file that cannot be read, a full disk: there is no picture to join.
                target.delete()
                null
            } catch (_: OutOfMemoryError) {
                target.delete()
                null
            }
        }

    /**
     * The picture at [source], decoded at about the size it will be kept at, turned the way it was held, no larger than
     * [MAX_EDGE] on its long side, and on white (a drawing with a clear background would otherwise come out black).
     */
    private fun uprightAndReduced(source: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // Asked for its size only, the decoder gives no picture back: the size is what is read.
        (open(source) ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
        val decoded = open(source)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        val turn =
            try {
                when (open(source)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } catch (_: Exception) {
                // A picture that says nothing of how it was held is taken as it is.
                0f
            }
        val scale = minOf(1f, MAX_EDGE.toFloat() / max(decoded.width, decoded.height))
        val matrix = Matrix().apply {
            postRotate(turn)
            postScale(scale, scale)
        }
        val placed = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (placed !== decoded) decoded.recycle()
        val onWhite = Bitmap.createBitmap(placed.width, placed.height, Bitmap.Config.ARGB_8888)
        Canvas(onWhite).apply {
            drawColor(Color.WHITE)
            drawBitmap(placed, 0f, 0f, null)
        }
        placed.recycle()
        return onWhite
    }

    /** A picture the person chose (`content:`), or one the app itself just wrote in its own cache (`file:`): nothing else is opened. */
    private fun open(source: String): InputStream? {
        val uri = Uri.parse(source)
        return when (uri.scheme) {
            "content" -> context.contentResolver.openInputStream(uri)
            "file" -> uri.path?.let { File(it) }?.takeIf { it.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator) && it.isFile }?.inputStream()
            else -> null
        }
    }

    override suspend fun keep(documentId: String, prepared: File): String? =
        mutex.withLock {
            withContext(io) {
                try {
                    val directory = files.picturesDirectory(documentId)
                    // A document deleted meanwhile is not brought back by a picture; and only what [prepare] made is kept.
                    if (files.directory(documentId).isDirectory.not() || !isPicture(prepared)) return@withContext null
                    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(prepared.path, it) }
                    if (size.outWidth <= 0 || size.outHeight <= 0) return@withContext null
                    val reference = newReference()
                    if (!SocraticPictureStore.REFERENCE.matches(reference) || !directory.isDirectory && !directory.mkdirs()) return@withContext null
                    val target = File(directory, "$reference$EXTENSION")
                    prepared.copyTo(target, overwrite = false)
                    val all = load(documentId)
                    if (!save(documentId, all.copy(pictures = all.pictures + (reference to SocraticPicture(width = size.outWidth, height = size.outHeight, keptAt = now()))))) {
                        target.delete()
                        return@withContext null
                    }
                    reference
                } catch (_: IOException) {
                    null
                } finally {
                    prepared.delete()
                }
            }
        }

    override fun file(documentId: String, reference: String): File =
        File(files.picturesDirectory(documentId), if (SocraticPictureStore.REFERENCE.matches(reference)) "$reference$EXTENSION" else DocumentFiles.INVALID)

    override suspend fun deposited(documentId: String, reference: String, fileId: String) {
        mutex.withLock {
            withContext(io) {
                val all = load(documentId)
                val picture = all.pictures[reference] ?: return@withContext
                // Dated, so that of two names two devices gave the same picture, both keep the one the service still holds.
                if (picture.fileId != fileId) save(documentId, all.copy(pictures = all.pictures + (reference to picture.copy(fileId = fileId, depositedAt = now()))).sensible())
            }
        }
    }

    override suspend fun remove(documentId: String, references: Collection<String>) {
        val gone = references.filter { SocraticPictureStore.REFERENCE.matches(it) }.toSet()
        if (gone.isEmpty()) return
        mutex.withLock {
            withContext(io) {
                for (reference in gone) file(documentId, reference).delete()
                val all = load(documentId)
                val at = now()
                // Noted as erased even when this device never had the picture: it may still be on its way from another one.
                save(documentId, all.copy(pictures = all.pictures - gone, removed = all.removed + gone.associateWith { at }).sensible())
            }
        }
    }

    override suspend fun prune(documentId: String) {
        mutex.withLock {
            withContext(io) {
                val all = load(documentId)
                val kept = settled(documentId, all)
                if (kept != all) save(documentId, kept)
            }
        }
    }

    override suspend fun touch(documentId: String, reference: String) {
        mutex.withLock {
            withContext(io) {
                val all = load(documentId)
                val picture = all.pictures[reference] ?: return@withContext
                save(documentId, all.copy(pictures = all.pictures + (reference to picture.copy(keptAt = now()))))
            }
        }
    }

    /**
     * [all] as it stands once the conversations have had their say. A picture that no message refers to goes when it is noted
     * as erased, or a day old; its file is deleted, and it is noted as erased, so that the other devices let go of it too. A
     * picture that a message refers to stays, and is no longer noted as erased. A note that is a month old has done its work.
     */
    private suspend fun settled(documentId: String, all: DocumentPictures): DocumentPictures {
        // The conversations cannot be read: nothing is let go of on the strength of that.
        val alive = referenced?.invoke(documentId) ?: return all
        val at = now()
        val gone = all.pictures.filter { (reference, picture) -> reference !in alive && (reference in all.removed || at - picture.keptAt > GRACE_MILLIS) }.keys
        for (reference in gone) file(documentId, reference).delete()
        val removed = (gone.associateWith { at } + all.removed).filter { (reference, since) -> reference !in alive && at - since <= REMOVED_MILLIS }
        return DocumentPictures(pictures = all.pictures - gone, removed = removed)
    }

    /**
     * The pictures as the synchronisation carries them from device to device (see [DocumentWork]): what is known of each, and the
     * files themselves. A picture one device has and the other lacks is taken, unless no kept conversation refers to it any
     * more and it was erased on either device, or is a day old: such a picture is neither taken nor kept. Of two names for the
     * deposit of one picture, both devices keep the later one.
     */
    val work: DocumentWork =
        object : DocumentWork {
            override val name: String = "socraticpictures"

            override suspend fun stamp(documentId: String): String =
                withContext(io) { files.picturesFile(documentId).takeIf { it.isFile }?.let { "${it.length()}:${it.lastModified()}" }.orEmpty() }

            override suspend fun export(documentId: String, directory: File) {
                mutex.withLock {
                    withContext(io) {
                        val kept = load(documentId)
                        if (kept == DocumentPictures()) return@withContext
                        File(directory, DocumentFiles.PICTURES).writeText(LectioJson.encodeToString(DocumentPictures.serializer(), kept))
                        for (reference in kept.pictures.keys) {
                            val picture = file(documentId, reference)
                            if (isPicture(picture)) picture.copyTo(File(directory, picture.name), overwrite = true)
                        }
                    }
                }
            }

            override suspend fun merge(documentId: String, directory: File): WorkMerge =
                mutex.withLock {
                    withContext(io) {
                        val theirs = foreign(File(directory, DocumentFiles.PICTURES))
                        val mine = load(documentId)
                        val together = mergedPictures(mine, theirs).sensible()
                        // The conversations were merged just before, in the same pass: they say which pictures still serve.
                        val merged = settled(documentId, together)
                        var took = false
                        // A document that is gone takes nothing.
                        if (files.directory(documentId).isDirectory) {
                            for (reference in merged.pictures.keys) {
                                val here = file(documentId, reference)
                                val there = File(directory, here.name)
                                if (!here.isFile && isPicture(there)) {
                                    try {
                                        here.parentFile?.mkdirs()
                                        there.copyTo(here, overwrite = false)
                                        took = true
                                    } catch (_: IOException) {
                                        // The disk refused: the picture comes at a later pass.
                                        here.delete()
                                    }
                                }
                            }
                            // A picture erased on the other device is erased here. One that is still listed is not: when the
                            // conversations could not be read, nothing was let go of, whatever a note says.
                            for (reference in merged.removed.keys) if (reference !in merged.pictures && file(documentId, reference).delete()) took = true
                            if (merged != mine && save(documentId, merged)) took = true
                        }
                        val ahead =
                            merged.removed.keys.any { it !in theirs.removed } ||
                                merged.pictures.any { (reference, picture) -> theirs.pictures[reference] != picture || (file(documentId, reference).isFile && !File(directory, "$reference$EXTENSION").isFile) }
                        WorkMerge(took = took, ahead = ahead)
                    }
                }
        }

    private fun foreign(file: File): DocumentPictures =
        try {
            if (file.isFile && file.length() <= MAX_JSON_BYTES) LectioJson.decodeFromString(DocumentPictures.serializer(), file.readText()).sensible() else DocumentPictures()
        } catch (_: Exception) {
            DocumentPictures()
        }

    private fun load(documentId: String): DocumentPictures = foreign(files.picturesFile(documentId))

    private fun save(documentId: String, value: DocumentPictures): Boolean {
        val file = files.picturesFile(documentId)
        val directory = file.parentFile?.takeIf { it.isDirectory } ?: return false
        val temporary = File(directory, "${file.name}.tmp")
        return try {
            temporary.writeText(LectioJson.encodeToString(DocumentPictures.serializer(), value))
            temporary.renameTo(file)
        } catch (_: IOException) {
            false
        } finally {
            temporary.delete()
        }
    }

    companion object {
        const val REFERENCE_LENGTH = 16
        const val EXTENSION = ".jpg"

        /** The long side of a kept picture, in pixels: a handwritten sheet stays readable, and the picture light. */
        const val MAX_EDGE = 1280
        const val QUALITY = 82

        /** Far above what [MAX_EDGE] and [QUALITY] give: a file this large was not written by the app. */
        const val MAX_PICTURE_BYTES = 1L * 1024 * 1024
        private const val MAX_JSON_BYTES = 2L * 1024 * 1024
        private const val WAITING = "socratic-pictures"
        private const val STALE_MILLIS = 24L * 60 * 60 * 1000

        /** How long a picture that no message refers to is still kept: long enough for its message to leave, or for its conversation to arrive. */
        const val GRACE_MILLIS = 24L * 60 * 60 * 1000

        /** How long a picture stays noted as erased: longer than any device keeps a picture that nothing refers to. */
        const val REMOVED_MILLIS = 30L * 24 * 60 * 60 * 1000

        /** True for a file that starts as a JPEG does and is no larger than the app writes them: what is kept, sent and taken from another device. */
        fun isPicture(file: File): Boolean {
            if (!file.isFile || file.length() < 4 || file.length() > MAX_PICTURE_BYTES) return false
            return try {
                file.inputStream().use { stream ->
                    val head = ByteArray(3)
                    stream.read(head) == 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()
                }
            } catch (_: IOException) {
                false
            }
        }
    }
}

/**
 * [mine] and [theirs] as one, the same on both devices whichever of them merges: every picture either knows, and every note of
 * an erasure, with its later date; for a picture both know, the name of its deposit that was given last (the service may have
 * erased the earlier one), then the greater; the later of the two dates it was kept or used at. Which pictures stay is not
 * decided here: the conversations say it (see [SocraticPictureStoreImpl]).
 */
internal fun mergedPictures(mine: DocumentPictures, theirs: DocumentPictures): DocumentPictures {
    val pictures = HashMap(mine.pictures)
    for ((reference, picture) in theirs.pictures) {
        val here = pictures[reference]
        pictures[reference] = if (here == null) picture else keptPicture(here, picture)
    }
    val removed = HashMap(mine.removed)
    for ((reference, since) in theirs.removed) removed[reference] = maxOf(removed[reference] ?: 0L, since)
    return DocumentPictures(pictures = pictures.toSortedMap(), removed = removed.toSortedMap())
}

private fun keptPicture(a: SocraticPicture, b: SocraticPicture): SocraticPicture {
    val deposit =
        when {
            a.depositedAt != b.depositedAt -> if (a.depositedAt > b.depositedAt) a else b
            else -> if (a.fileId >= b.fileId) a else b
        }
    return SocraticPicture(
        fileId = deposit.fileId,
        width = maxOf(a.width, b.width),
        height = maxOf(a.height, b.height),
        keptAt = maxOf(a.keptAt, b.keptAt),
        depositedAt = deposit.depositedAt,
    )
}

private const val MAX_PICTURES = 1_000
private const val MAX_REMOVED = 5_000
private const val MAX_SIDE = 20_000
private val PICTURE_DEPOSIT = Regex("[A-Za-z0-9_-]{0,128}")

/** What makes sense in a kept value: references that can name a file, sizes that are sizes, a deposit the service could have named. */
internal fun DocumentPictures.sensible(): DocumentPictures =
    DocumentPictures(
        pictures =
            pictures
                .filter { (reference, picture) -> SocraticPictureStore.REFERENCE.matches(reference) && picture.width in 0..MAX_SIDE && picture.height in 0..MAX_SIDE }
                .entries
                .sortedBy { it.key }
                .take(MAX_PICTURES)
                .associate { (reference, picture) ->
                    val dated = picture.copy(keptAt = picture.keptAt.coerceAtLeast(0), depositedAt = picture.depositedAt.coerceAtLeast(0))
                    reference to if (PICTURE_DEPOSIT.matches(dated.fileId)) dated else dated.copy(fileId = "", depositedAt = 0)
                }
                .toSortedMap(),
        removed = removed.filter { (reference, since) -> SocraticPictureStore.REFERENCE.matches(reference) && since >= 0 }.entries.sortedBy { it.key }.take(MAX_REMOVED).associate { it.key to it.value }.toSortedMap(),
    )
