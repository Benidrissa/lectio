package io.github.benidrissa.lectio.speech

import io.github.benidrissa.lectio.speech.catalog.EngineFamily
import io.github.benidrissa.lectio.speech.catalog.ModelPackage
import io.github.benidrissa.lectio.speech.embedded.ArchiveUnpacker
import io.github.benidrissa.lectio.speech.embedded.DownloadFailure
import io.github.benidrissa.lectio.speech.embedded.DownloadResult
import io.github.benidrissa.lectio.speech.embedded.ModelDownloader
import io.github.benidrissa.lectio.speech.embedded.ModelStore
import io.github.benidrissa.lectio.speech.embedded.NetworkMonitor
import io.github.benidrissa.lectio.speech.embedded.UnsafeArchiveException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/** A `.tar.bz2` built in memory: [files] are `path to content`, written under [root]. */
private fun tarBz2(root: String, files: Map<String, ByteArray>, extra: (TarArchiveOutputStream) -> Unit = {}): ByteArray {
    val out = ByteArrayOutputStream()
    TarArchiveOutputStream(BZip2CompressorOutputStream(out)).use { tar ->
        tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
        tar.putArchiveEntry(TarArchiveEntry("$root/").also { it.size = 0 })
        tar.closeArchiveEntry()
        for ((path, bytes) in files) {
            tar.putArchiveEntry(TarArchiveEntry("$root/$path").also { it.size = bytes.size.toLong() })
            tar.write(bytes)
            tar.closeArchiveEntry()
        }
        extra(tar)
    }
    return out.toByteArray()
}

private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

// Random bytes do not compress: the archive is as big as its content, which a throttled download then takes time to send.
private fun filler(size: Int, seed: Int): ByteArray = ByteArray(size).also { java.util.Random(seed.toLong()).nextBytes(it) }

class ArchiveUnpackerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun archive(bytes: ByteArray): File = File(temp.root, "a.tar.bz2").also { it.writeBytes(bytes) }

    @Test
    fun `files are unpacked below the target, without the top-level directory`() {
        val a = archive(tarBz2("pkg", mapOf("model.onnx" to filler(5_000, 1), "espeak-ng-data/fr_dict" to filler(300, 2), "tokens.txt" to "a 1".toByteArray())))
        val target = File(temp.root, "out")
        val progress = mutableListOf<Float>()
        ArchiveUnpacker.unpack(a, target, "pkg", 1_000_000) { progress += it }
        assertEquals(5_000L, File(target, "model.onnx").length())
        assertEquals(300L, File(target, "espeak-ng-data/fr_dict").length())
        assertEquals("a 1", File(target, "tokens.txt").readText())
        assertFalse(File(target, "pkg").exists())
        assertEquals(1f, progress.last())
        assertTrue(progress.zipWithNext().all { (x, y) -> y >= x })
    }

    @Test
    fun `an entry that climbs out of the target is refused and nothing is written outside`() {
        val a = archive(tarBz2("pkg", mapOf("ok.txt" to "x".toByteArray())) { tar ->
            tar.putArchiveEntry(TarArchiveEntry("pkg/../../evil.txt").also { it.size = 4 })
            tar.write("evil".toByteArray())
            tar.closeArchiveEntry()
        })
        val target = File(temp.newFolder("sandbox"), "out")
        try {
            ArchiveUnpacker.unpack(a, target, "pkg", 1_000_000)
            fail("should have been refused")
        } catch (_: UnsafeArchiveException) {
        }
        assertFalse(File(temp.root, "evil.txt").exists())
        assertFalse(File(target.parentFile, "evil.txt").exists())
    }

    @Test
    fun `an absolute path, a backslash path and an entry outside the root are refused`() {
        for (name in listOf("/etc/evil.txt", "pkg\\..\\evil.txt", "other/file.txt")) {
            val a = archive(tarBz2("pkg", emptyMap()) { tar ->
                tar.putArchiveEntry(TarArchiveEntry(name).also { it.size = 1 })
                tar.write(1)
                tar.closeArchiveEntry()
            })
            try {
                ArchiveUnpacker.unpack(a, File(temp.root, "o-${name.hashCode()}"), "pkg", 1_000_000)
                fail("$name should have been refused")
            } catch (_: UnsafeArchiveException) {
            }
        }
    }

    @Test
    fun `a symbolic link is refused`() {
        val a = archive(tarBz2("pkg", emptyMap()) { tar ->
            tar.putArchiveEntry(TarArchiveEntry("pkg/link", TarArchiveEntry.LF_SYMLINK).also { it.linkName = "/etc/passwd" })
            tar.closeArchiveEntry()
        })
        try {
            ArchiveUnpacker.unpack(a, File(temp.root, "o"), "pkg", 1_000_000)
            fail("should have been refused")
        } catch (_: UnsafeArchiveException) {
        }
    }

    @Test
    fun `an archive that unpacks to more than announced is refused`() {
        val a = archive(tarBz2("pkg", mapOf("big.bin" to ByteArray(200_000))))
        try {
            ArchiveUnpacker.unpack(a, File(temp.root, "o"), "pkg", 50_000)
            fail("should have been refused")
        } catch (_: UnsafeArchiveException) {
        }
    }

    @Test
    fun `relative paths are worked out and checked`() {
        assertEquals("a/b.txt", ArchiveUnpacker.relativePath("pkg/a/b.txt", "pkg"))
        assertEquals("a/b.txt", ArchiveUnpacker.relativePath("./pkg/a/./b.txt", "pkg"))
        assertEquals(null, ArchiveUnpacker.relativePath("pkg/", "pkg"))
    }
}

class ModelDownloaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var store: ModelStore
    private val requests = CopyOnWriteArrayList<RecordedRequest>()

    private val content = mapOf("model.onnx" to filler(150_000, 7), "tokens.txt" to "a 1\nb 2\n".toByteArray())
    private val archive = tarBz2("pkg", content)

    @Volatile private var honourRange = true

    @Volatile private var status = 200

    @Volatile private var body: ByteArray = archive

    @Volatile private var throttle = false

    private class FakeNetwork(var unmetered: Boolean = true, var online: Boolean = true) : NetworkMonitor {
        override fun isUnmetered() = unmetered

        override fun isOnline() = online
    }

    private val network = FakeNetwork()

    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request
                    if (status != 200) return MockResponse().setResponseCode(status)
                    val data = body
                    val range = request.getHeader("Range")?.let { Regex("bytes=(\\d+)-").find(it)?.groupValues?.get(1)?.toInt() }
                    val response =
                        if (range != null && honourRange) {
                            if (range >= data.size) {
                                MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */${data.size}")
                            } else {
                                MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $range-${data.size - 1}/${data.size}")
                                    .setBody(Buffer().write(data, range, data.size - range))
                            }
                        } else {
                            MockResponse().setResponseCode(200).setBody(Buffer().write(data))
                        }
                    return if (throttle) response.throttleBody(20_000, 100, java.util.concurrent.TimeUnit.MILLISECONDS) else response
                }
            }
        server.start()
        store = ModelStore(File(temp.root, "voices"))
    }

    @After
    fun stop() {
        runCatching { server.shutdown() }
    }

    private fun pack(
        sha: String = sha256(archive),
        size: Long = archive.size.toLong(),
        required: List<String> = listOf("model.onnx", "tokens.txt"),
    ) =
        ModelPackage(
            id = "test-pack",
            family = EngineFamily.PIPER_VITS,
            url = server.url("/pkg.tar.bz2").toString(),
            archiveRoot = "pkg",
            archiveBytes = size,
            unpackedBytes = content.values.sumOf { it.size.toLong() },
            sha256 = sha,
            requiredFiles = required,
            modelFile = "model.onnx",
            sampleRate = 22_050,
        )

    private fun downloader(free: Long = Long.MAX_VALUE) = ModelDownloader(OkHttpClient(), store, network, freeSpace = { free }, io = Dispatchers.IO)

    private fun download(p: ModelPackage = pack(), allowMetered: Boolean = false, free: Long = Long.MAX_VALUE, progress: MutableList<Float> = mutableListOf()): DownloadResult =
        runBlocking { withTimeout(60_000) { downloader(free).download(p, allowMetered) { progress += it } } }

    @Test
    fun `a model is downloaded, checked, unpacked and installed`() {
        val progress = mutableListOf<Float>()
        val result = download(progress = progress)
        assertEquals(DownloadResult.Success, result)
        assertTrue(store.isReady("test-pack"))
        assertEquals(150_000L, File(store.dir("test-pack"), "model.onnx").length())
        assertTrue(File(store.dir("test-pack"), ModelStore.READY_MARKER).isFile)
        // Nothing is left over: no partial archive, no staging directory.
        assertFalse(store.partialFile(pack()).exists())
        assertFalse(store.stagingDir("test-pack").exists())
        assertEquals(1f, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> b >= a - 1e-6f })
        assertTrue(progress.any { it in 0.05f..0.95f })
        assertEquals(1, requests.size)
    }

    @Test
    fun `an interrupted download is resumed with a Range request`() {
        val part = store.partialFile(pack())
        part.parentFile?.mkdirs()
        val cut = archive.size / 3
        part.writeBytes(archive.copyOfRange(0, cut))
        val result = download()
        assertEquals(DownloadResult.Success, result)
        assertEquals("bytes=$cut-", requests.single().getHeader("Range"))
        assertTrue(store.isReady("test-pack"))
        assertEquals(content.getValue("tokens.txt").toList(), File(store.dir("test-pack"), "tokens.txt").readBytes().toList())
    }

    @Test
    fun `a server that ignores the range sends everything again and the partial file is replaced`() {
        honourRange = false
        val part = store.partialFile(pack())
        part.parentFile?.mkdirs()
        part.writeBytes(ByteArray(1_000) { 9 }) // junk that must not end up in the file
        assertEquals(DownloadResult.Success, download())
        assertTrue(store.isReady("test-pack"))
    }

    @Test
    fun `a partial file that is not the start of this archive fails the checksum and is deleted`() {
        val part = store.partialFile(pack())
        part.parentFile?.mkdirs()
        part.writeBytes(ByteArray(1_000) { 9 })
        val result = download()
        assertEquals(DownloadResult.Failed(DownloadFailure.CORRUPT, "checksum differs"), result)
        assertFalse(part.exists())
        assertFalse(store.isReady("test-pack"))
    }

    @Test
    fun `a metered connection is refused unless the person allowed it, without any request`() {
        network.unmetered = false
        val refused = download(allowMetered = false)
        assertEquals(DownloadResult.Failed(DownloadFailure.METERED), refused)
        assertTrue(requests.isEmpty())
        assertFalse(store.isReady("test-pack"))
        assertEquals(DownloadResult.Success, download(allowMetered = true))
        assertTrue(store.isReady("test-pack"))
    }

    @Test
    fun `no connection at all is a network failure, not a metered one`() {
        network.online = false
        network.unmetered = false
        val r = download(allowMetered = true) as DownloadResult.Failed
        assertEquals(DownloadFailure.NETWORK, r.reason)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `not enough free space is refused before anything is downloaded`() {
        val r = download(free = 1_000L) as DownloadResult.Failed
        assertEquals(DownloadFailure.NO_SPACE, r.reason)
        assertTrue(r.bytes > archive.size)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `a wrong checksum deletes the download and installs nothing`() {
        val r = download(pack(sha = "0".repeat(64)))
        assertEquals(DownloadFailure.CORRUPT, (r as DownloadResult.Failed).reason)
        assertFalse(store.partialFile(pack()).exists())
        assertFalse(store.isReady("test-pack"))
        assertFalse(store.stagingDir("test-pack").exists())
    }

    @Test
    fun `an archive that lacks a file the catalogue lists is refused`() {
        val r = download(pack(required = listOf("model.onnx", "tokens.txt", "espeak-ng-data/phontab")))
        assertEquals(DownloadFailure.CORRUPT, (r as DownloadResult.Failed).reason)
        assertFalse(store.isReady("test-pack"))
        assertFalse(store.dir("test-pack").exists())
    }

    @Test
    fun `an archive that tries to escape the target installs nothing and writes nothing outside`() {
        val evil =
            tarBz2("pkg", content) { tar ->
                tar.putArchiveEntry(TarArchiveEntry("pkg/../../escaped.txt").also { it.size = 3 })
                tar.write("bad".toByteArray())
                tar.closeArchiveEntry()
            }
        body = evil
        val r = download(pack(sha = sha256(evil), size = evil.size.toLong()))
        assertEquals(DownloadFailure.CORRUPT, (r as DownloadResult.Failed).reason)
        assertFalse(store.isReady("test-pack"))
        assertFalse(File(temp.root, "escaped.txt").exists())
        assertFalse(File(store.root.parentFile, "escaped.txt").exists())
        assertFalse(store.stagingDir("test-pack").exists())
    }

    @Test
    fun `a server error is a network failure and keeps the partial file for later`() {
        status = 503
        val r = download() as DownloadResult.Failed
        assertEquals(DownloadFailure.NETWORK, r.reason)
        assertFalse(store.isReady("test-pack"))
    }

    @Test
    fun `a short answer is a network failure and the partial archive is kept to be resumed`() {
        body = archive.copyOfRange(0, archive.size / 2)
        // The server announces fewer bytes than the catalogue: the file is not complete.
        val r = download() as DownloadResult.Failed
        assertEquals(DownloadFailure.NETWORK, r.reason)
        assertTrue(store.partialBytes(pack()) in 1 until archive.size)
        assertFalse(store.isReady("test-pack"))
        // The next try resumes and completes.
        body = archive
        assertEquals(DownloadResult.Success, download())
        assertEquals("bytes=${archive.size / 2}-", requests.last().getHeader("Range"))
    }

    @Test
    fun `cancelling stops the transfer and leaves no half voice`() {
        throttle = true
        val started = CompletableDeferred<Unit>()
        val finished = runBlocking {
            val job =
                launch(Dispatchers.IO) {
                    downloader().download(pack(), allowMetered = false) { if (it > 0.05f) started.complete(Unit) }
                }
            withTimeout(30_000) { started.await() }
            job.cancelAndJoin()
            true
        }
        assertTrue(finished)
        assertFalse(store.isReady("test-pack"))
        assertFalse(store.dir("test-pack").exists())
        assertFalse(store.stagingDir("test-pack").exists())
        // The person gave up: discarding removes the partial archive as well.
        assertNotNull(store.partialFile(pack()))
        store.discard(pack())
        assertFalse(store.partialFile(pack()).exists())
    }

    @Test
    fun `an installed model can be deleted`() {
        download()
        assertTrue(store.isReady("test-pack"))
        store.delete("test-pack")
        assertFalse(store.dir("test-pack").exists())
        assertFalse(store.isReady("test-pack"))
    }

    @Test
    fun `leftovers of a crash in staging are cleaned but partial downloads are kept`() {
        val staging = File(store.stagingDir("x"), "half.bin")
        staging.parentFile?.mkdirs()
        staging.writeBytes(ByteArray(10))
        val part = store.partialFile(pack())
        part.parentFile?.mkdirs()
        part.writeBytes(ByteArray(10))
        store.cleanLeftovers()
        assertFalse(staging.exists())
        assertTrue(part.exists())
    }
}
