package io.github.benidrissa.lectio.sync

import io.github.benidrissa.lectio.model.SyncProblem
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

/** The sign-in in the browser, against a local server that answers as Google's does. */
class GoogleAuthTest {
    private val server = MockWebServer()
    private val client = GoogleClient("123-abc.apps.googleusercontent.com", "le-code-secret")
    private val redirect = "http://127.0.0.1:43210"
    private lateinit var auth: GoogleAuth

    @Before
    fun start() {
        server.start()
        auth =
            GoogleAuth(
                http = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build(),
                tokenUrl = server.url("/token").toString(),
            )
    }

    @After
    fun stop() {
        server.shutdown()
    }

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun form(): Map<String, String> {
        val request = server.takeRequest(2, TimeUnit.SECONDS) ?: error("no request was sent")
        return request.body.readUtf8().split('&').associate {
            val (name, value) = it.split('=', limit = 2)
            name to java.net.URLDecoder.decode(value, "UTF-8")
        }
    }

    private fun problemOf(block: suspend () -> Unit): SyncProblem =
        try {
            runBlocking { block() }
            throw AssertionError("expected a failure")
        } catch (e: AuthException) {
            e.problem
        }

    private val granted =
        """{"access_token":"acces-1","expires_in":3599,"refresh_token":"durable-1","scope":"https://www.googleapis.com/auth/drive.file","token_type":"Bearer"}"""

    @Test
    fun googlesPageIsAskedForTheOnePermissionOfTheFilesTheAppCreated() {
        val request = auth.request(client, redirect, "lectrice@example.org")
        val page = request.url.toHttpUrl()
        assertEquals("accounts.google.com", page.host)
        assertTrue(page.isHttps)
        assertEquals("/o/oauth2/v2/auth", page.encodedPath)
        assertEquals(client.id, page.queryParameter("client_id"))
        assertEquals("code", page.queryParameter("response_type"))
        assertEquals(redirect, page.queryParameter("redirect_uri"))
        assertEquals(redirect, request.redirectUri)
        // Only the files the app itself created: nothing else of the Drive, and no identity.
        assertEquals("https://www.googleapis.com/auth/drive.file", page.queryParameter("scope"))
        // An authorisation that lasts, asked for each time.
        assertEquals("offline", page.queryParameter("access_type"))
        assertEquals("consent", page.queryParameter("prompt"))
        // The page opens on the account the person named.
        assertEquals("lectrice@example.org", page.queryParameter("login_hint"))
        assertEquals(request.state, page.queryParameter("state"))
        // The secret of the client never goes through the browser, nor does the proof that is kept for the exchange.
        assertFalse(request.url, request.url.contains(client.secret))
        assertFalse(request.url, request.url.contains(request.verifier))
    }

