package io.github.benidrissa.lectio.ai

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ModelTransferTest {
    private val directory: File = Files.createTempDirectory("lectio-transfer").toFile()
    private val server = MockWebServer()
    private val bytes = modelBytes(900_000)

    @Before
    fun setUp() {
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        directory.deleteRecursively()
    }

    private fun store(free: Long = Long.MAX_VALUE / 4) = ModelStore(File(directory, "ai"), freeBytes = { free })

    private fun downloader(store: ModelStore, attempts: Int = 3) = ModelDownloader(OkHttpClient(), store, retryDelayMillis = 0, maxAttempts = attempts)

    private fun entry(content: ByteArray = bytes, size: Long = content.size.toLong()) =
        entryFor(content, server.url("/model.litertlm").toString()).let { it.copy(info = it.info.copy(sizeBytes = size)) }

    private fun serve(dispatcher: ModelServer) {
        server.dispatcher = dispatcher
    }

    private fun download(store: ModelStore, entry: CatalogEntry = entry(), onProgress: (Long, Long) -> Unit = { _, _ -> }) =
        runBlocking { downloader(store).download(entry, onProgress) }

    private fun assertNothingLeft(store: ModelStore) {
        assertFalse(store.modelFile.exists())
        assertFalse(store.partFile.exists())
        assertNull(store.partial())
    }

    // ---- download -----------------------------------------------------------------------------------------------------

    @Test
    fun `a download lands in place only when whole, with progress up to the total`() {
        serve(ModelServer(bytes))
        val store = store()
        val progress = mutableListOf<Pair<Long, Long>>()
        val outcome = download(store) { done, total ->
            // While bytes are still arriving, the model is not there yet: nothing half-written can ever be loaded.
            if (done < total) assertFalse(store.modelFile.exists())
            progress += done to total
        }

        assertTrue(outcome.toString(), outcome is TransferOutcome.Done)
        assertArrayEquals(bytes, store.modelFile.readBytes())
        assertFalse(store.partFile.exists())
        assertNull(store.partial())
        val installed = store.installed()
        assertEquals("fake-model", installed?.id)
        assertEquals(bytes.size.toLong(), installed?.bytes)
        assertEquals(bytes.size.toLong(), progress.last().first)
        assertTrue(progress.all { it.second == bytes.size.toLong() })
        assertEquals(progress.map { it.first }.sorted(), progress.map { it.first })
        assertEquals("identity", server.takeRequest().getHeader("Accept-Encoding"))
    }

    @Test
    fun `a file that does not start like a LiteRT-LM model is refused and deleted`() {
        val notAModel = ByteArray(bytes.size) { 5 }
        serve(ModelServer(notAModel))
        val store = store()
        val outcome = download(store, entry(notAModel))
        assertEquals(TransferOutcome.Failed(TransferProblem.NotAModel), outcome)
        assertNothingLeft(store)
    }

    @Test
    fun `a file whose size is far from the catalogue's is refused before it is downloaded`() {
        serve(ModelServer(bytes))
        val store = store()
        val tooSmallInCatalogue = download(store, entry(size = 100_000))
        assertEquals(TransferOutcome.Failed(TransferProblem.WrongSize), tooSmallInCatalogue)
        val tooBigInCatalogue = download(store, entry(size = 9_000_000))
        assertEquals(TransferOutcome.Failed(TransferProblem.WrongSize), tooBigInCatalogue)
        assertNothingLeft(store)
    }

    @Test
    fun `a partial download resumes with a Range request guarded by the ETag`() {
        val store = store()
        store.directory.mkdirs()
        store.partFile.writeBytes(bytes.copyOf(300_000))
        store.writePartial(PartMeta("fake-model", entry().url, "\"abc123\"", bytes.size.toLong()))
        serve(ModelServer(bytes))

        val first = mutableListOf<Long>()
        val outcome = download(store) { done, _ -> first += done }

        assertTrue(outcome is TransferOutcome.Done)
        assertArrayEquals(bytes, store.modelFile.readBytes())
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("bytes=300000-", request.getHeader("Range"))
        assertEquals("\"abc123\"", request.getHeader("If-Range"))
        assertEquals("progress starts where the earlier download stopped", 300_000L, first.first())
    }

    @Test
    fun `a connection cut half way resumes by itself from where it stopped`() {
        val dispatcher = ModelServer(bytes, cutFirst = true)
        serve(dispatcher)
        val store = store()
        val outcome = download(store)

        assertTrue(outcome.toString(), outcome is TransferOutcome.Done)
        assertArrayEquals(bytes, store.modelFile.readBytes())
        assertEquals(2, dispatcher.requests.size)
        val resumed = dispatcher.requests[1].getHeader("Range")
        assertNotNull(resumed)
        assertTrue(resumed!!.startsWith("bytes=") && resumed.removePrefix("bytes=").removeSuffix("-").toLong() in 1 until bytes.size)
    }

    @Test
    fun `a download that keeps failing keeps what arrived for the next try`() {
        val dispatcher = ModelServer(bytes, cutFirst = true)
        serve(dispatcher)
        val store = store()
        val outcome = runBlocking { downloader(store, attempts = 1).download(entry()) { _, _ -> } }

        assertEquals(TransferOutcome.Failed(TransferProblem.Interrupted), outcome)
        assertFalse(store.modelFile.exists())
        val (meta, length) = store.partial()!!
        assertTrue(length in 1 until bytes.size)
        assertEquals("fake-model", meta.id)

        // The app was closed and opened again: a new downloader goes on from there.
        val again = runBlocking { downloader(store).download(entry()) { _, _ -> } }
        assertTrue(again is TransferOutcome.Done)
        assertArrayEquals(bytes, store.modelFile.readBytes())
        assertEquals("bytes=$length-", dispatcher.requests.last().getHeader("Range"))
    }

    @Test
    fun `a server that ignores Range sends everything again and the old bytes are dropped`() {
        val store = store()
        store.directory.mkdirs()
        store.partFile.writeBytes(ByteArray(300_000) { 9 })
        store.writePartial(PartMeta("fake-model", entry().url, "\"abc123\"", bytes.size.toLong()))
        serve(ModelServer(bytes, honorRange = false))

        assertTrue(download(store) is TransferOutcome.Done)
        assertArrayEquals(bytes, store.modelFile.readBytes())
    }

    @Test
    fun `a file that changed on the server starts again instead of gluing two files together`() {
        val store = store()
        store.directory.mkdirs()
        store.partFile.writeBytes(ByteArray(300_000) { 9 })
        // The part was started from a version with another ETag.
        store.writePartial(PartMeta("fake-model", entry().url, "\"old-version\"", bytes.size.toLong()))
        serve(ModelServer(bytes, etag = "\"new-version\""))

        assertTrue(download(store) is TransferOutcome.Done)
        assertArrayEquals(bytes, store.modelFile.readBytes())
        assertEquals("\"old-version\"", server.takeRequest().getHeader("If-Range"))
    }

    @Test
    fun `a part that is already whole is accepted when the server says there is nothing more`() {
        val store = store()
        store.directory.mkdirs()
        store.partFile.writeBytes(bytes)
        store.writePartial(PartMeta("fake-model", entry().url, "\"abc123\"", bytes.size.toLong()))
        serve(ModelServer(bytes))

        assertTrue(download(store) is TransferOutcome.Done)
        assertArrayEquals(bytes, store.modelFile.readBytes())
    }

    @Test
    fun `a part from another model or another address is not resumed`() {
        val store = store()
        store.directory.mkdirs()
        store.partFile.writeBytes(ByteArray(300_000) { 9 })
        store.writePartial(PartMeta("another-model", "https://example.org/other.litertlm", null, 5_000_000))
        val dispatcher = ModelServer(bytes)
        serve(dispatcher)

        assertTrue(download(store) is TransferOutcome.Done)
        assertNull(dispatcher.requests.first().getHeader("Range"))
        assertArrayEquals(bytes, store.modelFile.readBytes())
    }

    @Test
    fun `an HTTP error is reported, and a busy server is retried then given up on`() {
        serve(ModelServer(bytes, status = 404))
        val store = store()
        assertEquals(TransferOutcome.Failed(TransferProblem.Http(404)), download(store))
        assertNothingLeft(store)

        val busy = ModelServer(bytes, status = 503)
        serve(busy)
        assertEquals(TransferOutcome.Failed(TransferProblem.Interrupted), download(store))
        assertEquals(3, busy.requests.size)
    }

    @Test
    fun `not enough room fails before anything is written, and says how much is needed`() {
        serve(ModelServer(bytes))
        val store = store(free = 500_000)
        val outcome = download(store)
        val problem = (outcome as TransferOutcome.Failed).problem as TransferProblem.NotEnoughSpace
        assertEquals(500_000L, problem.freeBytes)
        assertEquals(bytes.size + ModelStore.SPARE_BYTES, problem.neededBytes)
        assertFalse(store.partFile.exists())
    }

    @Test
    fun `a failed download leaves the model already installed untouched`() {
        val store = store()
        store.directory.mkdirs()
        val old = modelBytes(5_000, seed = 1)
        store.partFile.writeBytes(old)
        assertTrue(store.commit(InstalledMeta("old", "Ancien", old.size.toLong())) is CommitResult.Done)

        serve(ModelServer(ByteArray(bytes.size) { 5 }))
        assertTrue(download(store, entry(ByteArray(bytes.size) { 5 })) is TransferOutcome.Failed)
        assertArrayEquals(old, store.modelFile.readBytes())
        assertEquals("old", store.installed()?.id)
    }

    @Test
    fun `a finished download replaces the installed model and what the engine cached for it`() {
        val store = store()
        store.directory.mkdirs()
        val old = modelBytes(5_000, seed = 1)
        store.partFile.writeBytes(old)
        store.commit(InstalledMeta("old", "Ancien", old.size.toLong()))
        store.cacheDirectory.mkdirs()
        File(store.cacheDirectory, "compiled.bin").writeText("worked out from the old model")

        serve(ModelServer(bytes))
        assertTrue(download(store) is TransferOutcome.Done)
        assertArrayEquals(bytes, store.modelFile.readBytes())
        assertEquals("fake-model", store.installed()?.id)
        assertFalse(store.cacheDirectory.exists())
    }

    @Test
    fun `cancelling stops the transfer at once and keeps the part for a later resume`() {
        serve(ModelServer(bytes, throttle = 60_000))
        val store = store()
        val reached = CompletableDeferred<Unit>()
        runBlocking {
            val job = launch(Dispatchers.Default) {
                downloader(store).download(entry()) { done, _ -> if (done > 100_000) reached.complete(Unit) }
            }
            withTimeout(10_000) { reached.await() }
            val started = System.nanoTime()
            job.cancel()
            withTimeout(3_000) { job.join() }
            assertTrue("cancelled within a moment", (System.nanoTime() - started) < 3_000_000_000L)
            assertTrue(job.isCancelled)
        }
        assertFalse(store.modelFile.exists())
        val (_, length) = store.partial()!!
        assertTrue(length in 1 until bytes.size)
    }

    // ---- the store ----------------------------------------------------------------------------------------------------

    @Test
    fun `deleting removes the model, the record, the part and the engine's cache`() {
        val store = store()
        store.directory.mkdirs()
        store.partFile.writeBytes(bytes)
        store.commit(InstalledMeta("fake-model", "Modèle", bytes.size.toLong()))
        store.partFile.writeBytes(ByteArray(10))
        store.writePartial(PartMeta("x", "u", null, 10))
        store.cacheDirectory.mkdirs()
        File(store.cacheDirectory, "a").writeText("a")

        assertTrue(store.delete())
        assertNothingLeft(store)
        assertNull(store.installed())
        assertFalse(store.cacheDirectory.exists())
    }

    @Test
    fun `a model without its record is still a model, and a stale record is not trusted`() {
        val store = store()
        store.directory.mkdirs()
        store.modelFile.writeBytes(bytes)
        val unknown = store.installed()
        assertEquals(ModelCatalog.IMPORTED_ID, unknown?.id)
        assertEquals(bytes.size.toLong(), unknown?.bytes)

        File(store.directory, "model.json").writeText("""{"id":"fake-model","name":"Vieux","bytes":123}""")
        assertEquals(ModelCatalog.IMPORTED_ID, store.installed()?.id)
    }

    @Test
    fun `an unfinished download left for too long is dropped`() {
        val store = store()
        store.directory.mkdirs()
        store.partFile.writeBytes(ByteArray(1000))
        store.writePartial(PartMeta("fake-model", "u", null, 5000))
        store.discardStalePartial(maxAgeMillis = 60_000)
        assertNotNull(store.partial())
        File(store.directory, "model.part.json").setLastModified(System.currentTimeMillis() - 120_000)
        store.discardStalePartial(maxAgeMillis = 60_000)
        assertNull(store.partial())
        assertFalse(store.partFile.exists())
    }

    // ---- importing a file ---------------------------------------------------------------------------------------------

    private fun source(content: ByteArray, declared: Long = content.size.toLong(), name: String = "gemma.litertlm") =
        ModelSource(name, declared) { ByteArrayInputStream(content) }

    @Test
    fun `an imported file is checked and copied with progress`() {
        val store = store()
        val progress = mutableListOf<Long>()
        val outcome = runBlocking { ModelImporter(store).import(source(bytes)) { copied, total ->
            assertEquals(bytes.size.toLong(), total)
            progress += copied
        } }

        assertTrue(outcome is TransferOutcome.Done)
        assertArrayEquals(bytes, store.modelFile.readBytes())
        assertEquals(ModelCatalog.IMPORTED_ID, store.installed()?.id)
        assertEquals("gemma.litertlm", store.installed()?.name)
        assertEquals(bytes.size.toLong(), progress.last())
        assertFalse(store.partFile.exists())
    }

    @Test
    fun `an imported file with the wrong header is refused`() {
        val store = store()
        val outcome = runBlocking { ModelImporter(store).import(source(ByteArray(2_000) { 3 })) { _, _ -> } }
        assertEquals(TransferOutcome.Failed(TransferProblem.NotAModel), outcome)
        assertNothingLeft(store)
    }

    @Test
    fun `an imported file shorter or longer than announced is refused`() {
        val store = store()
        val shorter = runBlocking { ModelImporter(store).import(source(bytes, declared = bytes.size + 10L)) { _, _ -> } }
        assertEquals(TransferOutcome.Failed(TransferProblem.WrongSize), shorter)
        val longer = runBlocking { ModelImporter(store).import(source(bytes, declared = bytes.size - 10L)) { _, _ -> } }
        assertEquals(TransferOutcome.Failed(TransferProblem.WrongSize), longer)
        assertNothingLeft(store)
    }

    @Test
    fun `an imported file of unknown size is accepted and its copied length recorded`() {
        val store = store()
        assertTrue(runBlocking { ModelImporter(store).import(source(bytes, declared = -1)) { _, _ -> } } is TransferOutcome.Done)
        assertEquals(bytes.size.toLong(), store.installed()?.bytes)
    }

    @Test
    fun `an import that would not fit is refused before copying`() {
        val store = store(free = 1_000)
        val outcome = runBlocking { ModelImporter(store).import(source(bytes)) { _, _ -> } }
        assertTrue((outcome as TransferOutcome.Failed).problem is TransferProblem.NotEnoughSpace)
        assertNothingLeft(store)
    }

    @Test
    fun `an unreadable source fails softly and leaves nothing behind`() {
        val store = store()
        val broken = ModelSource("x.litertlm", 5_000) {
            object : InputStream() {
                private var served = 0

                override fun read(): Int = throw IOException("read error")

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (served == 0) {
                        served = 1
                        ModelStore.MAGIC.copyInto(buffer, offset)
                        return ModelStore.MAGIC.size
                    }
                    throw IOException("the file vanished")
                }
            }
        }
        val outcome = runBlocking { ModelImporter(store).import(broken) { _, _ -> } }
        assertEquals(TransferOutcome.Failed(TransferProblem.Unreadable), outcome)
        assertNothingLeft(store)

        val missing = runBlocking { ModelImporter(store).import(ModelSource("y", 10) { null }) { _, _ -> } }
        assertEquals(TransferOutcome.Failed(TransferProblem.Unreadable), missing)

        // A provider that fails in an unexpected way must not take the app down either.
        val odd = runBlocking { ModelImporter(store).import(ModelSource("z", 10) { throw IllegalArgumentException("Unknown URI") }) { _, _ -> } }
        assertEquals(TransferOutcome.Failed(TransferProblem.Unreadable), odd)
        assertNothingLeft(store)
    }

    @Test
    fun `a content uri is described by its provider and copied through the resolver`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val uri = Uri.parse("content://lectio.test.documents/tree/docs/gemma-pick.litertlm")
        shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))

        val source = ModelSource.of(context.contentResolver, uri)
        assertEquals("gemma-pick.litertlm", source.name)

        val store = store()
        val outcome = runBlocking { ModelImporter(store).import(source) { _, _ -> } }
        assertTrue(outcome.toString(), outcome is TransferOutcome.Done)
        assertArrayEquals(bytes, store.modelFile.readBytes())
        assertEquals("gemma-pick.litertlm", store.installed()?.name)
    }
}
