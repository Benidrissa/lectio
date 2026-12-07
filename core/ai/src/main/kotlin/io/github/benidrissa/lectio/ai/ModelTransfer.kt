package io.github.benidrissa.lectio.ai

import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/** Why a download or an import did not end with a model. */
internal sealed interface TransferProblem {
    data class NotEnoughSpace(val neededBytes: Long, val freeBytes: Long) : TransferProblem

    /** The connection dropped (or kept failing). What was received is kept, and the next download goes on from there. */
    data object Interrupted : TransferProblem

    data class Http(val code: Int) : TransferProblem

    /** The file does not start the way a LiteRT-LM model does. It has been deleted. */
    data object NotAModel : TransferProblem

    /** The file is not as long as announced, or not as long as a model of that name should be. It has been deleted. */
    data object WrongSize : TransferProblem

    /** The source of an import could not be read, or the file could not be written. */
    data object Unreadable : TransferProblem
}

internal sealed interface TransferOutcome {
    data class Done(val meta: InstalledMeta) : TransferOutcome

    data class Failed(val problem: TransferProblem) : TransferOutcome
}

/** Resumable download of a catalogue model into the [ModelStore]. */
internal class ModelDownloader(
    private val http: OkHttpClient,
    private val store: ModelStore,
    private val retryDelayMillis: Long = RETRY_DELAY_MILLIS,
    private val maxAttempts: Int = MAX_ATTEMPTS,
) {
    private sealed interface Step {
        data class Finished(val total: Long) : Step

        data object Retry : Step

        data class Failed(val problem: TransferProblem) : Step
    }

    /**
     * Downloads [entry], calling [onProgress] with the bytes held so far and the total. If an earlier download of the same file
     * stopped part way, it goes on from there (HTTP Range, with `If-Range` so that a file changed on the server starts again).
     */
    suspend fun download(entry: CatalogEntry, onProgress: (done: Long, total: Long) -> Unit): TransferOutcome =
        withContext(Dispatchers.IO) {
            store.directory.mkdirs()
            var attempts = 0
            var outcome: TransferOutcome? = null
            while (outcome == null) {
                when (val step = attemptOnce(entry, onProgress)) {
                    is Step.Finished -> outcome = finish(entry, step.total)
                    is Step.Failed -> outcome = TransferOutcome.Failed(step.problem)
                    Step.Retry -> {
                        attempts++
                        if (attempts >= maxAttempts) {
                            outcome = TransferOutcome.Failed(TransferProblem.Interrupted)
                        } else {
                            delay(retryDelayMillis * attempts)
                        }
                    }
                }
            }
            outcome
        }

    private suspend fun attemptOnce(entry: CatalogEntry, onProgress: (Long, Long) -> Unit): Step {
        var resumeFrom = 0L
        var etag: String? = null
        val partial = store.partial()
        if (partial != null && partial.first.id == entry.info.id && partial.first.url == entry.url && partial.second > 0) {
            resumeFrom = partial.second
            etag = partial.first.etag
        } else {
            store.discardPartial()
        }

        val request =
            Request.Builder()
                .url(entry.url)
                // A model is already compressed, and the length announced must be the length received.
                .header("Accept-Encoding", "identity")
                .header("User-Agent", USER_AGENT)
                .apply {
                    if (resumeFrom > 0) {
                        header("Range", "bytes=$resumeFrom-")
                        etag?.let { header("If-Range", it) }
                    }
                }.build()

        val call = http.newCall(request)
        return try {
            call.executeCancellable { response -> handle(entry, response, resumeFrom, onProgress) }
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            Step.Retry
        }
    }

    /**
     * Runs [block] on the response. Reads on a socket do not notice a cancelled coroutine, so a watcher cancels the call itself
     * the moment the coroutine is cancelled, which makes the blocked read fail at once.
     */
    private suspend fun <T> Call.executeCancellable(block: suspend (Response) -> T): T =
        coroutineScope {
            val call = this@executeCancellable
            val watcher =
                launch {
                    try {
                        awaitCancellation()
                    } finally {
                        call.cancel()
                    }
                }
            try {
                call.execute().use { block(it) }
            } finally {
                watcher.cancel()
            }
        }

    private suspend fun handle(entry: CatalogEntry, response: Response, resumeFrom: Long, onProgress: (Long, Long) -> Unit): Step {
        val code = response.code
        return when {
            code == 206 -> {
                val range = parseContentRange(response.header("Content-Range"))
                if (range == null || range.first != resumeFrom) {
                    // Not the bytes asked for: start again from the beginning rather than glue pieces of two files.
                    store.discardPartial()
                    Step.Retry
                } else {
                    stream(entry, response, offset = resumeFrom, total = range.second, onProgress = onProgress)
                }
            }
            code == 200 -> {
                val length = response.body.contentLength()
                // A server that ignores Range sends the whole file again: the part received so far is dropped.
                stream(entry, response, offset = 0, total = length, onProgress = onProgress)
            }
            code == 416 -> {
                val total = response.header("Content-Range")?.substringAfter("*/", "")?.trim()?.toLongOrNull()
                if (total != null && total == resumeFrom) {
                    Step.Finished(total)
                } else {
                    store.discardPartial()
                    Step.Retry
                }
            }
            code == 429 || code in 500..599 -> Step.Retry
            else -> Step.Failed(TransferProblem.Http(code))
        }
    }

    private suspend fun stream(entry: CatalogEntry, response: Response, offset: Long, total: Long, onProgress: (Long, Long) -> Unit): Step {
        val expected = entry.info.sizeBytes
        if (total < expected * MIN_SIZE_RATIO || total > expected * MAX_SIZE_RATIO) {
            store.discardPartial()
            return Step.Failed(TransferProblem.WrongSize)
        }
        val missing = total - offset
        if (!store.hasRoomFor(missing)) {
            return Step.Failed(TransferProblem.NotEnoughSpace(store.neededFor(missing), store.freeSpace()))
        }
        store.writePartial(PartMeta(entry.info.id, entry.url, response.header("ETag"), total))

        var written = offset
        onProgress(written, total)
        FileOutputStream(store.partFile, offset > 0).use { out ->
            val buffer = ByteArray(BUFFER_BYTES)
            val source = response.body.byteStream()
            while (true) {
                coroutineContext.ensureActive()
                val read = source.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                written += read
                onProgress(written, total)
            }
            // The bytes must be on disk before the file takes the model's place.
            out.fd.sync()
        }
        return if (store.partFile.length() == total) Step.Finished(total) else Step.Retry
    }

    private fun finish(entry: CatalogEntry, total: Long): TransferOutcome =
        when (val committed = store.commit(InstalledMeta(entry.info.id, entry.info.name, total))) {
            is CommitResult.Done -> TransferOutcome.Done(committed.meta)
            CommitResult.NotAModel -> {
                store.discardPartial()
                TransferOutcome.Failed(TransferProblem.NotAModel)
            }
            CommitResult.WrongSize -> {
                store.discardPartial()
                TransferOutcome.Failed(TransferProblem.WrongSize)
            }
            CommitResult.Failed -> TransferOutcome.Failed(TransferProblem.Unreadable)
        }

    /** "bytes 100-199/2588147712" gives (100, 2588147712). */
    private fun parseContentRange(header: String?): Pair<Long, Long>? {
        val value = header?.trim()?.removePrefix("bytes")?.trim() ?: return null
        val start = value.substringBefore('-').trim().toLongOrNull() ?: return null
        val total = value.substringAfter('/', "").trim().toLongOrNull() ?: return null
        return start to total
    }

    private companion object {
        const val USER_AGENT = "Lectio"
        const val BUFFER_BYTES = 256 * 1024
        const val RETRY_DELAY_MILLIS = 3_000L
        const val MAX_ATTEMPTS = 4

        // The catalogue holds the size served when it was written. A file far from it is not the model that was expected.
        const val MIN_SIZE_RATIO = 0.8
        const val MAX_SIZE_RATIO = 1.25
    }
}