    @Test
    fun thePageCarriesTheFingerprintOfAProofThatStaysOnThePhone() {
        val request = auth.request(client, redirect, null)
        val page = request.url.toHttpUrl()
        assertEquals("S256", page.queryParameter("code_challenge_method"))
        val expected = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(request.verifier.toByteArray(Charsets.US_ASCII)))
        assertEquals(expected, page.queryParameter("code_challenge"))
        // Within what the rule allows (43 to 128 characters, letters, digits, "-" and "_").
        assertTrue(request.verifier, Regex("[A-Za-z0-9_-]{43,128}").matches(request.verifier))
        assertTrue(request.state, Regex("[A-Za-z0-9_-]{22,}").matches(request.state))
    }

    @Test
    fun eachLinkingHasItsOwnProofAndItsOwnMark() {
        val first = auth.request(client, redirect, null)
        val second = auth.request(client, redirect, null)
        assertNotEquals(first.state, second.state)
        assertNotEquals(first.verifier, second.verifier)
    }

    @Test
    fun withoutAnAddressGoogleAsksWhichAccount() {
        assertNull(auth.request(client, redirect, null).url.toHttpUrl().queryParameter("login_hint"))
        assertNull(auth.request(client, redirect, "   ").url.toHttpUrl().queryParameter("login_hint"))
        // What was typed is passed on as it is, without the spaces around it: an address with a "+" stays one.
        assertEquals("prenom+lecture@example.org", auth.request(client, redirect, " prenom+lecture@example.org ").url.toHttpUrl().queryParameter("login_hint"))
    }

    @Test
    fun theCodeIsExchangedWithTheProofAndTheSameReturnAddress() = runBlocking {
        server.enqueue(json(granted))
        val request = auth.request(client, redirect, null)
        val access = auth.exchange(client, request, "4/le-code")
        assertEquals("acces-1", access.accessToken)
        assertEquals(3599L, access.expiresInSeconds)
        assertEquals("durable-1", access.refreshToken)
        val sent = form()
        assertEquals("authorization_code", sent["grant_type"])
        assertEquals("4/le-code", sent["code"])
        assertEquals(request.verifier, sent["code_verifier"])
        assertEquals(redirect, sent["redirect_uri"])
        assertEquals(client.id, sent["client_id"])
        assertEquals(client.secret, sent["client_secret"])
    }

    @Test
    fun anAgreementWithoutTheAccessToDriveIsARefusal() {
        // Google's page lets the person continue with the box of the Drive access left unticked.
        server.enqueue(json("""{"access_token":"acces-1","expires_in":3599,"refresh_token":"durable-1","scope":"openid","token_type":"Bearer"}"""))
        assertEquals(SyncProblem.DENIED, problemOf { auth.exchange(client, auth.request(client, redirect, null), "4/le-code") })
        // Several permissions in the answer, ours among them: it is an agreement.
        server.enqueue(
            json("""{"access_token":"acces-1","expires_in":3599,"refresh_token":"durable-1","scope":"openid https://www.googleapis.com/auth/drive.file","token_type":"Bearer"}"""),
        )
        assertEquals("acces-1", runBlocking { auth.exchange(client, auth.request(client, redirect, null), "4/le-code") }.accessToken)
    }

    @Test
    fun aCodeThatGoogleDoesNotTakeIsAPlainFailure() {
        // Too old, already used, or refused for a reason Google keeps to itself: not "no answer in time", the answer came.
        server.enqueue(json("""{"error":"invalid_grant","error_description":"Bad Request"}""", 400))
        assertEquals(SyncProblem.FAILED, problemOf { auth.exchange(client, auth.request(client, redirect, null), "4/le-code") })
    }

    @Test
    fun theAccessIsRenewedFromTheSavedAuthorisation() = runBlocking {
        server.enqueue(json("""{"access_token":"acces-2","expires_in":3599,"scope":"https://www.googleapis.com/auth/drive.file","token_type":"Bearer"}"""))
        val renewed = auth.refresh(client, "durable-1")
        assertEquals("acces-2", renewed.token)
        val sent = form()
        assertEquals("refresh_token", sent["grant_type"])
        assertEquals("durable-1", sent["refresh_token"])
        assertEquals(client.secret, sent["client_secret"])
    }

    @Test
    fun anAuthorisationThatGoogleNoLongerAcceptsMeansLinkingAgain() {
        server.enqueue(json("""{"error":"invalid_grant","error_description":"Token has been expired or revoked."}""", 400))
        assertEquals(SyncProblem.SIGNED_OUT, problemOf { auth.refresh(client, "durable-1") })
    }

    @Test
    fun aClientThatGoogleDoesNotKnowIsSaidSo() {
        val request = auth.request(client, redirect, null)
        // The right identifier with the wrong secret is only found out when the code is exchanged.
        server.enqueue(json("""{"error":"invalid_client","error_description":"Unauthorized"}""", 401))
        assertEquals(SyncProblem.BAD_CLIENT, problemOf { auth.exchange(client, request, "4/le-code") })
        // A client of a kind that may not use this return address.
        server.enqueue(json("""{"error":"redirect_uri_mismatch","error_description":"Bad Request"}""", 400))
        assertEquals(SyncProblem.BAD_CLIENT, problemOf { auth.exchange(client, request, "4/le-code") })
        server.enqueue(json("""{"error":"unauthorized_client"}""", 401))
        assertEquals(SyncProblem.BAD_CLIENT, problemOf { auth.refresh(client, "durable-1") })
    }

    @Test
    fun aServiceThatStumblesOrCannotBeReachedIsWorthAnotherTry() {
        val request = auth.request(client, redirect, null)
        server.enqueue(json("""{"error":"internal_failure"}""", 503))
        assertEquals(SyncProblem.OFFLINE, problemOf { auth.refresh(client, "durable-1") })
        server.enqueue(MockResponse().setResponseCode(500).setBody("<html>pas du JSON</html>"))
        assertEquals(SyncProblem.OFFLINE, problemOf { auth.exchange(client, request, "4/le-code") })
        server.shutdown()
        assertEquals(SyncProblem.OFFLINE, problemOf { auth.exchange(client, request, "4/le-code") })
    }
}
