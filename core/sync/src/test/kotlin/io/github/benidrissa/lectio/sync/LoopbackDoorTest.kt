package io.github.benidrissa.lectio.sync

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.Socket
import java.util.concurrent.TimeUnit

/** The address on the phone that Google's page sends the browser back to, with a plain HTTP client playing the browser. */
class LoopbackDoorTest {
    private val pages =
        ReturnPages(
            doneTitle = "Votre accord est bien arrivé",
            doneText = "Lectio termine la connexion.",
            refusedTitle = "L'accès n'a pas été accordé",
            refusedText = "Rien n'a été synchronisé.",
            strayTitle = "Cette page n'attend rien",
            strayText = "Cette adresse ne sert qu'à Lectio.",
            back = "Revenir à Lectio",
        )
    private val browser = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false).readTimeout(4, TimeUnit.SECONDS).build()
    private val doors = ArrayList<LoopbackDoor>()

    @After
    fun close() {
        doors.forEach { it.close() }
    }

    private fun door(returnUrl: String? = null, pages: ReturnPages = this.pages) = LoopbackDoor(pages, returnUrl).also { doors += it }

    private class Page(val status: Int, val location: String?, val cache: String?, val body: String)

    private fun visit(url: String): Page {
        val request = Request.Builder().url(url).build()
        return browser.newCall(request).execute().use { Page(it.code, it.header("Location"), it.header("Cache-Control"), it.body.string()) }
    }

    /**
     * Sends [text] as it is and returns whatever comes back until the other side closes. A door that shuts on a visitor who is
     * still speaking may do so abruptly: that is an empty answer too.
     */
    private fun raw(door: LoopbackDoor, text: String): String =
        Socket("127.0.0.1", door.redirectUri.substringAfterLast(':').toInt()).use { socket ->
            socket.soTimeout = 8_000
            try {
                socket.getOutputStream().apply {
                    write(text.toByteArray(Charsets.ISO_8859_1))
                    flush()
                }
                socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            } catch (_: java.net.SocketException) {
                ""
            }
        }

    private suspend fun Deferred<BrowserAnswer>.soon(): BrowserAnswer = withTimeout(5_000) { await() }

    @Test
    fun theDoorOpensOnThePhoneItselfAndNowhereElse() {
        val door = door()
        assertTrue(door.redirectUri, Regex("http://127\\.0\\.0\\.1:[1-9][0-9]{0,4}").matches(door.redirectUri))
        // Not only in what it says: nothing outside the phone can reach it.
        assertTrue(door.address.toString(), door.address.isLoopbackAddress)
        assertFalse(door.address.isAnyLocalAddress)
    }

    @Test
    fun theAnswerThatCarriesTheMarkIsTakenAndTheDoorCloses() = runBlocking {
        val door = door()
        val waiting = async(Dispatchers.Default) { door.await("la-marque") }
        val page = visit(door.redirectUri + "/?state=la-marque&code=4%2Fle-code&scope=https%3A%2F%2Fwww.googleapis.com%2Fauth%2Fdrive.file")
        assertEquals(200, page.status)
        assertTrue(page.body, page.body.contains("Votre accord est bien arrivé"))
        assertEquals("no-store", page.cache)
        val answer = waiting.soon() as BrowserAnswer.Agreed
        assertEquals("4/le-code", answer.code)
        // Nothing listens any more.
        try {
            visit(door.redirectUri + "/?state=la-marque&code=encore")
            throw AssertionError("the door was still open")
        } catch (_: IOException) {
            // as it should
        }
    }

    @Test
    fun withAnAddressThatOpensTheAppTheBrowserIsSentOnToIt() = runBlocking {
        val door = door(returnUrl = "io.github.benidrissa.lectio:/connexion")
        val waiting = async(Dispatchers.Default) { door.await("la-marque") }
        val page = visit(door.redirectUri + "/?state=la-marque&code=4%2Fle-code")
        assertEquals(302, page.status)
        assertEquals("io.github.benidrissa.lectio:/connexion", page.location)
        // A browser that does not follow shows the way back as a link.
        assertTrue(page.body, page.body.contains("href=\"io.github.benidrissa.lectio:/connexion\""))
        assertTrue(page.body, page.body.contains("Revenir à Lectio"))
        assertTrue(waiting.soon() is BrowserAnswer.Agreed)
    }

    @Test
    fun aRefusalComesBackAsARefusal() = runBlocking {
        val door = door(returnUrl = "io.github.benidrissa.lectio:/connexion")
        val waiting = async(Dispatchers.Default) { door.await("la-marque") }
        val page = visit(door.redirectUri + "/?error=access_denied&state=la-marque")
        assertEquals(302, page.status)
        assertTrue(page.body, page.body.contains("L&#39;accès n&#39;a pas été accordé"))
        assertEquals("access_denied", (waiting.soon() as BrowserAnswer.Refused).error)
    }

    @Test
    fun whatDoesNotCarryTheMarkIsToldThatNothingIsWaitedForAndTheWaitGoesOn() = runBlocking {
        val door = door()
        val waiting = async(Dispatchers.Default) { door.await("la-marque") }
        // The browser's own request for an icon, a guess at the mark, no mark at all, a mark with nothing else, another method.
        assertEquals(404, visit(door.redirectUri + "/favicon.ico").status)
        assertEquals(404, visit(door.redirectUri + "/?state=une-autre&code=4%2Fvole").status)
        assertEquals(404, visit(door.redirectUri + "/?code=4%2Fvole").status)
        assertEquals(404, visit(door.redirectUri + "/?state=la-marque").status)
        assertEquals(404, visit(door.redirectUri + "/?state=la-marque&code=").status)
        // Another method, even with the right mark. (Sent without a body: the door answers before reading one.)
        val posted = raw(door, "POST /?state=la-marque&code=4%2Fle-code HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 0\r\n\r\n")
        assertTrue(posted, posted.startsWith("HTTP/1.1 405 "))
        val stray = visit(door.redirectUri + "/")
        assertTrue(stray.body, stray.body.contains("Cette page n&#39;attend rien"))
        delay(100)
        assertFalse(waiting.isCompleted)

        assertEquals(200, visit(door.redirectUri + "/?state=la-marque&code=4%2Fle-bon").status)
        assertEquals("4/le-bon", (waiting.soon() as BrowserAnswer.Agreed).code)
    }

    @Test
    fun aConnectionThatSaysNothingDoesNotHoldTheAnswerBack() = runBlocking {
        val door = door()
        val waiting = async(Dispatchers.Default) { door.await("la-marque") }
        // A browser opens connections ahead of time and may leave them unused.
        val silent = List(3) { Socket("127.0.0.1", door.redirectUri.substringAfterLast(':').toInt()) }
        try {
            val started = System.nanoTime()
            assertEquals(200, visit(door.redirectUri + "/?state=la-marque&code=4%2Fle-code").status)
            assertTrue(waiting.soon() is BrowserAnswer.Agreed)
            assertTrue("the answer waited behind a silent connection", (System.nanoTime() - started) / 1_000_000 < 3_000)
        } finally {
            silent.forEach { it.close() }
        }
    }

    @Test
    fun whatIsNotARequestIsTurnedAwayAndTheWaitGoesOn() = runBlocking {
        val door = door()
        val waiting = async(Dispatchers.Default) { door.await("la-marque") }
        assertTrue(raw(door, "n'importe quoi\r\n\r\n").startsWith("HTTP/1.1 400 "))
        // Far more than a browser ever sends before its blank line: the connection is closed without an answer.
        assertEquals("", raw(door, "GET /?state=la-marque&code=x HTTP/1.1\r\nX-Remplissage: " + "a".repeat(40_000)))
        assertFalse(waiting.isCompleted)
        // An address given whole, as some proxies do.
        val answered = raw(door, "GET http://127.0.0.1/?state=la-marque&code=4%2Fle-code HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
        assertTrue(answered, answered.startsWith("HTTP/1.1 200 "))
        assertTrue(answered, answered.contains("Content-Type: text/html; charset=utf-8"))
        assertTrue(waiting.soon() is BrowserAnswer.Agreed)
    }

    @Test
    fun whenEveryPlaceIsTakenByConnectionsThatSayNothingTheBrowserStillGetsIn() = runBlocking {
        val door = door()
        val waiting = async(Dispatchers.Default) { door.await("la-marque") }
        // Something on the phone holds more connections than the door reads at once.
        val silent = List(40) { Socket("127.0.0.1", door.redirectUri.substringAfterLast(':').toInt()) }
        try {
            assertEquals(200, visit(door.redirectUri + "/?state=la-marque&code=4%2Fle-code").status)
            assertTrue(waiting.soon() is BrowserAnswer.Agreed)
        } finally {
            silent.forEach { it.close() }
        }
    }

    @Test
    fun givingUpClosesTheDoor() = runBlocking {
        val door = door()
        // Started on the spot: when this line returns, the door is listening.
        val waiting = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { door.await("la-marque") }
        withTimeout(5_000) { waiting.cancelAndJoin() }
        try {
            visit(door.redirectUri + "/?state=la-marque&code=4%2Fle-code")
            throw AssertionError("the door was still open")
        } catch (_: IOException) {
            // as it should
        }
    }

    @Test
    fun aDoorClosedFromOutsideEndsTheRequestsStillBeingRead() = runBlocking {
        val door = door()
        val waiting = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { door.await("la-marque") }
        val silent = Socket("127.0.0.1", door.redirectUri.substringAfterLast(':').toInt())
        // Connections are taken in one after the other: once this one is answered, the silent one before it is being read.
        assertEquals(404, visit(door.redirectUri + "/favicon.ico").status)
        // Nothing is left running behind: the wait ends at once, not when the silent connection times out.
        withTimeout(2_000) { waiting.cancelAndJoin() }
        silent.close()
    }

    @Test
    fun aReturnAddressThatCouldSmuggleAHeaderIsNotUsed() = runBlocking {
        val door = door(returnUrl = "lectio:/x\r\nSet-Cookie: a=b")
        val waiting = async(Dispatchers.Default) { door.await("la-marque") }
        val page = visit(door.redirectUri + "/?state=la-marque&code=4%2Fle-code")
        assertEquals(200, page.status)
        assertNull(page.location)
        assertTrue(waiting.soon() is BrowserAnswer.Agreed)
    }

    @Test
    fun thePagesShowTheirWordsAsWordsNeverAsMarkup() = runBlocking {
        val door = door(pages = ReturnPages("<b>Fait</b> & \"dit\"", "texte", "refus", "texte", "rien", "texte", "retour"))
        val waiting = async(Dispatchers.Default) { door.await("la-marque") }
        val page = visit(door.redirectUri + "/?state=la-marque&code=4%2Fle-code")
        assertTrue(page.body, page.body.contains("&lt;b&gt;Fait&lt;/b&gt; &amp; &quot;dit&quot;"))
        assertFalse(page.body, page.body.contains("<b>"))
        // Nothing of what the browser sent is ever written back into the page.
        assertFalse(page.body, page.body.contains("le-code"))
        waiting.soon()
        Unit
    }
}
