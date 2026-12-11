package io.github.benidrissa.lectio.sync

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.SyncAccount
import io.github.benidrissa.lectio.model.SyncProblem
import io.github.benidrissa.lectio.model.SyncState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Linking an account, running passes and what the screen is told, with Google's sign-in played by a local server. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class LectioSyncTest : SyncTestBase() {
    private val server = MockWebServer()
    private val scopes = ArrayList<CoroutineScope>()
    private val preferences = "sync_test_" + System.nanoTime()
    private val box = SoftwareBox()
    private lateinit var phone: Device

    @Before
    fun start() {
        server.start()
        phone = device("phone")
    }

    @After
    fun stop() {
        scopes.forEach { it.cancel() }
        server.shutdown()
    }

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private val grantedAnswer =
        """{"access_token":"acces-1","expires_in":3599,"refresh_token":"durable-1","scope":"https://www.googleapis.com/auth/drive.file","token_type":"Bearer"}"""
    private val browser = OkHttpClient.Builder().followRedirects(false).readTimeout(5, TimeUnit.SECONDS).build()

    /** What the phone's browser does once the person has answered on Google's page: it goes to the address the page names. */
    private suspend fun comeBack(linking: SyncState, answer: String = "code=4%2Fle-code"): Int =
        withContext(Dispatchers.IO) {
            val page = linking.linking!!.url.toHttpUrl()
            val back = page.queryParameter("redirect_uri") + "/?" + answer + "&state=" + page.queryParameter("state")
            browser.newCall(Request.Builder().url(back).build()).execute().use { it.code }
        }

    /** The form the app sent to Google to exchange the code, or to renew the access. */
    private fun sentForm(): Map<String, String> {
        val request = server.takeRequest(2, TimeUnit.SECONDS) ?: error("nothing was sent to Google")
        return request.body.readUtf8().split('&').associate {
            val (name, value) = it.split('=', limit = 2)
            name to java.net.URLDecoder.decode(value, "UTF-8")
        }
    }

    /** The service as the app builds it, over the phone's storage, the folder in memory and the local sign-in server. */
    private fun service(
        builtIn: GoogleClient? = null,
        unmetered: Boolean = true,
        box: SecretBox = this.box,
        /** True: the folder asks for the account's access before it answers, as Drive does. */
        needsAccess: Boolean = false,
        answerTimeoutMs: Long = 60_000,
        returnUrl: String? = null,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): LectioSync {
        val secrets = SyncSecrets(context.getSharedPreferences(preferences, Context.MODE_PRIVATE), box)
        val auth =
            GoogleAuth(
                http = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build(),
                tokenUrl = server.url("/token").toString(),
            )
        val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val session = GoogleSession(auth, secrets) { now }
        val folder = remote
        val store =
            if (!needsAccess) {
                folder
            } else {
                object : RemoteStore by folder {
                    override suspend fun account(): SyncAccount {
                        session.token(refresh = false)
                        return folder.account()
                    }
                }
            }
        val texts = SyncTexts.from(context)
        return LectioSync(
            data = { phone.data },
            secrets = secrets,
            auth = auth,
            session = session,
            remote = store,
            ledgers = phone.ledgers,
            workDirectory = File(phone.directory, "sync-work"),
            texts = texts,
            builtIn = builtIn,
            unmetered = { unmetered },
            clock = { now },
            deviceName = "téléphone de test",
            scope = scope,
            door = { LoopbackDoor(texts.pages, returnUrl) },
            answerTimeoutMs = answerTimeoutMs,
        )
    }

    private suspend fun LectioSync.await(what: String, condition: (SyncState) -> Boolean): SyncState =
        try {
            withTimeout(10_000) { state.first(condition) }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("never $what: ${state.value}", e)
        }

    /** Starts a linking with identifiers typed by the person, and waits for Google's page to be ready to open. */
    private suspend fun LectioSync.sentToGoogle(email: String? = null): SyncState {
        connect(email, "123-abc.apps.googleusercontent.com", "le-code-secret")
        return await("sent to Google's page") { it.linking != null }
    }

    /** Links the account and waits for the first pass. */
    private suspend fun LectioSync.linked(): SyncState {
        server.enqueue(json(grantedAnswer))
        comeBack(sentToGoogle())
        return await("synchronised") { it.account != null && it.lastReport != null && it.progress == null }
    }

    @Test
    fun linkingOpensGooglesPageThenShowsTheAccountAndSendsTheLibraryAtOnce() = runBlocking {
        phone.add("Un livre")
        val sync = service()
        assertTrue(sync.await("loaded") { it.loaded }.account == null)
        assertFalse(sync.state.value.hasClient)

        sync.connect("  lectrice@example.org ", "  123-abc.apps.googleusercontent.com ", " le-code-secret ")
        val waiting = sync.await("sent to Google's page") { it.linking != null }
        val page = waiting.linking!!.url.toHttpUrl()
        assertEquals("accounts.google.com", page.host)
        // What was typed went to Google without the spaces around it, and the page opens on the account that was named.
        assertEquals("123-abc.apps.googleusercontent.com", page.queryParameter("client_id"))
        assertEquals("lectrice@example.org", page.queryParameter("login_hint"))
        assertTrue(page.queryParameter("redirect_uri")!!.startsWith("http://127.0.0.1:"))
        assertFalse(waiting.linking!!.answered)
        assertFalse(waiting.starting)
        assertNull(waiting.account)
        // Nothing has left the phone while the person has not agreed: Google has not been asked anything, the folder neither.
        assertEquals(0, server.requestCount)
        assertEquals(emptyList<String>(), remote.writes)

        server.enqueue(json(grantedAnswer))
        assertEquals(200, comeBack(waiting))
        val done = sync.await("synchronised") { it.account != null && it.lastReport != null && it.progress == null }
        assertEquals(SyncAccount("lectrice@example.org", "Une lectrice"), done.account)
        assertNull(done.linking)
        assertNull(done.failure)
        assertEquals(1, done.lastReport!!.sent)
        assertNotNull(remote.all().firstOrNull { it.kind == RemoteKind.BOOK })

        // The code the browser brought back was exchanged with the proof kept on the phone, and the same return address.
        val sent = sentForm()
        assertEquals("authorization_code", sent["grant_type"])
        assertEquals("4/le-code", sent["code"])
        assertEquals(page.queryParameter("redirect_uri"), sent["redirect_uri"])
        assertEquals("123-abc.apps.googleusercontent.com", sent["client_id"])
        assertEquals("le-code-secret", sent["client_secret"])
        assertTrue(sent["code_verifier"]!!.length >= 43)
    }

    @Test
    fun onceTheBrowserIsBackTheScreenSaysThatTheRestNeedsNothingFromThePerson() = runBlocking {
        val sync = service(returnUrl = "io.github.benidrissa.lectio:/connexion")
        val waiting = sync.sentToGoogle()
        // Google does not answer the exchange before the screen has been seen saying that the browser is back.
        val seen = CountDownLatch(1)
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    seen.await(10, TimeUnit.SECONDS)
                    return json(grantedAnswer)
                }
            }
        // With an address that opens the app, the browser is sent on to it.
        assertEquals(302, comeBack(waiting))
        val back = sync.await("told the answer arrived") { it.linking?.answered == true }
        assertNull(back.account)
        assertNull(back.failure)
        seen.countDown()
        assertNotNull(sync.await("linked") { it.account != null }.account)
    }

    @Test
    fun theAccountAndTheLastReportAreStillThereAfterTheAppIsClosed() = runBlocking {
        val first = service()
        val before = first.linked()

        val reopened = service()
        val after = reopened.await("loaded") { it.loaded }
        assertEquals(before.account, after.account)
        assertEquals(before.lastReport, after.lastReport)
        assertTrue(after.hasClient)
        // The authorisation itself is sealed: neither it nor the client's secret can be read off the preferences file.
        val stored = context.getSharedPreferences(preferences, Context.MODE_PRIVATE).all.values.joinToString(" ")
        assertFalse(stored, stored.contains("durable-1"))
        assertFalse(stored, stored.contains("le-code-secret"))
    }

    @Test
    fun aRefusalOnGooglesPageLinksNothing() = runBlocking {
        val sync = service()
        comeBack(sync.sentToGoogle(), answer = "error=access_denied")
        val state = sync.await("refused") { it.failure != null }
        assertEquals(SyncProblem.DENIED, state.failure!!.problem)
        assertEquals("Vous avez refusé l'accès sur la page de Google. Rien n'a été synchronisé.", state.failure!!.message)
        assertNull(state.account)
        assertNull(state.linking)
        assertEquals(emptyList<String>(), remote.writes)
        // Google was asked nothing more, and identifiers it has not checked yet are not kept.
        assertEquals(0, server.requestCount)
        assertFalse(state.hasClient)
    }

    @Test
    fun anAgreementThatLeavesTheDriveBoxUntickedIsARefusal() = runBlocking {
        val sync = service()
        server.enqueue(json("""{"access_token":"acces-1","expires_in":3599,"refresh_token":"durable-1","scope":"openid","token_type":"Bearer"}"""))
        comeBack(sync.sentToGoogle())
        val state = sync.await("refused") { it.failure != null }
        assertEquals(SyncProblem.DENIED, state.failure!!.problem)
        assertNull(state.account)
        assertNull(service().await("loaded") { it.loaded }.account)
    }

    @Test
    fun anAnswerThatDoesNotComeInTimeIsSaidSoAndTheDoorCloses() = runBlocking {
        val sync = service(answerTimeoutMs = 1_500)
        val waiting = sync.sentToGoogle()
        val state = sync.await("timed out") { it.failure != null }
        assertEquals(SyncProblem.TIMED_OUT, state.failure!!.problem)
        assertEquals("La page de Google n'a pas donné de réponse à temps. Recommencez la connexion.", state.failure!!.message)
        assertNull(state.linking)
        // Too late: nobody listens any more, and nothing is linked.
        assertTrue(runCatching { comeBack(waiting) }.isFailure)
        assertNull(sync.state.value.account)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aCodeThatGoogleDoesNotTakeIsSaidInTheWordsOfALinking() = runBlocking {
        val sync = service()
        server.enqueue(json("""{"error":"invalid_grant","error_description":"Bad Request"}""", 400))
        comeBack(sync.sentToGoogle())
        val state = sync.await("told") { it.failure != null }
        assertEquals(SyncProblem.FAILED, state.failure!!.problem)
        // Not the sentence of a synchronisation that failed: nothing here is tried again by itself.
        assertEquals("La connexion à Google n'a pas abouti. Recommencez.", state.failure!!.message)
        assertNull(state.account)
        assertNull(state.linking)
        assertFalse(state.hasClient)
    }

    @Test
    fun anAnswerOfGoogleThatIsNeitherYesNorNoIsAFailedLinking() = runBlocking {
        val sync = service()
        comeBack(sync.sentToGoogle(), answer = "error=server_error")
        val state = sync.await("told") { it.failure != null }
        assertEquals(SyncProblem.FAILED, state.failure!!.problem)
        assertEquals("La connexion à Google n'a pas abouti. Recommencez.", state.failure!!.message)
        assertNull(state.linking)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aGoogleThatCannotBeReachedForTheExchangeIsSaidWithoutPromisingAnotherTry() = runBlocking {
        val sync = service()
        server.enqueue(json("""{"error":"internal_failure"}""", 503))
        comeBack(sync.sentToGoogle())
        val state = sync.await("told") { it.failure != null }
        assertEquals(SyncProblem.OFFLINE, state.failure!!.problem)
        assertEquals("Google est injoignable pour le moment. Vérifiez votre connexion à Internet, puis recommencez.", state.failure!!.message)
        assertNull(state.account)
    }

    @Test
    fun somethingElseOnThePhoneCannotAnswerInThePersonsPlace() = runBlocking {
        val sync = service()
        val waiting = sync.sentToGoogle()
        val door = waiting.linking!!.url.toHttpUrl().queryParameter("redirect_uri")
        // It knows the address, not the mark that left with the request.
        val status = withContext(Dispatchers.IO) { browser.newCall(Request.Builder().url("$door/?code=4%2Fvole&state=devine").build()).execute().use { it.code } }
        assertEquals(404, status)
        delay(200)
        assertNotNull(sync.state.value.linking)
        assertNull(sync.state.value.failure)
        assertEquals(0, server.requestCount)

        server.enqueue(json(grantedAnswer))
        comeBack(waiting)
        assertNotNull(sync.await("linked") { it.account != null }.account)
    }

    @Test
    fun withoutIdentifiersThePersonIsAskedForThem() = runBlocking {
        val sync = service()
        sync.connect("lectrice@example.org")
        val state = sync.await("told") { it.failure != null }
        assertEquals(SyncProblem.NOT_CONFIGURED, state.failure!!.problem)
        assertNull(state.linking)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun identifiersThatGoogleDoesNotKnowAreSaidSo() = runBlocking {
        val sync = service()
        server.enqueue(json("""{"error":"invalid_client"}""", 401))
        sync.connect(null, "n-importe-quoi", "faux")
        comeBack(sync.await("sent to Google's page") { it.linking != null })
        val state = sync.await("told") { it.failure != null }
        assertEquals(SyncProblem.BAD_CLIENT, state.failure!!.problem)
        assertTrue(state.failure!!.message, state.failure!!.message.contains("Application de bureau"))
        assertFalse(state.hasClient)
    }

    @Test
    fun aBuildThatCarriesItsOwnIdentifiersAsksForNone() = runBlocking {
        val sync = service(builtIn = GoogleClient("integre.apps.googleusercontent.com", "integre"))
        assertTrue(sync.state.value.builtInClient)
        server.enqueue(json(grantedAnswer))
        // The person only gives their address.
        sync.connect("lectrice@example.org")
        val waiting = sync.await("sent to Google's page") { it.linking != null }
        assertEquals("integre.apps.googleusercontent.com", waiting.linking!!.url.toHttpUrl().queryParameter("client_id"))
        comeBack(waiting)
        sync.await("linked") { it.account != null }
        assertEquals("integre", sentForm()["client_secret"])
    }

    @Test
    fun givingUpWhileGooglesPageWaitsLinksNothingAndClosesTheDoor() = runBlocking {
        val sync = service()
        val waiting = sync.sentToGoogle()
        sync.cancelConnect()
        val state = sync.await("back") { it.linking == null && !it.starting }
        assertNull(state.account)
        assertNull(state.failure)
        delay(200)
        // The page left open in the browser leads nowhere any more.
        assertTrue(runCatching { comeBack(waiting) }.isFailure)
        assertNull(sync.state.value.account)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun disconnectingForgetsTheAccountHereAndLeavesTheLibraryTheFolderAndTheOtherDevicesAlone() = runBlocking {
        val book = phone.add("Un livre")
        val sync = service()
        sync.linked()
        val before = server.requestCount

        sync.disconnect()
        val state = sync.state.value
        assertNull(state.account)
        assertNull(state.lastReport)
        assertEquals(listOf(book.id), phone.library().map { it.id })
        // Google is asked nothing: revoking the authorisation would unlink the person's other devices too.
        assertEquals(before, server.requestCount)
        assertNotNull(remote.bookOf(book.id))
        // Nothing is known of the folder any more, and nothing synchronises.
        assertEquals(Ledger(), phone.ledgers.load())
        remote.writes.clear()
        assertFalse(sync.syncOnce())
        assertEquals(emptyList<String>(), remote.writes)
        val reopened = service().await("loaded") { it.loaded }
        assertNull(reopened.account)
        // The identifiers the person typed are kept: linking again does not ask for them.
        assertTrue(reopened.hasClient)
    }

    @Test
    fun aDisconnectionThatWasAskedForGoesToItsEndEvenWhenTheScreenIsLeft() = runBlocking {
        val sync = service()
        sync.linked()
        // The page is left at the very moment the person touches "disconnect": its own work is cancelled.
        val page = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val asked = page.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { sync.disconnect() }
        page.cancel()
        asked.join()
        assertNull(sync.await("disconnected") { it.account == null }.account)
        assertNull(service().await("loaded") { it.loaded }.account)
    }

    @Test
    fun aPassThatWasWaitingForItsTurnDoesNotRunOnceThePersonHasDisconnected() = runBlocking {
        phone.add("Un livre")
        val sync = service(unmetered = false)
        sync.linked()
        sync.setWifiOnly(false)
        remote.writes.clear()

        // A pass is running (it is held while it lists the folder), and the background job's pass waits behind it.
        val holding = CompletableDeferred<Unit>()
        val reached = CompletableDeferred<Unit>()
        remote.beforeList = {
            reached.complete(Unit)
            holding.await()
        }
        val work = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        val running = work.launch { runCatching { sync.syncOnce() } }
        reached.await()
        var waitingResult: Result<Boolean>? = null
        val waiting = work.launch { waitingResult = runCatching { sync.syncOnce() } }
        delay(200)

        // The person disconnects. The running pass is stopped, and the one that waited must not start for that account.
        sync.disconnect()
        remote.beforeList = null
        running.join()
        waiting.join()
        assertEquals(Result.success(false), waitingResult)
        assertNull(sync.state.value.account)
        // The book was never sent: nothing was written after the person asked to leave.
        assertEquals(emptyList<String>(), remote.writes)
        assertNull(remote.all().firstOrNull { it.kind == RemoteKind.BOOK })
    }

    @Test
    fun givingUpALinkingAndStartingAnotherAtOnceShowsTheNewPage() = runBlocking {
        val sync = service()
        val first = sync.sentToGoogle()

        sync.cancelConnect()
        sync.connect(null, "123-abc.apps.googleusercontent.com", "le-code-secret")
        // The linking that was given up ends first; its last gestures do not erase the page of the new one.
        val state = sync.await("given the new page") { it.linking != null && it.linking!!.url != first.linking!!.url }
        assertFalse(state.starting)
        delay(200)
        assertEquals(state.linking, sync.state.value.linking)
        // The new page has its own mark and its own address: the old one cannot be answered any more. (Should the system have
        // given the new door the port of the old one, the old mark is simply not the one that is waited for.)
        assertTrue(runCatching { comeBack(first) }.getOrDefault(404) == 404)
        assertNull(sync.state.value.account)
        server.enqueue(json(grantedAnswer))
        comeBack(state)
        assertNotNull(sync.await("linked") { it.account != null }.account)
    }

    @Test
    fun changingOnesMindSeveralTimesInARowLeavesTheLastLinkingStanding() = runBlocking {
        val sync = service()
        sync.sentToGoogle()
        // Given up, started again, given up at once, started again: each linking waits for all those before it to have ended.
        sync.cancelConnect()
        sync.connect(null, "123-abc.apps.googleusercontent.com", "le-code-secret")
        sync.cancelConnect()
        sync.connect("lectrice@example.org", "123-abc.apps.googleusercontent.com", "le-code-secret")
        val last = sync.await("given the last page") { it.linking?.url?.contains("login_hint=lectrice") == true }
        delay(300)
        assertEquals(last.linking, sync.state.value.linking)
        assertFalse(sync.state.value.starting)
        server.enqueue(json(grantedAnswer))
        comeBack(last)
        assertNotNull(sync.await("linked") { it.account != null && it.lastReport != null }.account)
    }

    @Test
    fun aLinkingGivenUpBeforeItEvenStartedDoesNotLetTheNextOneOverlapTheOneBefore() = runBlocking {
        // A phone too busy to start anything for a moment: one thread for the whole service, held while the person taps.
        val thread = Executors.newSingleThreadExecutor()
        try {
            val sync = service(dispatcher = thread.asCoroutineDispatcher())
            sync.sentToGoogle()
            val busy = CountDownLatch(1)
            thread.execute { busy.await(10, TimeUnit.SECONDS) }
            // The first linking is given up but cannot tidy up yet; the second is given up before it has run a single line; the
            // third must still wait for the first to have put everything back, or the first wipes its page from the screen.
            sync.cancelConnect()
            sync.connect(null, "123-abc.apps.googleusercontent.com", "le-code-secret")
            sync.cancelConnect()
            sync.connect("lectrice@example.org", "123-abc.apps.googleusercontent.com", "le-code-secret")
            busy.countDown()

            val last = sync.await("given the last page") { it.linking?.url?.contains("login_hint=lectrice") == true }
            delay(500)
            assertEquals(last.linking, sync.state.value.linking)
            assertFalse(sync.state.value.starting)
            assertNull(sync.state.value.failure)
            server.enqueue(json(grantedAnswer))
            comeBack(last)
            assertNotNull(sync.await("linked") { it.account != null && it.lastReport != null }.account)
        } finally {
            thread.shutdownNow()
        }
    }

    @Test
    fun disconnectingRightAfterGivingUpALinkingWaitsForItToHavePutThingsBack() = runBlocking {
        val sync = service()
        sync.sentToGoogle()
        sync.cancelConnect()
        sync.disconnect()
        val state = sync.state.value
        assertNull(state.account)
        assertNull(state.linking)
        assertFalse(state.starting)
        // And the service is not left stuck: a new linking starts.
        assertNotNull(sync.sentToGoogle().linking)
    }

    @Test
    fun forgettingAnAuthorisationWhileTheKeyStorageIsBusyKeepsTheIdentifiersThePersonTyped() = runBlocking {
        val sync = service()
        sync.linked()
        // Google withdrew the authorisation, and the key storage is busy at the very moment the phone finds out.
        box.busy = true
        remote.failure = RemoteException(RemoteFailure.AUTH, "refusé")
        assertFalse(sync.syncOnce())
        assertNull(sync.state.value.account)

        box.busy = false
        remote.failure = null
        val reopened = service()
        val state = reopened.await("loaded") { it.loaded }
        assertNull(state.account)
        assertTrue(state.hasClient)
        // Linking again asks for nothing: the identifiers are still there.
        server.enqueue(json(grantedAnswer))
        reopened.connect()
        comeBack(reopened.await("sent to Google's page") { it.linking != null })
        assertNotNull(reopened.await("linked") { it.account != null && it.lastReport != null }.account)
    }

    @Test
    fun aKeyThatCanNoLongerSealAnythingIsMadeAgainWhenLinking() = runBlocking {
        box.broken = true
        val sync = service()
        val state = sync.linked()
        assertNotNull(state.account)
        assertEquals(1, box.resets)
        // What was sealed with the new key is read back.
        assertEquals(state.account, service().await("loaded") { it.loaded }.account)
    }

    @Test
    fun whenNothingCanBeSealedTheLinkingFailsAndTheScreenStopsSayingTheIdentifiersAreSaved() = runBlocking {
        box.sealingRefused = true
        val sync = service()
        server.enqueue(json(grantedAnswer))
        comeBack(sync.sentToGoogle())
        val state = sync.await("told") { it.failure != null }
        assertEquals(SyncProblem.FAILED, state.failure!!.problem)
        assertTrue(state.failure!!.message, state.failure!!.message.contains("de façon sûre"))
        assertNull(state.account)
        assertNull(state.linking)
        assertFalse(state.starting)
        // Nothing could be kept: the person will be asked for the identifiers again, and nothing was written in clear instead.
        assertFalse(state.hasClient)
        val stored = context.getSharedPreferences(preferences, Context.MODE_PRIVATE).all.values.joinToString(" ")
        assertFalse(stored, stored.contains("durable-1") || stored.contains("le-code-secret"))
        assertNull(service().await("loaded") { it.loaded }.account)
    }

    @Test
    fun aKeyStorageThatIsBusyDoesNotUnlinkTheAccount() = runBlocking {
        val first = service()
        val linked = first.linked()

        // The phone has just started: its key storage answers nothing for a while.
        box.busy = true
        val restarted = service(needsAccess = true)
        val shown = restarted.await("loaded") { it.loaded }
        assertEquals(linked.account, shown.account)
        assertTrue(shown.hasClient)
        assertFalse(restarted.syncOnce())
        val failed = restarted.state.value
        assertEquals(linked.account, failed.account)
        assertEquals(SyncProblem.FAILED, failed.failure!!.problem)

        // Once it answers again, everything is as it was: the authorisation and the identifiers were never thrown away.
        box.busy = false
        server.enqueue(json("""{"access_token":"acces-2","expires_in":3599,"token_type":"Bearer"}"""))
        assertTrue(restarted.syncOnce())
        // The access was renewed with the saved authorisation and the saved identifiers.
        var renewal = server.takeRequest().body.readUtf8()
        repeat(server.requestCount - 1) { renewal = server.takeRequest().body.readUtf8() }
        assertTrue(renewal, renewal.contains("refresh_token=durable-1") && renewal.contains("client_secret=le-code-secret"))
        assertNull(restarted.state.value.failure)
        assertEquals(linked.account, service().await("loaded") { it.loaded }.account)
    }

    @Test
    fun anAuthorisationSealedWithAKeyThatNoLongerExistsIsNoAccount() = runBlocking {
        service().linked()
        // The phone was restored from another one: what was sealed can never be opened here.
        val restored = service(box = SoftwareBox())
        val state = restored.await("loaded") { it.loaded }
        assertNull(state.account)
        assertFalse(state.hasClient)
        assertFalse(restored.syncOnce())
    }

    @Test
    fun whenTheAccountCannotBeAskedForNothingOfTheLinkingIsKept() = runBlocking {
        val sync = service()
        server.enqueue(json(grantedAnswer))
        remote.accountFailure = RemoteException(RemoteFailure.OFFLINE, "plus de réseau")
        comeBack(sync.sentToGoogle())
        val state = sync.await("told") { it.failure != null }
        assertEquals(SyncProblem.OFFLINE, state.failure!!.problem)
        assertTrue(state.failure!!.message, state.failure!!.message.startsWith("Google est injoignable pour le moment."))
        assertNull(state.account)
        assertNull(state.linking)
        // Google took the identifiers: the person will not have to type them again.
        assertTrue(state.hasClient)

        // A Drive that refuses the access it was just given is not "a saved authorisation that Google no longer accepts": nothing
        // is saved yet.
        remote.accountFailure = RemoteException(RemoteFailure.AUTH, "refusé")
        server.enqueue(json(grantedAnswer))
        sync.connect()
        comeBack(sync.await("sent to Google's page") { it.linking != null })
        val refused = sync.await("told again") { it.failure?.problem == SyncProblem.SIGNED_OUT }
        assertEquals("La connexion à Google n'a pas abouti. Recommencez.", refused.failure!!.message)
        assertNull(refused.account)

        // No authorisation was left behind for an account the screen does not show.
        remote.accountFailure = null
        val reopened = service()
        assertNull(reopened.await("loaded") { it.loaded }.account)
        assertFalse(reopened.syncOnce())
        assertEquals(emptyList<String>(), remote.writes)
        // The person tries again, and it works.
        server.enqueue(json(grantedAnswer))
        reopened.connect()
        comeBack(reopened.await("sent to Google's page") { it.linking != null })
        assertNotNull(reopened.await("linked") { it.account != null && it.lastReport != null }.account)
    }

    @Test
    fun anAuthorisationThatGoogleWithdrewUnlinksTheAccountAndSaysWhy() = runBlocking {
        val book = phone.add("Un livre")
        val sync = service()
        sync.linked()

        remote.failure = RemoteException(RemoteFailure.AUTH, "refusé")
        assertFalse(sync.syncOnce())
        val state = sync.state.value
        assertNull(state.account)
        assertEquals(SyncProblem.SIGNED_OUT, state.failure!!.problem)
        assertTrue(state.failure!!.message, state.failure!!.message.contains("votre bibliothèque est intacte"))
        assertEquals(listOf(book.id), phone.library().map { it.id })
        assertNull(service().await("loaded") { it.loaded }.account)
    }

    @Test
    fun aNetworkFailureKeepsTheAccountAndTheNextPassClearsTheMessage() = runBlocking {
        val sync = service()
        val linked = sync.linked()

        remote.failure = RemoteException(RemoteFailure.OFFLINE, "plus de réseau")
        assertFalse(sync.syncOnce())
        val failed = sync.state.value
        assertEquals(linked.account, failed.account)
        assertEquals(SyncProblem.OFFLINE, failed.failure!!.problem)
        assertNull(failed.progress)
        // The last report is the last pass that went to its end.
        assertEquals(linked.lastReport, failed.lastReport)

        remote.failure = null
        now += 5_000
        assertTrue(sync.syncOnce())
        assertNull(sync.state.value.failure)
        assertEquals(now, sync.state.value.lastReport!!.at)
    }

    @Test
    fun aFullDriveAndAnApiThatIsOffEachGetTheirOwnSentence() = runBlocking {
        val sync = service()
        sync.linked()
        remote.failure = RemoteException(RemoteFailure.QUOTA, "plein")
        sync.syncOnce()
        assertEquals(SyncProblem.DRIVE_FULL, sync.state.value.failure!!.problem)
        remote.failure = RemoteException(RemoteFailure.NOT_ENABLED, "désactivée")
        sync.syncOnce()
        assertTrue(sync.state.value.failure!!.message, sync.state.value.failure!!.message.startsWith("L'API Google Drive n'est pas activée"))
    }

    @Test
    fun theTwoChoicesAreKeptAndTheAppComingToTheFrontOnlySynchronisesWhenAsked() = runBlocking {
        val sync = service()
        sync.linked()
        assertTrue(sync.state.value.auto)
        assertTrue(sync.state.value.wifiOnly)
        assertTrue(sync.wantsBackgroundPass())

        sync.setAuto(false)
        sync.setWifiOnly(false)
        assertFalse(sync.wantsBackgroundPass())
        val reopened = service().await("loaded") { it.loaded }
        assertFalse(reopened.auto)
        assertFalse(reopened.wifiOnly)

        // Automatic synchronisation off: coming to the front does nothing.
        phone.add("Ajouté depuis")
        remote.writes.clear()
        sync.appStarted()
        delay(300)
        assertEquals(emptyList<String>(), remote.writes)

        // On again: the book goes; and coming to the front again a moment later does not start another pass.
        sync.setAuto(true)
        sync.appStarted()
        sync.await("sent") { it.lastReport?.sent == 1 && it.progress == null }
        remote.writes.clear()
        phone.add("Encore un")
        sync.appStarted()
        delay(300)
        assertEquals(emptyList<String>(), remote.writes)
        now += 3 * 60 * 1000
        sync.appStarted()
        sync.await("sent again") { it.lastReport?.at == now && it.progress == null }
        assertTrue(remote.writes.any { it.startsWith("upload book") })
    }

    @Test
    fun withBooksOnWifiOnlyAMeteredNetworkMakesThemWait() = runBlocking {
        phone.add("Un livre")
        val sync = service(unmetered = false)
        val state = sync.linked()
        assertEquals(0, state.lastReport!!.sent)
        assertEquals(1, state.lastReport!!.waitingForWifi)

        sync.setWifiOnly(false)
        assertTrue(sync.syncOnce())
        assertEquals(1, sync.state.value.lastReport!!.sent)
    }

    @Test
    fun withoutAnAccountNothingEverLeavesThePhone() = runBlocking {
        phone.add("Un livre")
        val sync = service()
        sync.await("loaded") { it.loaded }
        sync.syncNow()
        sync.appStarted()
        assertFalse(sync.syncOnce())
        assertFalse(sync.wantsBackgroundPass())
        delay(200)
        assertEquals(emptyList<String>(), remote.writes)
        assertEquals(0, server.requestCount)
    }
}
