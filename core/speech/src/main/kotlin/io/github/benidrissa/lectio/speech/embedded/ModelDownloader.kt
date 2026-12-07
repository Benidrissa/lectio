package io.github.benidrissa.lectio.speech.embedded

import io.github.benidrissa.lectio.speech.catalog.ModelPackage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest

internal enum class DownloadFailure { METERED, NO_SPACE, NETWORK, CORRUPT, OTHER }

internal sealed interface DownloadResult {
    data object Success : DownloadResult

    /** [bytes] is, for [DownloadFailure.NO_SPACE], the free space that is needed. */
    data class Failed(val reason: DownloadFailure, val detail: String? = null, val bytes: Long = 0L) : DownloadResult
}

/** Downloads and installs a model package. [ModelDownloader] is the real one. */
internal fun interface PackageDownloader {
    suspend fun download(pack: ModelPackage, allowMetered: Boolean, onProgress: (Float) -> Unit): DownloadResult
}

/** What the downloader needs to know about the connection. */
internal interface NetworkMonitor {
    /** True on Wi-Fi or another unmetered connection. */
    fun isUnmetered(): Boolean

    /** True when there is a connection at all. */
    fun isOnline(): Boolean
}

/**
 * Downloads a model archive and installs it.
 *
 *  1. Refused on a metered connection unless [allowMetered] is set.
 *  2. The free space must hold what is still to download plus the unpacked model (plus a margin).
 *  3. The archive is streamed to `.downloads/<id>.part` and resumed with an HTTP `Range` request after an interruption or a restart.
 *     A server that ignores the range sends the whole file again, and the partial file is started over.
 *  4. Its SHA-256 and its size must match the catalogue (figures of the release's own `checksum.txt`).
 *  5. It is unpacked into `.staging/<id>/` by [ArchiveUnpacker], the files the catalogue lists are checked, the `.ready` marker is
 *     written last, and the directory is renamed into place.
 *
 * Whatever goes wrong, no half-installed voice is left behind. A network failure keeps the partial archive for the next try; a
 * corrupted archive is deleted. Cancelling the coroutine stops the transfer at once.
 */
