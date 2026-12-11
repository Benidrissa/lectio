package io.github.benidrissa.lectio.sync

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.SyncAccount
import io.github.benidrissa.lectio.model.SyncProblem
import io.github.benidrissa.lectio.model.SyncState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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

    private val codeAnswer = """{"device_code":"appareil-1","user_code":"GQVQ-JKEC","verification_url":"https://www.google.com/device","expires_in":1800,"interval":5}"""
    private val grantedAnswer = """{"access_token":"acces-1","expires_in":3599,"refresh_token":"durable-1","token_type":"Bearer"}"""

    /** The service as the app builds it, over the phone's storage, the folder in memory and the local sign-in server. */
    private fun service(
        builtIn: GoogleClient? = null,
        unmetered: Boolean = true,
        box: SecretBox = this.box,
        /** True: the folder asks for the account's access before it answers, as Drive does. */
        needsAccess: Boolean = false,
        wait: suspend (Long) -> Unit = {},
    ): LectioSync {
        val secrets = SyncSecrets(context.getSharedPreferences(preferences, Context.MODE_PRIVATE), box)
        val auth =
            GoogleAuth(
                http = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build(),
                deviceCodeUrl = server.url("/device/code").toString(),
                tokenUrl = server.url("/token").toString(),
            )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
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
        return LectioSync(
            data = { phone.data },
            secrets = secrets,
            auth = auth,
            session = session,
            remote = store,
            ledgers = phone.ledgers,
            workDirectory = File(phone.directory, "sync-work"),
            texts = SyncTexts.from(context),
            builtIn = builtIn,
            unmetered = { unmetered },
            clock = { now },
            deviceName = "téléphone de test",
            scope = scope,
            wait = wait,
        )
    }

    private suspend fun LectioSync.await(what: String, condition: (SyncState) -> Boolean): SyncState =
        try {
            withTimeout(10_000) { state.first(condition) }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("never $what: ${state.value}", e)
        }

    /** Links the account and waits for the first pass. */
    private suspend fun LectioSync.linked(): SyncState {
        server.enqueue(json(codeAnswer))
        server.enqueue(json(grantedAnswer))
        connect("123-abc.apps.googleusercontent.com", "le-code-secret")
        return await("synchronised") { it.account != null && it.lastReport != null && it.progress == null }
    }

    @Test
    fun linkingShowsTheCodeThenTheAccountAndSendsTheLibraryAtOnce() = runBlocking {
        phone.add("Un livre")
        val gate = CompletableDeferred<Unit>()
        val sync = service(wait = { gate.await() })
        assertTrue(sync.await("loaded") { it.loaded }.account == null)
        assertFalse(sync.state.value.hasClient)

        server.enqueue(json(codeAnswer))
        server.enqueue(json("""{"error":"authorization_pending"}""", 428))
        server.enqueue(json(grantedAnswer))
        sync.connect("  123-abc.apps.googleusercontent.com ", " le-code-secret ")

        val waiting = sync.await("given a code") { it.linking != null }
        assertEquals("GQVQ-JKEC", waiting.linking!!.userCode)
        assertEquals("https://www.google.com/device", waiting.linking!!.verificationUrl)
        assertFalse(waiting.starting)
        assertNull(waiting.account)
        // Nothing has left the phone while the person has not agreed.
        assertEquals(emptyList<String>(), remote.writes)

        gate.complete(Unit)
        val done = sync.await("synchronised") { it.account != null && it.lastReport != null && it.progress == null }
        assertEquals(SyncAccount("lectrice@example.org", "Une lectrice"), done.account)
        assertNull(done.linking)
        assertNull(done.failure)
        assertEquals(1, done.lastReport!!.sent)
        assertNotNull(remote.all().firstOrNull { it.kind == RemoteKind.BOOK })

        // What was typed went to Google without the spaces around it.
        val asked = server.takeRequest().body.readUtf8()
        assertTrue(asked, asked.contains("client_id=123-abc.apps.googleusercontent.com&"))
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
        server.enqueue(json(codeAnswer))
        server.enqueue(json("""{"error":"access_denied"}""", 403))
        sync.connect("123-abc.apps.googleusercontent.com", "le-code-secret")
        val state = sync.await("refused") { it.failure != null }
        assertEquals(SyncProblem.DENIED, state.failure!!.problem)
        assertEquals("Vous avez refusé l'accès sur la page de Google. Rien n'a été synchronisé.", state.failure!!.message)
        assertNull(state.account)
        assertNull(state.linking)
        assertEquals(emptyList<String>(), remote.writes)
        // The identifiers were good enough for Google to give a code: the person will not have to type them again.
        assertTrue(state.hasClient)
    }

    @Test
    fun aCodeThatWasNotTypedInTimeIsSaidSo() = runBlocking {
        val sync = service(wait = { now += 31 * 60 * 1000 })
        server.enqueue(json(codeAnswer))
        sync.connect("123-abc.apps.googleusercontent.com", "le-code-secret")
        assertEquals(SyncProblem.CODE_EXPIRED, sync.await("expired") { it.failure != null }.failure!!.problem)
    }

    @Test
    fun withoutIdentifiersThePersonIsAskedForThem() = runBlocking {
        val sync = service()
        sync.connect()
        val state = sync.await("told") { it.failure != null }
        assertEquals(SyncProblem.NOT_CONFIGURED, state.failure!!.problem)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun identifiersThatGoogleDoesNotKnowAreSaidSo() = runBlocking {
        val sync = service()
        server.enqueue(json("""{"error":"invalid_client"}""", 401))
        sync.connect("n-importe-quoi", "faux")
        val state = sync.await("told") { it.failure != null }
        assertEquals(SyncProblem.BAD_CLIENT, state.failure!!.problem)
        assertTrue(state.failure!!.message, state.failure!!.message.contains("Téléviseurs et périphériques à saisie limitée"))
        assertFalse(state.hasClient)
    }

    @Test
    fun aBuildThatCarriesItsOwnIdentifiersAsksForNone() = runBlocking {
        val sync = service(builtIn = GoogleClient("integre.apps.googleusercontent.com", "integre"))
        assertTrue(sync.state.value.builtInClient)
        server.enqueue(json(codeAnswer))
        server.enqueue(json(grantedAnswer))
        sync.connect()
        sync.await("linked") { it.account != null }
        assertTrue(server.takeRequest().body.readUtf8().contains("client_id=integre.apps.googleusercontent.com"))
    }

    @Test
    fun givingUpWhileTheCodeWaitsLinksNothing() = runBlocking {
        val sync = service(wait = { delay(60_000) })
        server.enqueue(json(codeAnswer))
        sync.connect("123-abc.apps.googleusercontent.com", "le-code-secret")
        sync.await("given a code") { it.linking != null }
        sync.cancelConnect()
        val state = sync.await("back") { it.linking == null && !it.starting }
        assertNull(state.account)
        assertNull(state.failure)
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
    fun givingUpALinkingAndStartingAnotherAtOnceShowsTheNewCode() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val sync = service(wait = { gate.await() })
        server.enqueue(json(codeAnswer))
        sync.connect("123-abc.apps.googleusercontent.com", "le-code-secret")
        sync.await("given a code") { it.linking != null }

        sync.cancelConnect()
        server.enqueue(json("""{"device_code":"appareil-2","user_code":"WXYZ-1234","verification_url":"https://www.google.com/device","expires_in":1800,"interval":5}"""))
        sync.connect("123-abc.apps.googleusercontent.com", "le-code-secret")
        // The linking that was given up ends first; its last gestures do not erase the code of the new one.
        val state = sync.await("given the new code") { it.linking?.userCode == "WXYZ-1234" }
        assertFalse(state.starting)
        delay(200)
        assertEquals("WXYZ-1234", sync.state.value.linking?.userCode)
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
        server.enqueue(json(codeAnswer))
        server.enqueue(json(grantedAnswer))
        reopened.connect()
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
        server.enqueue(json(codeAnswer))
        server.enqueue(json(grantedAnswer))
        sync.connect("123-abc.apps.googleusercontent.com", "le-code-secret")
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
        server.enqueue(json(codeAnswer))
        server.enqueue(json(grantedAnswer))
        remote.accountFailure = RemoteException(RemoteFailure.OFFLINE, "plus de réseau")
        sync.connect("123-abc.apps.googleusercontent.com", "le-code-secret")
        val state = sync.await("told") { it.failure != null }
        assertEquals(SyncProblem.OFFLINE, state.failure!!.problem)
        assertNull(state.account)
        assertNull(state.linking)

        // No authorisation was left behind for an account the screen does not show.
        remote.accountFailure = null
        val reopened = service()
        assertNull(reopened.await("loaded") { it.loaded }.account)
        assertFalse(reopened.syncOnce())
        assertEquals(emptyList<String>(), remote.writes)
        // The person tries again, and it works.
        server.enqueue(json(codeAnswer))
        server.enqueue(json(grantedAnswer))
        reopened.connect()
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
