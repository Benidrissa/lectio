package io.github.benidrissa.lectio.importer

import io.github.benidrissa.lectio.model.ImportError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ProtocolException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Checks that the phone can hold what is about to be written, with a margin, and says [ImportError.STORAGE_FULL] if not. */
internal class SpaceGuard(private val config: ImporterConfig) {
    /** [size] is the number of bytes to come, or a negative number when it is not known yet. */
    fun require(dir: File, size: Long) {
        val known = size.coerceAtLeast(0)
        val margin = maxOf(config.minFreeBytes, known / 10)
        if (config.freeSpace(dir) < known + margin) throw ImportFailure(ImportError.STORAGE_FULL)
    }
}

/**
 * Copies [input] into [dest] in chunks, never holding more than a buffer in memory. Reading errors are left to the caller (they mean
 * different things for a file and for a socket); writing errors become [ImportError.STORAGE_FULL] or [ImportError.UNKNOWN].
 * Returns the number of bytes written.
 */
internal fun copyLimited(
    input: InputStream,
    dest: File,
    expectedLength: Long,
    maxBytes: Long,
    guard: SpaceGuard,
    messages: Messages,
    checkActive: () -> Unit = {},
    onProgress: (Float?) -> Unit,
): Long {
    val parent = dest.parentFile ?: throw ImportFailure(ImportError.UNKNOWN, messages.unreadable())
    val output =
        try {
            FileOutputStream(dest)
        } catch (e: IOException) {
            throw writeFailure(e, messages)
        }
    var total = 0L
    try {
        val buffer = ByteArray(256 * 1024)
        var lastSpaceCheck = 0L
        var lastPercent = -1
        while (true) {
            checkActive()
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw ImportFailure(ImportError.TOO_LARGE)
            try {
                output.write(buffer, 0, read)
            } catch (e: IOException) {
                throw writeFailure(e, messages)
            }
            // The size can be unknown or wrong: look at the free space again from time to time.
            if (total - lastSpaceCheck >= 16L * 1024 * 1024) {
                lastSpaceCheck = total
                guard.require(parent, 0)
            }
            if (expectedLength > 0) {
                val percent = (total * 100 / expectedLength).toInt()
                if (percent != lastPercent) {
                    lastPercent = percent
                    onProgress((total.toFloat() / expectedLength).coerceAtMost(1f))
                }
            }
        }
    } finally {
        try {
            output.close()
        } catch (e: IOException) {
            // Closing a file that could not be written is not a second problem.
        }
    }
    return total
}

private fun writeFailure(e: IOException, messages: Messages): ImportFailure =
    if (isNoSpace(e)) ImportFailure(ImportError.STORAGE_FULL, cause = e) else ImportFailure(ImportError.UNKNOWN, messages.unreadable(), e)

/** What a download brought back besides the bytes. */
internal class Fetched(
    /** The address after redirects. */
    val finalUrl: String,
    val contentType: String?,
    /** The file name the server announced, or the last part of the address. */
    val fileName: String?,
    val bytes: Long,
)

/**
 * Every request the importer makes goes through here: a neutral User-Agent, no cookies, no referrer, redirects followed, a size cap,
 * and the mapping of what can go wrong to [ImportError]. A request stops at once when the coroutine is cancelled.
 */