internal class ModelDownloader(
    private val client: OkHttpClient,
    private val store: ModelStore,
    private val network: NetworkMonitor,
    private val freeSpace: (File) -> Long = { dir -> generateSequence(dir) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: Long.MAX_VALUE },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : PackageDownloader {
    override suspend fun download(pack: ModelPackage, allowMetered: Boolean, onProgress: (Float) -> Unit): DownloadResult {
        if (!network.isOnline()) return DownloadResult.Failed(DownloadFailure.NETWORK, "offline")
        if (!allowMetered && !network.isUnmetered()) return DownloadResult.Failed(DownloadFailure.METERED)
        store.root.mkdirs()
        val needed = (pack.archiveBytes - store.partialBytes(pack)).coerceAtLeast(0L) + pack.unpackedBytes + SPACE_MARGIN
        if (freeSpace(store.root) < needed) return DownloadResult.Failed(DownloadFailure.NO_SPACE, bytes = needed)
        return try {
            withContext(io) { run(pack, onProgress) }
        } catch (e: CancellationException) {
            store.stagingDir(pack.id).deleteRecursively()
            throw e
        }
    }

    private suspend fun run(pack: ModelPackage, onProgress: (Float) -> Unit): DownloadResult {
        val part = store.partialFile(pack)
        val staging = store.stagingDir(pack.id)
        try {
            onProgress(0f)
            transfer(pack, part, onProgress)?.let { return it }
            if (part.length() != pack.archiveBytes) {
                return DownloadResult.Failed(DownloadFailure.NETWORK, "got ${part.length()} of ${pack.archiveBytes} bytes")
            }
            if (!sha256(part).equals(pack.sha256, ignoreCase = true)) {
                part.delete()
                return DownloadResult.Failed(DownloadFailure.CORRUPT, "checksum differs")
            }
            onProgress(DOWNLOAD_SHARE)
            staging.deleteRecursively()
            try {
                val limit = pack.unpackedBytes + pack.unpackedBytes / 10 + 1_048_576L
                ArchiveUnpacker.unpack(part, staging, pack.archiveRoot, limit) { onProgress(DOWNLOAD_SHARE + (1f - DOWNLOAD_SHARE) * 0.98f * it) }
            } catch (e: UnsafeArchiveException) {
                part.delete()
                return DownloadResult.Failed(DownloadFailure.CORRUPT, e.message)
            } catch (e: IOException) {
                return DownloadResult.Failed(if (freeSpace(store.root) < SPACE_MARGIN) DownloadFailure.NO_SPACE else DownloadFailure.CORRUPT, e.message)
            }
            val missing = pack.requiredFiles.firstOrNull { !File(staging, it).exists() }
            if (missing != null) {
                part.delete()
                return DownloadResult.Failed(DownloadFailure.CORRUPT, "missing $missing")
            }
            File(staging, ModelStore.READY_MARKER).writeText("${pack.id}\n${pack.sha256}\n${System.currentTimeMillis()}\n")
            val target = store.dir(pack.id)
            target.deleteRecursively()
            if (!staging.renameTo(target)) return DownloadResult.Failed(DownloadFailure.OTHER, "cannot move the model into place")
            part.delete()
            onProgress(1f)
            return DownloadResult.Success
        } finally {
            // On success the staging directory has become the model, so only a failed or cancelled run has anything to clean.
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    /** Streams the archive into [part], resuming from what is there. Returns a failure, or null when the file is complete. */
    private suspend fun transfer(pack: ModelPackage, part: File, onProgress: (Float) -> Unit): DownloadResult.Failed? {
        part.parentFile?.mkdirs()
        var have = if (part.isFile) part.length() else 0L
        if (have > pack.archiveBytes) {
            part.delete()
            have = 0L
        }
        if (have == pack.archiveBytes) return null
        var allowResume = have > 0
        while (true) {
            val request = Request.Builder().url(pack.url).apply { if (allowResume) header("Range", "bytes=$have-") }.build()
            val call = client.newCall(request)
            val cancelWatch = kotlin.coroutines.coroutineContext.job.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
            try {
                call.execute().use { response ->
                    val body = response.body
                    when {
                        response.code == 416 -> {
                            // Nothing after that offset: the file is either complete or not the same file any more.
                            if (have != pack.archiveBytes) {
                                part.delete()
                                have = 0L
                                allowResume = false
                            }
                            return@use
                        }

                        !response.isSuccessful -> return DownloadResult.Failed(DownloadFailure.NETWORK, "HTTP ${response.code}")

                        response.code == 206 && allowResume -> {
                            val start = response.header("Content-Range")?.let { CONTENT_RANGE.find(it)?.groupValues?.get(1)?.toLongOrNull() }
                            if (start != have) {
                                part.delete()
                                have = 0L
                                allowResume = false
                                return@use
                            }
                            append(body.byteStream(), part, have, pack, onProgress)
                            return null
                        }

                        else -> {
                            // 200: the whole file, either because no range was asked or because the server ignored it.
                            part.delete()
                            have = 0L
                            append(body.byteStream(), part, 0L, pack, onProgress)
                            return null
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // A transfer stopped by call.cancel() ends as an IOException: if the coroutine was cancelled, that is what to report.
                kotlin.coroutines.coroutineContext.ensureActive()
                return DownloadResult.Failed(DownloadFailure.NETWORK, e.message)
            } finally {
                cancelWatch.dispose()
            }
            if (have == pack.archiveBytes) return null
        }
    }

    private suspend fun append(input: java.io.InputStream, part: File, from: Long, pack: ModelPackage, onProgress: (Float) -> Unit) {
        var done = from
        var lastReported = -1
        val buffer = ByteArray(64 * 1024)
        RandomAccessFile(part, "rw").use { raf ->
            raf.seek(from)
            raf.setLength(from)
            val out = FileOutputStream(raf.fd)
            while (true) {
                kotlin.coroutines.coroutineContext.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                done += n
                val percent = (done * 1000 / pack.archiveBytes.coerceAtLeast(1)).toInt()
                if (percent != lastReported) {
                    lastReported = percent
                    onProgress((done.toFloat() / pack.archiveBytes).coerceIn(0f, 1f) * DOWNLOAD_SHARE)
                }
            }
            out.flush()
            raf.fd.sync()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        /** The download is the first nine tenths of the progress bar, unpacking the rest. */
        const val DOWNLOAD_SHARE = 0.9f
        const val SPACE_MARGIN = 64L * 1024 * 1024
        val CONTENT_RANGE = Regex("bytes\\s+(\\d+)-")
    }
}
