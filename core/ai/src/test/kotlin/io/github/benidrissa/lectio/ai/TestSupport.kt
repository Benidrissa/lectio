package io.github.benidrissa.lectio.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.benidrissa.lectio.model.AiModelInfo
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

internal class FakeSettings(wifiOnly: Boolean = true) : SettingsRepository {
    private val flow = MutableStateFlow(AppSettings(wifiOnlyDownloads = wifiOnly))
    override val settings: Flow<AppSettings> = flow

    override suspend fun current(): AppSettings = flow.value

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        flow.value = transform(flow.value)
    }
}

internal class FakeNetwork(var online: Boolean = true, var metered: Boolean = false) : NetworkState {
    override fun isOnline(): Boolean = online

    override fun isMetered(): Boolean = metered
}

/** A real AES-GCM cipher with a software key: the Keystore does not exist under Robolectric. */
internal class SoftwareCipher(private val key: SecretKey = newKey()) : AesGcmCipher({ key }) {
    var destroyed = 0
        private set

    override fun destroyKey() {
        destroyed++
    }

    companion object {
        fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
}

/** An engine that answers from a lambda and notes where it was called from. */
internal class FakeEngineFactory(var reply: (system: String?, prompt: String) -> String = { _, _ -> "Réponse du modèle." }) :
    LocalEngineFactory {
    val opens = AtomicInteger()
    val closes = AtomicInteger()
    val cancels = AtomicInteger()

    /** The model files the engine was opened on, in order. */
    val opened: MutableList<File> = Collections.synchronizedList(mutableListOf())
    val threads: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    val requests: MutableList<Triple<String?, String, Int>> = Collections.synchronizedList(mutableListOf())
    var contextTokens: Int? = null
    var openFailure: Throwable? = null
    var generateFailure: Throwable? = null
    var generateGate: (suspend () -> Unit)? = null

    override fun open(model: File, cacheDirectory: File, contextTokens: Int?): LocalEngine {
        threads += Thread.currentThread().name.substringBefore(" @")
        openFailure?.let { throw it }
        opens.incrementAndGet()
        opened += model
        this.contextTokens = contextTokens
        return object : LocalEngine {
            override suspend fun generate(system: String?, prompt: String, maxOutputTokens: Int, temperature: Float): String {
                threads += Thread.currentThread().name.substringBefore(" @")
                requests += Triple(system, prompt, maxOutputTokens)
                generateFailure?.let { throw it }
                generateGate?.invoke()
                return reply(system, prompt)
            }

            override fun cancel() {
                cancels.incrementAndGet()
            }

            override fun close() {
                threads += Thread.currentThread().name.substringBefore(" @")
                closes.incrementAndGet()
            }
        }
    }
}

internal fun modelBytes(size: Int, seed: Long = 7): ByteArray =
    ByteArray(size).also { java.util.Random(seed).nextBytes(it) }.also { ModelStore.MAGIC.copyInto(it) }

internal fun entryFor(bytes: ByteArray, url: String, id: String = "fake-model", contextTokens: Int? = null) =
    CatalogEntry(
        info = AiModelInfo(id, "Modèle d'essai", bytes.size.toLong(), "Apache 2.0", "Note.", 1),
        url = url,
        contextTokens = contextTokens,
    )

/**
 * A server that serves [bytes] the way Hugging Face's CDN does: with `Range` and `ETag`. [honorRange] false makes it ignore ranges
 * (always 200 with everything). [cutFirst] makes the first response drop the connection half way through its body.
 */
internal class ModelServer(
    private val bytes: ByteArray,
    private val honorRange: Boolean = true,
    private val etag: String = "\"abc123\"",
    private val cutFirst: Boolean = false,
    private val status: Int? = null,
    /** Bytes per 100 ms, to make a download slow enough to be interrupted. Null is as fast as the machine allows. */
    private val throttle: Long? = null,
) : Dispatcher() {
    val requests: MutableList<RecordedRequest> = Collections.synchronizedList(mutableListOf())
    private val served = AtomicInteger()

    override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        val count = served.getAndIncrement()
        status?.let { return MockResponse().setResponseCode(it) }
        val range = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toLongOrNull()
        val ifRange = request.getHeader("If-Range")
        val start = if (honorRange && range != null && (ifRange == null || ifRange == etag)) range.toInt() else 0
        if (start >= bytes.size) {
            return MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */${bytes.size}")
        }
        val response =
            MockResponse()
                .setResponseCode(if (start > 0) 206 else 200)
                .setHeader("ETag", etag)
                .setHeader("Accept-Ranges", "bytes")
                .setBody(Buffer().write(bytes, start, bytes.size - start))
        if (start > 0) response.setHeader("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
        if (count == 0 && cutFirst) response.setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        throttle?.let { response.throttleBody(it, 100, java.util.concurrent.TimeUnit.MILLISECONDS) }
        return response
    }
}

/** Everything a test of [LectioAi] needs, wired to fakes and to a local server standing in for Anthropic. */
internal class Harness(
    val server: MockWebServer = MockWebServer(),
    val device: DeviceProfile = DeviceProfile(is64Bit = true, totalMemoryBytes = 8_000_000_000L),
    val network: FakeNetwork = FakeNetwork(),
    val settings: FakeSettings = FakeSettings(),
    val engines: FakeEngineFactory = FakeEngineFactory(),
    val freeBytes: () -> Long = { Long.MAX_VALUE / 4 },
    answerTimeoutMillis: Long = 60_000,
    cloudTimeouts: CloudTimeouts = CloudTimeouts(),
    val entries: List<CatalogEntry> = ModelCatalog.build(AiTexts(ApplicationProvider.getApplicationContext())),
    downloadAttempts: Int = 3,
    cipherOverride: SecretCipher? = null,
) {
    private val attempts = downloadAttempts
    val context: Context = ApplicationProvider.getApplicationContext()
    val directory: File = Files.createTempDirectory("lectio-ai-test").toFile()
    val texts = AiTexts(context)
    val cipher: SecretCipher = cipherOverride ?: SoftwareCipher()
    private val prefsName = "test_" + SecureRandom().nextInt(Int.MAX_VALUE)
    val preferences = AiPreferences(context.getSharedPreferences(prefsName, Context.MODE_PRIVATE))
    val secretPreferences = context.getSharedPreferences("${prefsName}_secret", Context.MODE_PRIVATE)
    val keys = CloudKeyStore(secretPreferences, cipher)
    val store = ModelStore(File(directory, "ai"), freeBytes = { freeBytes() })
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "test-worker").apply { isDaemon = true } }
    val runner = LocalRunner({ engines }, worker.asCoroutineDispatcher(), texts, answerTimeoutMillis)
    val cloud = ClaudeCloud(
        texts,
        baseUrl = server.url("/").toString().trimEnd('/'),
        timeouts = cloudTimeouts,
        maxRetries = 0,
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The time the module dates the giving and the removal of the key with. */
    var now: Long = 1_800_000_000_000L

    fun build(keys: CloudKeyStore = this.keys): LectioAi =
        LectioAi.create(
            LectioAi.Parts(
                settings = settings,
                texts = texts,
                entries = entries,
                resolverSource = { context.contentResolver },
                device = device,
                network = network,
                store = store,
                preferences = preferences,
                keys = keys,
                cloud = cloud,
                runner = runner,
                downloader = ModelDownloader(OkHttpClient(), store, retryDelayMillis = 0, maxAttempts = attempts),
                scope = scope,
                io = Dispatchers.IO,
                clock = { now },
            ),
        )

    /** Puts a model in place as if it had been downloaded. */
    fun installModel(id: String = ModelCatalog.GEMMA_ID, size: Int = 4096) {
        store.directory.mkdirs()
        val bytes = modelBytes(size)
        store.partFile.writeBytes(bytes)
        check(store.commit(InstalledMeta(id, "Modèle", bytes.size.toLong())) is CommitResult.Done)
    }

    fun close() {
        scope.cancel()
        worker.shutdownNow()
        server.shutdown()
        directory.deleteRecursively()
    }
}

internal suspend fun <T> Flow<T>.awaitFirst(timeoutMillis: Long = 15_000, predicate: (T) -> Boolean): T =
    withTimeout(timeoutMillis) { first(predicate) }

internal val cloudReplyJson =
    """
    {"id":"msg_01","type":"message","role":"assistant","model":"claude-opus-5-5",
     "content":[{"type":"text","text":"Paris."}],
     "stop_reason":"end_turn","stop_sequence":null,
     "usage":{"input_tokens":10,"output_tokens":5}}
    """.trimIndent()

internal fun cloudReply(json: String = cloudReplyJson): MockResponse =
    MockResponse().setHeader("content-type", "application/json").setBody(json)
