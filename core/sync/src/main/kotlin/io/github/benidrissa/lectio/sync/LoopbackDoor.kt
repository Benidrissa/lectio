package io.github.benidrissa.lectio.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest

/** What the browser brought back from Google's page. */
internal sealed interface BrowserAnswer {
    /** The person agreed: [code] is to be exchanged for the access. */
    class Agreed(val code: String) : BrowserAnswer

    /** Google sent the browser back without a code. [error] is its word for why: `access_denied` when the person said no. */
    class Refused(val error: String) : BrowserAnswer
}

/** The sentences, in French, of the little pages the browser is shown when it comes back. */
internal class ReturnPages(
    val doneTitle: String,
    val doneText: String,
    val refusedTitle: String,
    val refusedText: String,
    val strayTitle: String,
    val strayText: String,
    /** The words of the link that brings the person back to the app. */
    val back: String,
)

/**
 * Where Google's page sends the browser back once the person has answered: an address on the phone itself (`127.0.0.1`, on a port
 * the system picks), open only while a linking waits. It is the one way back that Google still accepts for an installed app
 * that links none of its libraries (see docs/decisions.md, 28).
 *
 * Anything on the phone can knock at this door, so it trusts nothing but the [state] that left with the request: a request
 * without it is told, politely, that nothing is waited for, and the wait goes on. The code that comes through is of no use to
 * whoever might overhear it: Google only exchanges it with the proof kept by [GoogleAuth].
 *
 * With a [returnUrl] (an address the app itself opens), the browser is sent on to it, which brings the app back to the front;
 * without one it is shown a page that says to come back.
 */
