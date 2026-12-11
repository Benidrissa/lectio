package io.github.benidrissa.lectio.sync

import io.github.benidrissa.lectio.model.SyncProblem
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/** The sign-in by code, against a local server that answers as Google's does. */
class GoogleAuthTest {
    private val server = MockWebServer()
    private val client = GoogleClient("123-abc.apps.googleusercontent.com", "le-code-secret")
    private lateinit var auth: GoogleAuth

    @Before
    fun start() {
        server.start()
        auth =
            GoogleAuth(
                http = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build(),
                deviceCodeUrl = server.url("/device/code").toString(),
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

    @Test
    fun aCodeIsAskedForTheOnePermissionOfTheFilesTheAppCreated() = runBlocking {
        server.enqueue(
            json("""{"device_code":"appareil-1","user_code":"GQVQ-JKEC","verification_url":"https://www.google.com/device","expires_in":1800,"interval":5}"""),
        )
        val code = auth.requestCode(client)
        assertEquals(DeviceCode("appareil-1", "GQVQ-JKEC", "https://www.google.com/device", 1800, 5), code)
        val sent = form()
        assertEquals(client.id, sent["client_id"])
        // Only the files the app itself created: nothing else of the Drive, and no identity.
        assertEquals("https://www.googleapis.com/auth/drive.file", sent["scope"])
        assertNull(sent["client_secret"])
    }

    @Test
    fun whileThePersonHasNotAnsweredTheAppIsToldToWait() = runBlocking {
        server.enqueue(json("""{"error":"authorization_pending","error_description":"Precondition Required"}""", 428))
        assertSame(Poll.Pending, auth.poll(client, "appareil-1"))
        val sent = form()
        assertEquals("urn:ietf:params:oauth:grant-type:device_code", sent["grant_type"])
        assertEquals("appareil-1", sent["device_code"])
        assertEquals(client.id, sent["client_id"])
        assertEquals(client.secret, sent["client_secret"])

        server.enqueue(json("""{"error":"slow_down"}""", 403))
        assertSame(Poll.SlowDown, auth.poll(client, "appareil-1"))
        // Asked too often, said another way: the code is not thrown away for it.
        server.enqueue(json("""{"error":"rate_limit_exceeded"}""", 403))
        assertSame(Poll.SlowDown, auth.poll(client, "appareil-1"))
        server.enqueue(json("""{"error":"access_denied"}""", 403))
        assertSame(Poll.Denied, auth.poll(client, "appareil-1"))
        server.enqueue(json("""{"error":"expired_token"}""", 400))
        assertSame(Poll.Expired, auth.poll(client, "appareil-1"))
    }

    @Test
    fun onceThePersonAgreedTheAuthorisationArrives() = runBlocking {
        server.enqueue(
            json("""{"access_token":"acces-1","expires_in":3599,"refresh_token":"durable-1","scope":"https://www.googleapis.com/auth/drive.file","token_type":"Bearer"}"""),
        )
        val granted = auth.poll(client, "appareil-1") as Poll.Granted
        assertEquals("acces-1", granted.accessToken)
        assertEquals(3599L, granted.expiresInSeconds)
        assertEquals("durable-1", granted.refreshToken)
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
        server.enqueue(json("""{"error":"invalid_client","error_description":"The OAuth client was not found."}""", 401))
        assertEquals(SyncProblem.BAD_CLIENT, problemOf { auth.requestCode(client) })
        // The right identifier with the wrong secret is only found out when the code is exchanged.
        server.enqueue(json("""{"error":"invalid_client","error_description":"Unauthorized"}""", 401))
        assertEquals(SyncProblem.BAD_CLIENT, problemOf { auth.poll(client, "appareil-1") })
    }

    @Test
    fun aServiceThatStumblesOrCannotBeReachedIsWorthAnotherTry() {
        server.enqueue(json("""{"error":"internal_failure"}""", 503))
        assertEquals(SyncProblem.OFFLINE, problemOf { auth.refresh(client, "durable-1") })
        server.enqueue(MockResponse().setResponseCode(500).setBody("<html>pas du JSON</html>"))
        assertEquals(SyncProblem.OFFLINE, problemOf { auth.requestCode(client) })
        server.shutdown()
        assertEquals(SyncProblem.OFFLINE, problemOf { auth.requestCode(client) })
    }
}