internal class HttpFetcher(
    http: OkHttpClient,
    private val userAgent: String,
    private val config: ImporterConfig,
    private val guard: SpaceGuard,
    private val messages: Messages,
) {
    private val client: OkHttpClient =
        http.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(true).followSslRedirects(true).build()

    /** Runs [read] on the body of a successful answer. [timeoutSeconds] bounds the whole call when greater than zero. */
    suspend fun <T> get(url: String, accept: String, timeoutSeconds: Long = 0, read: (Response) -> T): T {
        val request =
            try {
                Request.Builder().url(secured(url)).header("User-Agent", userAgent).header("Accept", accept).build()
            } catch (e: IllegalArgumentException) {
                throw ImportFailure(ImportError.NOT_FOUND, messages.invalidLink(), e)
            }
        val caller = if (timeoutSeconds > 0) client.newBuilder().callTimeout(timeoutSeconds, TimeUnit.SECONDS).build() else client
        val call = caller.newCall(request)
        try {
            return cancellable(call) {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw statusFailure(response.code)
                    read(response)
                }
            }
        } catch (e: IOException) {
            // A call cancelled with the coroutine ends in an IOException: that is a cancellation, not a network problem.
            currentCoroutineContext().ensureActive()
            throw networkFailure(e)
        }
    }

    /**
     * Addresses found inside pages and look-up answers (a picture, a PDF the publisher announces) are often written `http://`. Android
     * refuses clear text, and the importer never sends any, so they are asked for over `https://`, like a typed link.
     */
    private fun secured(url: String): String {
        if (!config.upgradeHttp || !url.startsWith("http://", ignoreCase = true)) return url
        return url.toHttpUrlOrNull()?.newBuilder()?.scheme("https")?.build()?.toString() ?: url
    }

    /** Downloads into [dest]. The size announced by the server is checked against the cap and the free space before the first byte. */
    suspend fun download(
        url: String,
        dest: File,
        accept: String = ACCEPT_ANY,
        timeoutSeconds: Long = 0,
        onProgress: (Float?) -> Unit = {},
    ): Fetched =
        get(url, accept, timeoutSeconds) { response ->
            val body = response.body
            val length = body.contentLength()
            if (length > config.maxFileBytes) throw ImportFailure(ImportError.TOO_LARGE)
            guard.require(dest.parentFile ?: dest, length)
            onProgress(null)
            val written = body.byteStream().use { copyLimited(it, dest, length, config.maxFileBytes, guard, messages, onProgress = onProgress) }
            Fetched(response.request.url.toString(), response.header("Content-Type"), fileNameOf(response), written)
        }

    /** Reads a small body into memory. More than [maxBytes] is [ImportError.TOO_LARGE]. */
    suspend fun bytes(url: String, maxBytes: Long, accept: String, timeoutSeconds: Long): ByteArray =
        get(url, accept, timeoutSeconds) { response ->
            val body = response.body
            if (body.contentLength() > maxBytes) throw ImportFailure(ImportError.TOO_LARGE)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            body.byteStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (out.size() + read > maxBytes) throw ImportFailure(ImportError.TOO_LARGE)
                    out.write(buffer, 0, read)
                }
            }
            out.toByteArray()
        }

    suspend fun text(url: String, maxBytes: Long, accept: String, timeoutSeconds: Long): String =
        TextDecoding.decode(bytes(url, maxBytes, accept, timeoutSeconds), null)

    /** The call is cancelled as soon as the coroutine is, even when a thread is blocked reading the socket. */
    private suspend fun <T> cancellable(call: Call, block: () -> T): T =
        coroutineScope {
            val watcher =
                launch(Dispatchers.Unconfined) {
                    try {
                        awaitCancellation()
                    } finally {
                        call.cancel()
                    }
                }
            try {
                block()
            } finally {
                watcher.cancel()
            }
        }

    private fun statusFailure(code: Int): ImportFailure =
        when (code) {
            404, 410 -> ImportFailure(ImportError.NOT_FOUND, status = code)
            401, 403 -> ImportFailure(ImportError.UNKNOWN, messages.accessDenied(), status = code)
            else -> ImportFailure(ImportError.UNKNOWN, messages.httpStatus(code), status = code)
        }

    private fun networkFailure(e: IOException): ImportFailure =
        when {
            isNoSpace(e) -> ImportFailure(ImportError.STORAGE_FULL, cause = e)
            e is SSLException -> ImportFailure(ImportError.NETWORK, messages.tlsFailed(), e)
            e is ProtocolException -> ImportFailure(ImportError.UNKNOWN, messages.tooManyRedirects(), e)
            else -> ImportFailure(ImportError.NETWORK, cause = e)
        }

    private fun fileNameOf(response: Response): String? {
        val disposition = response.header("Content-Disposition")
        if (disposition != null) {
            val extended = Regex("filename\\*\\s*=\\s*[^']*''([^;]+)", RegexOption.IGNORE_CASE).find(disposition)?.groupValues?.get(1)
            val plain = Regex("filename\\s*=\\s*\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(disposition)?.groupValues?.get(1)
            val name = extended?.let { decode(it) } ?: plain?.trim()
            if (!name.isNullOrBlank()) return name
        }
        return response.request.url.pathSegments.lastOrNull { it.isNotEmpty() }
    }

    private fun decode(value: String): String =
        try {
            URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
        } catch (e: IllegalArgumentException) {
            value
        }

    companion object {
        const val ACCEPT_ANY =
            "application/pdf,application/epub+zip,text/html;q=0.9,application/xhtml+xml;q=0.9,text/plain;q=0.8,*/*;q=0.5"
        const val ACCEPT_JSON = "application/json"
        const val ACCEPT_IMAGE = "image/webp,image/png,image/jpeg,image/gif,image/*;q=0.8"
        const val ACCEPT_XML = "application/xml,text/xml;q=0.9,*/*;q=0.5"
    }
}