/** A file the person picked, to be copied in as the model. [bytes] is -1 when the provider does not say. */
internal class ModelSource(val name: String, val bytes: Long, val open: () -> InputStream?) {
    companion object {
        /** The file at [uri], as its provider describes it. */
        fun of(resolver: ContentResolver, uri: Uri): ModelSource {
            var name: String? = null
            var bytes = -1L
            try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameColumn >= 0 && !cursor.isNull(nameColumn)) name = cursor.getString(nameColumn)
                        if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) bytes = cursor.getLong(sizeColumn)
                    }
                }
            } catch (_: RuntimeException) {
                // A provider that cannot describe the file can still hand it over: the copy finds the size as it goes.
            }
            if (bytes < 0) {
                bytes =
                    try {
                        resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                    } catch (_: Exception) {
                        -1L
                    }.let { if (it == AssetFileDescriptor.UNKNOWN_LENGTH) -1L else it }
            }
            val fallbackName = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "model.litertlm"
            return ModelSource(name?.takeIf { it.isNotBlank() } ?: fallbackName, bytes) { resolver.openInputStream(uri) }
        }
    }
}

/** Copies a model file the person picked into the [ModelStore], with the checks a download gets. */
internal class ModelImporter(private val store: ModelStore) {
    suspend fun import(source: ModelSource, onProgress: (copied: Long, total: Long) -> Unit): TransferOutcome =
        withContext(Dispatchers.IO) {
            store.directory.mkdirs()
            // Importing replaces whatever download was waiting to resume.
            store.discardPartial()
            if (source.bytes > 0 && !store.hasRoomFor(source.bytes)) {
                return@withContext TransferOutcome.Failed(TransferProblem.NotEnoughSpace(store.neededFor(source.bytes), store.freeSpace()))
            }
            try {
                val input = source.open() ?: return@withContext TransferOutcome.Failed(TransferProblem.Unreadable)
                input.use { stream ->
                    val header = ByteArray(ModelStore.MAGIC.size)
                    if (ModelStore.readFully(stream, header) < header.size || !header.contentEquals(ModelStore.MAGIC)) {
                        return@withContext TransferOutcome.Failed(TransferProblem.NotAModel)
                    }
                    copy(stream, header, source.bytes, onProgress)
                }
                when (val committed = store.commit(InstalledMeta(ModelCatalog.IMPORTED_ID, source.name, source.bytes))) {
                    is CommitResult.Done -> TransferOutcome.Done(committed.meta)
                    CommitResult.NotAModel -> TransferOutcome.Failed(TransferProblem.NotAModel)
                    CommitResult.WrongSize -> TransferOutcome.Failed(TransferProblem.WrongSize)
                    CommitResult.Failed -> TransferOutcome.Failed(TransferProblem.Unreadable)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                val free = store.freeSpace()
                if (free < ModelStore.SPARE_BYTES) {
                    TransferOutcome.Failed(TransferProblem.NotEnoughSpace(store.neededFor(maxOf(source.bytes, 0L)), free))
                } else {
                    TransferOutcome.Failed(TransferProblem.Unreadable)
                }
            } catch (_: RuntimeException) {
                // A provider may fail in many ways (a revoked permission, a malformed address): none of them may take the app down.
                TransferOutcome.Failed(TransferProblem.Unreadable)
            } finally {
                // Whatever happened, a half-copied file is never wanted once this returns. After a commit there is none.
                if (store.partFile.exists()) store.discardPartial()
            }
        }

    private suspend fun copy(input: InputStream, header: ByteArray, total: Long, onProgress: (Long, Long) -> Unit) {
        var copied = 0L
        FileOutputStream(store.partFile).use { out ->
            out.write(header)
            copied += header.size
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                coroutineContext.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                copied += read
                onProgress(copied, total)
            }
            out.fd.sync()
        }
        onProgress(copied, total)
    }

    private companion object {
        const val BUFFER_BYTES = 1 shl 20
    }
}