internal class LoopbackDoor(
    private val pages: ReturnPages,
    returnUrl: String?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : Closeable {
    // Never a line break in what becomes a header.
    private val returnUrl: String? = returnUrl?.takeIf { url -> url.isNotBlank() && url.none { it.isISOControl() || it.isWhitespace() } }

    private val server = ServerSocket(0, BACKLOG, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))

    /** The connections being read, oldest first. Guarded by itself. */
    private val open = LinkedHashSet<Socket>()

    @Volatile private var closed = false

    /** To be given to Google as it is: the answer comes back to it. */
    val redirectUri: String = "http://127.0.0.1:${server.localPort}"

    /** Where the door really listens: the phone itself, never the network. */
    val address: InetAddress get() = server.inetAddress

    /** Waits for the browser to come back with the answer that carries [state]. Cancelling it closes the door. */
    suspend fun await(state: String): BrowserAnswer =
        coroutineScope {
            val answer = CompletableDeferred<BrowserAnswer>()
            launch(io) { listen(this@coroutineScope, state, answer) }
            try {
                answer.await()
            } finally {
                // Closing is what ends the listening, and each request still being read.
                close()
            }
        }

    private fun listen(scope: CoroutineScope, state: String, answer: CompletableDeferred<BrowserAnswer>) {
        var failures = 0
        while (true) {
            val socket =
                try {
                    server.accept().also { failures = 0 }
                } catch (e: IOException) {
                    // A connection dropped while it was being taken in is that connection's trouble, not the door's. A door that
                    // only fails any more is closed, and the linking is told.
                    if (closed || server.isClosed) return
                    if (++failures < MAX_ACCEPT_FAILURES) {
                        // A moment for whatever it was to pass (too many files open on the phone, say): about a second in all.
                        try {
                            Thread.sleep(ACCEPT_RETRY_MS)
                        } catch (_: InterruptedException) {
                            return
                        }
                        continue
                    }
                    answer.completeExceptionally(e)
                    return
                }
            // A browser opens connections ahead of time and may never use them: each is read on its own, so that the one that
            // carries the answer does not wait behind a silent one.
            admit(socket)
            if (closed) {
                quietly { socket.close() }
                return
            }
            scope.launch(io) {
                val result =
                    try {
                        serve(socket, state)
                    } catch (_: IOException) {
                        null
                    } catch (_: RuntimeException) {
                        // Whatever a stranger managed to send, it ends that one request and nothing else.
                        null
                    } finally {
                        synchronized(open) { open.remove(socket) }
                        quietly { socket.close() }
                    }
                // Only once the browser has its page: what follows may close everything.
                if (result != null) answer.complete(result)
            }
        }
    }

    /**
     * Past a fair number of connections that have said nothing yet, the newcomer takes the place of the one that has waited
     * longest: something on the phone that holds every place with silent connections cannot keep the browser out. A connection
     * whose request has been read is no longer among them.
     */
    private fun admit(socket: Socket) {
        val oldest =
            synchronized(open) {
                val evicted = if (open.size >= MAX_OPEN) open.first().also { open.remove(it) } else null
                open.add(socket)
                evicted
            }
        if (oldest != null) quietly { oldest.close() }
    }

    private fun serve(socket: Socket, state: String): BrowserAnswer? {
        socket.soTimeout = READ_TIMEOUT_MS
        val head = readHead(socket.getInputStream()) ?: return null
        // It has spoken: it is no longer one of those that may be made to give their place (see admit), and it is answered in
        // an instant.
        synchronized(open) { open.remove(socket) }
        val requestLine = head.substringBefore("\r\n").split(' ')
        if (requestLine.size != 3 || !requestLine[2].startsWith("HTTP/")) {
            respond(socket, "400 Bad Request", page(pages.strayTitle, pages.strayText))
            return null
        }
        if (requestLine[0] != "GET") {
            respond(socket, "405 Method Not Allowed", page(pages.strayTitle, pages.strayText))
            return null
        }
        val target = requestLine[1]
        val url = (if (target.startsWith("/")) "http://127.0.0.1$target" else target).toHttpUrlOrNull()
        val answer = url?.let { answerIn(it, state) }
        if (answer == null) {
            // The browser's own request for an icon, or something else on the phone trying the door.
            respond(socket, "404 Not Found", page(pages.strayTitle, pages.strayText))
            return null
        }
        val (title, text) = if (answer is BrowserAnswer.Agreed) pages.doneTitle to pages.doneText else pages.refusedTitle to pages.refusedText
        if (returnUrl != null) {
            respond(socket, "302 Found", page(title, text, returnUrl), location = returnUrl)
        } else {
            respond(socket, "200 OK", page(title, text))
        }
        return answer
    }

    private fun answerIn(url: HttpUrl, state: String): BrowserAnswer? {
        val given = url.queryParameter("state") ?: return null
        if (!MessageDigest.isEqual(given.toByteArray(), state.toByteArray())) return null
        val error = url.queryParameter("error")
        val code = url.queryParameter("code")
        return when {
            !error.isNullOrEmpty() -> BrowserAnswer.Refused(error.take(MAX_ERROR))
            !code.isNullOrEmpty() -> BrowserAnswer.Agreed(code)
            else -> null
        }
    }

    /**
     * The request's first line and its headers, read to their end: answering before the browser has finished speaking can make
     * it drop the answer. Null when nothing readable came (a connection opened ahead of time, noise, too much).
     */
    private fun readHead(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(2048)
        // A browser sends its request in one go: whoever is still dribbling it out after a few seconds is not one.
        val deadline = System.nanoTime() + READ_TIMEOUT_MS * 2_000_000L
        while (bytes.size() <= MAX_HEAD && System.nanoTime() < deadline) {
            val read =
                try {
                    input.read(buffer)
                } catch (_: SocketTimeoutException) {
                    return null
                }
            if (read < 0) return null
            bytes.write(buffer, 0, read)
            val text = bytes.toString(Charsets.ISO_8859_1.name())
            if (text.contains("\r\n\r\n")) return text
        }
        return null
    }

    private fun respond(socket: Socket, status: String, body: String, location: String? = null) {
        val content = body.toByteArray(Charsets.UTF_8)
        val head =
            buildString {
                append("HTTP/1.1 ").append(status).append("\r\n")
                if (location != null) append("Location: ").append(location).append("\r\n")
                append("Content-Type: text/html; charset=utf-8\r\n")
                append("Content-Length: ").append(content.size).append("\r\n")
                append("Cache-Control: no-store\r\n")
                append("Referrer-Policy: no-referrer\r\n")
                append("X-Content-Type-Options: nosniff\r\n")
                append("Connection: close\r\n\r\n")
            }
        val output = socket.getOutputStream()
        output.write(head.toByteArray(Charsets.UTF_8))
        output.write(content)
        output.flush()
    }

    private fun page(title: String, text: String, link: String? = null): String =
        buildString {
            append("<!doctype html><html lang=\"fr\"><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            append("<meta name=\"color-scheme\" content=\"light dark\">")
            append("<title>").append(escaped(title)).append("</title>")
            append("<style>body{font-family:system-ui,sans-serif;line-height:1.5;margin:0;padding:1.5rem}")
            append("main{max-width:30rem;margin:12vh auto 0}h1{font-size:1.4rem}")
            append("a{display:inline-block;margin-top:1rem;padding:.75rem 1.25rem;border:1px solid;border-radius:2rem;color:inherit;text-decoration:none}</style>")
            append("</head><body><main><h1>").append(escaped(title)).append("</h1><p>").append(escaped(text)).append("</p>")
            if (link != null) append("<a href=\"").append(escaped(link)).append("\">").append(escaped(pages.back)).append("</a>")
            append("</main></body></html>")
        }

    private fun escaped(text: String): String =
        buildString(text.length + 16) {
            for (c in text) {
                when (c) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(c)
                }
            }
        }

    override fun close() {
        closed = true
        quietly { server.close() }
        for (socket in synchronized(open) { open.toList() }) quietly { socket.close() }
    }

    private inline fun quietly(action: () -> Unit) {
        try {
            action()
        } catch (_: IOException) {
            // Closing something that is already closed, or that the other side left: nothing to do about it.
        }
    }

    private companion object {
        const val BACKLOG = 16
        const val MAX_OPEN = 16
        const val MAX_ACCEPT_FAILURES = 20
        const val ACCEPT_RETRY_MS = 50L
        const val READ_TIMEOUT_MS = 5_000
        const val MAX_HEAD = 16 * 1024
        const val MAX_ERROR = 100
    }
}
