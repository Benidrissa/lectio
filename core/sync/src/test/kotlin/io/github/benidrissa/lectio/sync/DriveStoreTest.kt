package io.github.benidrissa.lectio.sync

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** The requests the app sends to Google Drive, and what it makes of the answers, against a local server. */
class DriveStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val tokens = ArrayList<Boolean>()
    private var token = "jeton-1"
    private val pauses = ArrayList<Int>()
    private lateinit var store: DriveStore

    @Before
    fun start() {
        server.start()
        val http = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build()
        store =
            DriveStore(
                http = http,
                tokens = { refresh ->
                    tokens += refresh
                    if (refresh) token = "jeton-2"
                    token
                },
                api = server.url("/drive/v3").toString(),
                uploads = server.url("/upload/drive/v3").toString(),
                pause = { attempt -> pauses += attempt },
            )
    }

    @After
    fun stop() {
        server.shutdown()
    }

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun next(): RecordedRequest = server.takeRequest(2, TimeUnit.SECONDS) ?: error("no request was sent")

    private fun failureOf(block: suspend () -> Unit): RemoteException =
        try {
            runBlocking { block() }
            throw AssertionError("expected a failure")
        } catch (e: RemoteException) {
            e
        }

    // ---- The account and the folder -------------------------------------------------------------------------------------------

    @Test
    fun theAccountIsReadFromDriveItself() = runBlocking {
        server.enqueue(json("""{"user":{"displayName":"Une Lectrice","emailAddress":"lectrice@example.org"}}"""))
        val account = store.account()
        assertEquals("lectrice@example.org", account.email)
        assertEquals("Une Lectrice", account.name)
        val request = next()
        assertEquals("GET", request.method)
        assertEquals("/drive/v3/about", request.requestUrl!!.encodedPath)
        assertEquals("user(displayName,emailAddress)", request.requestUrl!!.queryParameter("fields"))
        assertEquals("Bearer jeton-1", request.getHeader("Authorization"))
    }

    @Test
    fun theFolderIsFoundByItsMarkWhateverItsName() = runBlocking {
        server.enqueue(
            json(
                """{"files":[
                    {"id":"plus-recent","name":"Lectio","createdTime":"2026-12-11T10:00:00.000Z","appProperties":{"lectioKind":"root"}},
                    {"id":"le-premier","name":"Mes livres","createdTime":"2026-12-01T08:00:00.000Z","appProperties":{"lectioKind":"root"}}
                ]}""",
            ),
        )
        // Two devices may each have created one: both use the older.
        assertEquals("le-premier", store.openFolder(known = null))
        val query = next().requestUrl!!.queryParameter("q")!!
        assertTrue(query, query.contains("appProperties has { key='lectioKind' and value='root' }"))
        assertTrue(query, query.contains("mimeType='application/vnd.google-apps.folder'"))
        assertTrue(query, query.contains("trashed=false"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun withoutAFolderOneIsCreatedInTheDrive() = runBlocking {
        server.enqueue(json("""{"files":[]}"""))
        server.enqueue(json("""{"id":"nouveau-dossier"}"""))
        assertEquals("nouveau-dossier", store.openFolder(known = null))
        next()
        val create = next()
        assertEquals("POST", create.method)
        assertEquals("/drive/v3/files", create.requestUrl!!.encodedPath)
        val body = create.body.readUtf8()
        assertTrue(body, body.contains(""""name":"Lectio""""))
        assertTrue(body, body.contains(""""mimeType":"application/vnd.google-apps.folder""""))
        assertTrue(body, body.contains(""""appProperties":{"lectioKind":"root"}"""))
        // No parent: the folder is created at the top of the person's Drive, where they can see it.
        assertFalse(body, body.contains("parents"))
    }

    @Test
    fun theFolderThisDeviceUsedLastIsStillTheFolderWhenTheSearchDoesNotShowItYet() = runBlocking {
        // The search has not caught up with a folder created a moment ago.
        server.enqueue(json("""{"files":[]}"""))
        server.enqueue(json("""{"id":"le-mien","name":"Lectio","mimeType":"application/vnd.google-apps.folder","trashed":false,"createdTime":"2026-12-11T10:00:00.000Z","appProperties":{"lectioKind":"root"}}"""))
        assertEquals("le-mien", store.openFolder(known = "le-mien"))
        next()
        assertEquals("/drive/v3/files/le-mien", next().requestUrl!!.encodedPath)
        // No second folder was created.
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aFolderThatWasThrownAwayOrIsGoneIsNotUsedAgain() = runBlocking {
        server.enqueue(json("""{"files":[]}"""))
        server.enqueue(json("""{"id":"jete","mimeType":"application/vnd.google-apps.folder","trashed":true,"appProperties":{"lectioKind":"root"}}"""))
        server.enqueue(json("""{"id":"nouveau"}"""))
        assertEquals("nouveau", store.openFolder(known = "jete"))

        server.enqueue(json("""{"files":[]}"""))
        server.enqueue(json("""{"error":{"code":404,"errors":[{"reason":"notFound"}]}}""", 404))
        server.enqueue(json("""{"id":"encore-un"}"""))
        assertEquals("encore-un", store.openFolder(known = "disparu"))
    }

    @Test
    fun whenTheSearchShowsAnOlderFolderThanTheOneThisDeviceUsedTheOlderOneWins() = runBlocking {
        server.enqueue(json("""{"files":[{"id":"celui-de-l-autre","createdTime":"2026-12-01T08:00:00.000Z","appProperties":{"lectioKind":"root"}}]}"""))
        server.enqueue(json("""{"id":"le-mien","mimeType":"application/vnd.google-apps.folder","trashed":false,"createdTime":"2026-12-11T10:00:00.000Z","appProperties":{"lectioKind":"root"}}"""))
        assertEquals("celui-de-l-autre", store.openFolder(known = "le-mien"))

        // And when the search already shows the known one, nothing more is asked.
        server.enqueue(json("""{"files":[{"id":"le-mien","createdTime":"2026-12-11T10:00:00.000Z","appProperties":{"lectioKind":"root"}}]}"""))
        assertEquals("le-mien", store.openFolder(known = "le-mien"))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun theListingFollowsThePagesAndReadsTheMarks() = runBlocking {
        server.enqueue(
            json(
                """{"nextPageToken":"page-2","files":[
                    {"id":"a","name":"Un livre (12345678).lectio.zip","md5Checksum":"aaa","size":"2048","createdTime":"2026-12-11T10:00:00.000Z","appProperties":{"lectioKind":"book","lectioDoc":"doc-1"}},
                    {"id":"b","name":"doc-1.json","md5Checksum":"bbb","size":"120","appProperties":{"lectioKind":"state","lectioDoc":"doc-1"}}
                ]}""",
            ),
        )
        server.enqueue(
            json(
                """{"files":[
                    {"id":"c","name":"doc-2.json","md5Checksum":"ccc","appProperties":{"lectioKind":"state","lectioDoc":"doc-2","lectioDeleted":"1"}},
                    {"id":"d","name":"reglages.json","md5Checksum":"ddd","appProperties":{"lectioKind":"settings"}},
                    {"id":"e","name":"une photo déposée là par la personne.jpg"}
                ]}""",
            ),
        )
        val files = store.list("dossier")
        assertEquals(listOf("a", "b", "c", "d", "e"), files.map { it.id })
        assertEquals(RemoteFile("a", "Un livre (12345678).lectio.zip", RemoteKind.BOOK, "doc-1", false, "aaa", 2048, "2026-12-11T10:00:00.000Z"), files[0])
        assertEquals(RemoteKind.STATE, files[1].kind)
        assertFalse(files[1].deleted)
        assertTrue(files[2].deleted)
        assertEquals(RemoteKind.SETTINGS, files[3].kind)
        // A file the app did not create has no mark: it is not one of the app's.
        assertNull(files[4].kind)

        val first = next().requestUrl!!
        assertEquals("'dossier' in parents and trashed=false", first.queryParameter("q"))
        assertEquals("1000", first.queryParameter("pageSize"))
        assertNull(first.queryParameter("pageToken"))
        assertEquals("page-2", next().requestUrl!!.queryParameter("pageToken"))
    }

    // ---- Small files ---------------------------------------------------------------------------------------------------------

    @Test
    fun aStateFileIsCreatedWithItsMarksAndItsContentInOneRequest() = runBlocking {
        server.enqueue(json("""{"id":"etat","name":"doc-1.json","md5Checksum":"abc","appProperties":{"lectioKind":"state","lectioDoc":"doc-1"}}"""))
        val created = store.create("dossier", "doc-1.json", RemoteKind.STATE, "doc-1", """{"title":"Un livre"}""".toByteArray())
        assertEquals("etat", created.id)
        assertEquals("abc", created.md5)
        assertEquals("doc-1", created.document)

        val request = next()
        assertEquals("POST", request.method)
        assertEquals("/upload/drive/v3/files", request.requestUrl!!.encodedPath)
        assertEquals("multipart", request.requestUrl!!.queryParameter("uploadType"))
        assertTrue(request.getHeader("Content-Type")!!.startsWith("multipart/related"))
        val body = request.body.readUtf8()
        assertTrue(body, body.contains(""""parents":["dossier"]"""))
        assertTrue(body, body.contains(""""appProperties":{"lectioKind":"state","lectioDoc":"doc-1"}"""))
        assertTrue(body, body.contains("""{"title":"Un livre"}"""))
    }

    @Test
    fun anUpdateReplacesTheContentAndOnlyTouchesTheMarkOfADeletedDocumentWhenToldTo() = runBlocking {
        val file = RemoteFile("etat", "doc-1.json", RemoteKind.STATE, "doc-1", md5 = "ancien")
        server.enqueue(json("""{"id":"etat","md5Checksum":"nouveau","appProperties":{"lectioKind":"state","lectioDoc":"doc-1","lectioDeleted":"1"}}"""))
        val deleted = store.update(file, """{"deleted":true}""".toByteArray(), deleted = true)
        assertTrue(deleted.deleted)
        assertEquals("nouveau", deleted.md5)
        val first = next()
        assertEquals("PATCH", first.method)
        assertEquals("/upload/drive/v3/files/etat", first.requestUrl!!.encodedPath)
        assertTrue(first.body.readUtf8().contains(""""appProperties":{"lectioDeleted":"1"}"""))

        // Putting a document back: a mark set to null is removed by Drive.
        server.enqueue(json("""{"id":"etat","md5Checksum":"encore","appProperties":{"lectioKind":"state","lectioDoc":"doc-1"}}"""))
        assertFalse(store.update(file, """{"title":"Revenu"}""".toByteArray(), deleted = false).deleted)
        assertTrue(next().body.readUtf8().contains(""""appProperties":{"lectioDeleted":null}"""))

        // An ordinary write (a reading position) does not name the mark at all: if another device has just marked the document
        // as deleted, the mark stays, and the answer says so.
        server.enqueue(json("""{"id":"etat","md5Checksum":"croise","appProperties":{"lectioKind":"state","lectioDoc":"doc-1","lectioDeleted":"1"}}"""))
        assertTrue(store.update(file, """{"lastBlock":9}""".toByteArray()).deleted)
        val ordinary = next().body.readUtf8()
        assertFalse(ordinary, ordinary.contains("appProperties"))
        assertFalse(ordinary, ordinary.contains("lectioDeleted"))
        assertTrue(ordinary, ordinary.contains("""{"lastBlock":9}"""))
    }

    @Test
    fun aFileIsReadAndABookIsWrittenToTheDisk() = runBlocking {
        val file = RemoteFile("livre", kind = RemoteKind.BOOK, document = "doc-1")
        server.enqueue(MockResponse().setBody("contenu"))
        assertEquals("contenu", store.read(file).toString(Charsets.UTF_8))
        val read = next().requestUrl!!
        assertEquals("/drive/v3/files/livre", read.encodedPath)
        assertEquals("media", read.queryParameter("alt"))

        val bytes = ByteArray(300_000) { (it % 251).toByte() }
        server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes)))
        val target = File(folder.root, "recu/livre.zip")
        store.download(file, target)
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test
    fun aBookThatIsNotTheOneTheFolderHoldsIsRefused() {
        val bytes = ByteArray(50_000) { (it % 251).toByte() }
        val md5 = java.security.MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
        val target = File(folder.root, "livre.zip")

        // Whole: the size and the fingerprint are those of the listing.
        val listed = RemoteFile("livre", kind = RemoteKind.BOOK, document = "doc-1", md5 = md5, size = bytes.size.toLong())
        server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes)))
        runBlocking { store.download(listed, target) }
        assertArrayEquals(bytes, target.readBytes())

        // An answer that ends cleanly before the end: the archive might still open, and would miss files.
        server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes.copyOf(30_000))))
        assertEquals(RemoteFailure.FAILED, failureOf { store.download(listed, target) }.failure)
        assertFalse(target.exists())

        // The right size and other bytes.
        server.enqueue(MockResponse().setBody(okio.Buffer().write(ByteArray(50_000))))
        assertEquals(RemoteFailure.FAILED, failureOf { store.download(listed, target) }.failure)
        assertFalse(target.exists())
    }

    @Test
    fun stoppingAPassStopsARequestThatWaitsForAnAnswerAtOnce() = runBlocking {
        // A client that would wait half a minute for an answer that never comes.
        val patient = DriveStore(
            http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build(),
            tokens = { token },
            api = server.url("/drive/v3").toString(),
            uploads = server.url("/upload/drive/v3").toString(),
        )
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val asking = launch(kotlinx.coroutines.Dispatchers.Default) { patient.account() }
        next()
        val started = System.nanoTime()
        asking.cancelAndJoin()
        val waited = (System.nanoTime() - started) / 1_000_000
        assertTrue("cancelling took $waited ms", waited < 5_000)
        assertTrue(asking.isCancelled)
    }

    @Test
    fun aDownloadCutShortLeavesNoFile() {
        val file = RemoteFile("livre", kind = RemoteKind.BOOK, document = "doc-1")
        server.enqueue(MockResponse().setBody(okio.Buffer().write(ByteArray(100_000))).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        val target = File(folder.root, "livre.zip")
        assertEquals(RemoteFailure.OFFLINE, failureOf { store.download(file, target) }.failure)
        assertFalse(target.exists())
    }

    @Test
    fun aFileGoesToTheBinAndOneAlreadyGoneIsNoFailure() = runBlocking {
        val file = RemoteFile("livre", kind = RemoteKind.BOOK, document = "doc-1")
        server.enqueue(json("""{"id":"livre"}"""))
        store.trash(file)
        val request = next()
        assertEquals("PATCH", request.method)
        assertEquals("/drive/v3/files/livre", request.requestUrl!!.encodedPath)
        assertEquals("""{"trashed":true}""", request.body.readUtf8())

        server.enqueue(json("""{"error":{"code":404,"errors":[{"reason":"notFound"}]}}""", 404))
        store.trash(file)
    }

    // ---- What Google refuses -------------------------------------------------------------------------------------------------

    @Test
    fun aRefusedTokenIsRenewedOnceAndTheRequestSentAgain() = runBlocking {
        server.enqueue(json("""{"error":{"code":401}}""", 401))
        server.enqueue(json("""{"files":[]}"""))
        assertEquals(emptyList<RemoteFile>(), store.list("dossier"))
        assertEquals("Bearer jeton-1", next().getHeader("Authorization"))
        assertEquals("Bearer jeton-2", next().getHeader("Authorization"))
        assertEquals(listOf(false, true), tokens)
    }

    @Test
    fun aTokenRefusedTwiceMeansTheAccountMustBeLinkedAgain() {
        server.enqueue(json("""{"error":{"code":401}}""", 401))
        server.enqueue(json("""{"error":{"code":401}}""", 401))
        assertEquals(RemoteFailure.AUTH, failureOf { store.list("dossier") }.failure)
    }

    @Test
    fun whatGoogleAsksToTryAgainIsTriedAgainAfterAWait() = runBlocking {
        server.enqueue(json("""{"error":{"code":503}}""", 503))
        server.enqueue(json("""{"error":{"code":403,"errors":[{"reason":"userRateLimitExceeded"}]}}""", 403))
        server.enqueue(json("""{"files":[]}"""))
        assertEquals(emptyList<RemoteFile>(), store.list("dossier"))
        assertEquals(listOf(1, 2), pauses)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun aServiceThatKeepsFailingIsTakenAsUnreachable() {
        repeat(5) { server.enqueue(json("""{"error":{"code":500}}""", 500)) }
        assertEquals(RemoteFailure.OFFLINE, failureOf { store.list("dossier") }.failure)
        assertEquals(5, server.requestCount)
    }

    @Test
    fun aFullDriveAnApiThatIsOffAndAMissingFileAreToldApart() {
        server.enqueue(json("""{"error":{"code":403,"errors":[{"reason":"storageQuotaExceeded"}]}}""", 403))
        assertEquals(RemoteFailure.QUOTA, failureOf { store.create("d", "n", RemoteKind.STATE, "doc", ByteArray(1)) }.failure)

        server.enqueue(json("""{"error":{"code":403,"errors":[{"reason":"accessNotConfigured"}],"status":"PERMISSION_DENIED"}}""", 403))
        assertEquals(RemoteFailure.NOT_ENABLED, failureOf { store.account() }.failure)

        server.enqueue(json("""{"error":{"code":404,"errors":[{"reason":"notFound"}]}}""", 404))
        assertEquals(RemoteFailure.NOT_FOUND, failureOf { store.read(RemoteFile("parti")) }.failure)

        server.enqueue(json("""{"error":{"code":400}}""", 400))
        assertEquals(RemoteFailure.FAILED, failureOf { store.account() }.failure)
    }

    @Test
    fun withoutANetworkTheFailureSaysSo() {
        server.shutdown()
        assertEquals(RemoteFailure.OFFLINE, failureOf { store.account() }.failure)
    }

    // ---- A book --------------------------------------------------------------------------------------------------------------

    private fun archive(size: Int): File = File(folder.root, "livre.zip").apply { writeBytes(ByteArray(size) { (it % 199).toByte() }) }

    private fun session() = MockResponse().setResponseCode(200).setHeader("Location", server.url("/upload/session-1").toString())

    @Test
    fun aBookIsSentInOnePieceToASessionOpenedWithItsMarks() = runBlocking {
        val archive = archive(70_000)
        server.enqueue(session())
        server.enqueue(json("""{"id":"livre","name":"Un livre.lectio.zip","md5Checksum":"abc","size":"70000","appProperties":{"lectioKind":"book","lectioDoc":"doc-1"}}"""))
        val sent = store.upload("dossier", "Un livre.lectio.zip", "doc-1", archive)
        assertEquals("livre", sent.id)
        assertEquals(RemoteKind.BOOK, sent.kind)

        val open = next()
        assertEquals("POST", open.method)
        assertEquals("resumable", open.requestUrl!!.queryParameter("uploadType"))
        assertEquals("application/zip", open.getHeader("X-Upload-Content-Type"))
        assertEquals("70000", open.getHeader("X-Upload-Content-Length"))
        val metadata = open.body.readUtf8()
        assertTrue(metadata, metadata.contains(""""parents":["dossier"]"""))
        assertTrue(metadata, metadata.contains(""""appProperties":{"lectioKind":"book","lectioDoc":"doc-1"}"""))

        val put = next()
        assertEquals("PUT", put.method)
        assertEquals("/upload/session-1", put.requestUrl!!.encodedPath)
        assertNull(put.getHeader("Content-Range"))
        assertArrayEquals(archive.readBytes(), put.body.readByteArray())
    }

    @Test
    fun aBookCutByTheNetworkCarriesOnFromWhereDriveStopped() = runBlocking {
        val archive = archive(100_000)
        server.enqueue(session())
        // The connection drops before Drive has answered: the app cannot know how much of the book arrived.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        // "How much do you have?" — the first 40 000 bytes.
        server.enqueue(MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-39999"))
        server.enqueue(json("""{"id":"livre","appProperties":{"lectioKind":"book","lectioDoc":"doc-1"}}"""))

        assertEquals("livre", store.upload("dossier", "Un livre.lectio.zip", "doc-1", archive).id)
        next() // the session
        next() // the cut request
        val ask = next()
        assertEquals("bytes */100000", ask.getHeader("Content-Range"))
        assertEquals(0L, ask.bodySize)
        val rest = next()
        assertEquals("bytes 40000-99999/100000", rest.getHeader("Content-Range"))
        assertArrayEquals(archive.readBytes().copyOfRange(40_000, 100_000), rest.body.readByteArray())
        assertEquals(listOf(1), pauses)
    }

    @Test
    fun aSessionThatDriveForgotIsOpenedAgainOnce() = runBlocking {
        val archive = archive(10_000)
        server.enqueue(session())
        server.enqueue(json("""{"error":{"code":404}}""", 404))
        server.enqueue(session())
        server.enqueue(json("""{"id":"livre"}"""))
        assertEquals("livre", store.upload("dossier", "n", "doc-1", archive).id)
        assertEquals(4, server.requestCount)

        // "Gone" is the same answer said another way; and a session lost a second time gives the book up.
        server.enqueue(session())
        server.enqueue(json("""{"error":{"code":410}}""", 410))
        server.enqueue(session())
        server.enqueue(json("""{"error":{"code":410}}""", 410))
        assertEquals(RemoteFailure.FAILED, failureOf { store.upload("dossier", "n", "doc-1", archive) }.failure)
    }

    @Test
    fun aBigBookOnAPoorNetworkGoesThroughAsLongAsBytesKeepArriving() = runBlocking {
        val archive = archive(100_000)
        server.enqueue(session())
        // Seven drops, far more than a book is allowed in a row: each time Drive holds a little more, so it carries on.
        var held = 0
        repeat(7) {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            held += 10_000
            server.enqueue(MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-${held - 1}"))
        }
        server.enqueue(json("""{"id":"livre"}"""))
        assertEquals("livre", store.upload("dossier", "n", "doc-1", archive).id)
        // The wait before each new try is the short one: the count of failures started again each time.
        assertEquals(List(7) { 1 }, pauses)
        // The last piece sent starts where Drive said it stopped.
        var last = next()
        repeat(server.requestCount - 1) { last = next() }
        assertEquals("bytes 70000-99999/100000", last.getHeader("Content-Range"))
    }

    @Test
    fun aBookToldToSlowDownWaitsAndCarriesOn() = runBlocking {
        val archive = archive(20_000)
        server.enqueue(session())
        // "Slow down" comes as a 403 with its reason: not a refusal of the book.
        server.enqueue(json("""{"error":{"code":403,"errors":[{"reason":"userRateLimitExceeded"}]}}""", 403))
        server.enqueue(MockResponse().setResponseCode(308))
        server.enqueue(json("""{"id":"livre"}"""))
        assertEquals("livre", store.upload("dossier", "n", "doc-1", archive).id)
        assertEquals(listOf(1), pauses)
    }

    @Test
    fun aServiceThatNeverTakesTheBytesNorConfirmsThemIsGivenUp() {
        val archive = archive(10_000)
        // "Not finished", and no byte held, in answer to the whole book, again and again.
        server.enqueue(session())
        repeat(10) { server.enqueue(MockResponse().setResponseCode(308)) }
        assertEquals(RemoteFailure.OFFLINE, failureOf { store.upload("dossier", "n", "doc-1", archive) }.failure)
        assertEquals(listOf(1, 2, 3, 4), pauses)
    }

    @Test
    fun aServiceThatHoldsEveryByteAndNeverSaysDoneIsGivenUpToo() {
        val archive = archive(10_000)
        server.enqueue(session())
        repeat(10) { server.enqueue(MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-9999")) }
        assertEquals(RemoteFailure.FAILED, failureOf { store.upload("dossier", "n", "doc-1", archive) }.failure)
        assertEquals(listOf(1, 2, 3, 4), pauses)
    }

    @Test
    fun aFullDriveStopsTheBookAtOnce() {
        val archive = archive(10_000)
        server.enqueue(session())
        server.enqueue(json("""{"error":{"code":403,"errors":[{"reason":"storageQuotaExceeded"}]}}""", 403))
        assertEquals(RemoteFailure.QUOTA, failureOf { store.upload("dossier", "n", "doc-1", archive) }.failure)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aBookThatCannotGetThroughIsGivenUpAfterAFewTries() {
        val archive = archive(10_000)
        server.enqueue(session())
        repeat(12) { server.enqueue(json("""{"error":{"code":503}}""", 503)) }
        try {
            runBlocking { store.upload("dossier", "n", "doc-1", archive) }
            fail("expected a failure")
        } catch (e: RemoteException) {
            assertEquals(RemoteFailure.OFFLINE, e.failure)
        }
        assertEquals(listOf(1, 2, 3, 4), pauses)
    }

    // ---- What an AI wrote, and the person's secrets ------------------------------------------------------------------------------

    @Test
    fun theWorkOfADocumentIsSentAsItsOwnKindOfFile() = runBlocking {
        val archive = archive(4_000)
        server.enqueue(session())
        server.enqueue(json("""{"id":"travail","name":"Un livre (12345678).ia.zip","md5Checksum":"abc","size":"4000","appProperties":{"lectioKind":"work","lectioDoc":"doc-1"}}"""))

        val sent = store.upload("dossier", "Un livre (12345678).ia.zip", "doc-1", archive, RemoteKind.WORK)

        assertEquals(RemoteKind.WORK, sent.kind)
        assertEquals("doc-1", sent.document)
        val open = next()
        assertEquals("POST", open.method)
        assertEquals("/upload/drive/v3/files", open.requestUrl!!.encodedPath)
        val metadata = open.body.readUtf8()
        assertTrue(metadata, metadata.contains(""""parents":["dossier"]"""))
        assertTrue(metadata, metadata.contains(""""appProperties":{"lectioKind":"work","lectioDoc":"doc-1"}"""))
        assertArrayEquals(archive.readBytes(), next().body.readByteArray())
    }

    @Test
    fun aWorkThatGrewReplacesTheContentOfItsFileAndKeepsItsPlaceAndItsMarks() = runBlocking {
        val archive = archive(9_000)
        server.enqueue(session())
        server.enqueue(json("""{"id":"travail","name":"Nouveau titre (12345678).ia.zip","md5Checksum":"def","size":"9000","appProperties":{"lectioKind":"work","lectioDoc":"doc-1"}}"""))
        val before = RemoteFile("travail", "Un livre (12345678).ia.zip", RemoteKind.WORK, "doc-1", md5 = "abc", size = 4_000)

        val sent = store.upload("dossier", "Nouveau titre (12345678).ia.zip", "doc-1", archive, RemoteKind.WORK, replace = before)

        assertEquals("travail", sent.id)
        assertEquals("def", sent.md5)
        val open = next()
        // The same file, by its id: a second one is never created beside it.
        assertEquals("PATCH", open.method)
        assertEquals("/upload/drive/v3/files/travail", open.requestUrl!!.encodedPath)
        assertEquals("resumable", open.requestUrl!!.queryParameter("uploadType"))
        assertEquals("9000", open.getHeader("X-Upload-Content-Length"))
        val metadata = open.body.readUtf8()
        // Only its name follows the title: the folder it is in and what says whose it is are not named, and so not touched.
        assertEquals("""{"name":"Nouveau titre (12345678).ia.zip"}""", metadata)
        val put = next()
        assertEquals("PUT", put.method)
        assertArrayEquals(archive.readBytes(), put.body.readByteArray())
    }

    @Test
    fun aWorkWhoseFileIsGoneIsNotSentIntoTheVoid() {
        server.enqueue(json("""{"error":{"errors":[{"reason":"notFound"}]}}""", 404))
        val gone = RemoteFile("travail", "Un livre.ia.zip", RemoteKind.WORK, "doc-1")
        val failure = failureOf { store.upload("dossier", "Un livre.ia.zip", "doc-1", archive(100), RemoteKind.WORK, replace = gone) }
        // The next pass no longer finds the file in the folder, and creates it.
        assertEquals(RemoteFailure.NOT_FOUND, failure.failure)
    }

    @Test
    fun whatOpensTheSecretsIsAPrivateMarkOfTheFileAndNeverPartOfItsContent() = runBlocking {
        server.enqueue(json("""{"id":"cles","name":"cles.json","md5Checksum":"abc","appProperties":{"lectioKind":"secrets","lectioSeal":"ce-qui-ouvre"}}"""))

        val created = store.create("dossier", "cles.json", RemoteKind.SECRETS, null, """{"format":1,"sealed":"AAAA"}""".toByteArray(), seal = "ce-qui-ouvre")

        assertEquals(RemoteKind.SECRETS, created.kind)
        assertEquals("ce-qui-ouvre", created.seal)
        val sent = next().body.readUtf8()
        assertTrue(sent, sent.contains(""""appProperties":{"lectioKind":"secrets","lectioSeal":"ce-qui-ouvre"}"""))
        // Once in the description of the file, and nowhere in what the file holds.
        assertEquals(1, Regex("ce-qui-ouvre").findAll(sent).count())

        // Rewriting the content does not name the mark: Drive leaves it as it is.
        server.enqueue(json("""{"id":"cles","name":"cles.json","md5Checksum":"def","appProperties":{"lectioKind":"secrets","lectioSeal":"ce-qui-ouvre"}}"""))
        val updated = store.update(created, """{"format":1,"sealed":"BBBB"}""".toByteArray())
        assertEquals("ce-qui-ouvre", updated.seal)
        assertFalse(next().body.readUtf8().contains("ce-qui-ouvre"))
    }

    @Test
    fun theListingGivesTheMarkThatOpensTheSecretsAndTheNewKindsOfFiles() = runBlocking {
        server.enqueue(
            json(
                """{"files":[
                    {"id":"k","name":"cles.json","md5Checksum":"kkk","appProperties":{"lectioKind":"secrets","lectioSeal":"ce-qui-ouvre"}},
                    {"id":"w","name":"Un livre (12345678).ia.zip","md5Checksum":"www","size":"512","appProperties":{"lectioKind":"work","lectioDoc":"doc-1"}}
                ]}""",
            ),
        )
        val files = store.list("dossier")
        assertEquals(RemoteKind.SECRETS, files[0].kind)
        assertEquals("ce-qui-ouvre", files[0].seal)
        assertEquals(RemoteKind.WORK, files[1].kind)
        assertEquals("doc-1", files[1].document)
        assertNull(files[1].seal)
        assertEquals(512L, files[1].size)
    }
}
