package io.github.benidrissa.lectio.ai

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.LlmDocument
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmImage
import io.github.benidrissa.lectio.model.LlmTurn
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LectioAiTest {
    private val harnesses = mutableListOf<Harness>()
    private val key = "sk-ant-api03-AbCdEf-0123456789"
    private val request = LlmRequest(system = "Sois bref.", prompt = "Que veut dire « lire » ?", maxOutputTokens = 200)

    @After
    fun tearDown() {
        harnesses.forEach { it.close() }
    }

    private fun harness(
        device: DeviceProfile = DeviceProfile(true, 8_000_000_000L),
        entries: List<CatalogEntry>? = null,
        downloadAttempts: Int = 3,
        freeBytes: () -> Long = { Long.MAX_VALUE / 4 },
        cipher: SecretCipher? = null,
        engines: FakeEngineFactory = FakeEngineFactory(),
        network: FakeNetwork = FakeNetwork(),
        settings: FakeSettings = FakeSettings(),
        server: MockWebServer = MockWebServer(),
    ): Harness {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val h =
            Harness(
                server = server,
                device = device,
                engines = engines,
                network = network,
                settings = settings,
                freeBytes = freeBytes,
                entries = entries ?: ModelCatalog.build(AiTexts(context)),
                downloadAttempts = downloadAttempts,
                cipherOverride = cipher,
            )
        harnesses += h
        return h
    }

    private fun <T> run(block: suspend CoroutineScope.() -> T): T = runBlocking { withTimeout(90_000) { block() } }

    private fun LectioAi.failure(): LlmException =
        runBlocking {
            try {
                complete(request)
                throw AssertionError("expected an LlmException")
            } catch (e: LlmException) {
                e
            }
        }

    private fun expected(preference: AiPreference, local: Boolean, cloud: Boolean): AiEngineKind? =
        when (preference) {
            AiPreference.RULES_ONLY -> null
            AiPreference.LOCAL_ONLY -> if (local) AiEngineKind.LOCAL_MODEL else null
            AiPreference.CLOUD -> if (cloud) AiEngineKind.CLOUD else null
            AiPreference.AUTO -> if (local) AiEngineKind.LOCAL_MODEL else if (cloud) AiEngineKind.CLOUD else null
        }

    // ---- who answers ----------------------------------------------------------------------------------------------------

    @Test
    fun `a fresh install has the cloud off and nothing installed`() {
        val h = harness()
        val ai = h.build()
        run {
            assertNull(ai.ready())
            val status = ai.status.value
            assertTrue(status.localSupported)
            assertNull(status.installedModel)
            assertNull(status.downloadProgress)
            assertNull(status.downloadingModelId)
            assertFalse(status.cloudKeySet)
            assertFalse(status.cloudConsent)
            assertEquals("claude-opus-5-5", status.cloudModel)
            assertEquals(AiPreference.AUTO, status.preference)
            assertFalse(status.busy)
            assertNull(status.lastError)
        }
        assertEquals(listOf("gemma-4-e4b", "gemma-4-e2b", "qwen2.5-1.5b"), ai.catalog.map { it.id })
    }

    @Test
    fun `the preference decides who answers in every combination, and only the one chosen is used`() {
        for (preference in AiPreference.entries) for (local in listOf(false, true)) for (key in listOf(false, true)) for (consent in listOf(false, true)) {
            val label = "preference=$preference local=$local key=$key consent=$consent"
            val h = harness()
            if (local) h.installModel()
            val ai = h.build()
            h.server.enqueue(cloudReply())
            run {
                if (key) ai.setCloudKey(this@LectioAiTest.key)
                ai.setCloudConsent(consent)
                ai.setPreference(preference)

                val want = expected(preference, local, cloud = key && consent)
                assertEquals(label, want, ai.ready())
                when (want) {
                    AiEngineKind.LOCAL_MODEL -> {
                        val reply = ai.complete(request)
                        assertEquals(label, AiEngineKind.LOCAL_MODEL, reply.engine)
                        assertEquals(label, 1, h.engines.requests.size)
                        assertEquals(label, 0, h.server.requestCount)
                    }
                    AiEngineKind.CLOUD -> {
                        val reply = ai.complete(request)
                        assertEquals(label, AiEngineKind.CLOUD, reply.engine)
                        assertEquals(label, "Paris.", reply.text)
                        assertEquals(label, 1, h.server.requestCount)
                        assertEquals(label, 0, h.engines.opens.get())
                    }
                    else -> {
                        val failure = ai.failure()
                        assertEquals(label, LlmFailure.NOT_READY, failure.failure)
                        assertEquals(label, 0, h.server.requestCount)
                        assertEquals(label, 0, h.engines.opens.get())
                    }
                }
            }
            h.close()
            harnesses.remove(h)
        }
    }

    @Test
    fun `without the person's agreement nothing ever reaches the network`() {
        val h = harness()
        val ai = h.build()
        h.server.enqueue(cloudReply())
        run {
            ai.setCloudKey(key)
            for (preference in AiPreference.entries) {
                ai.setPreference(preference)
                assertNull(ai.ready())
                assertEquals(LlmFailure.NOT_READY, ai.failure().failure)
                assertTrue(ai.selfTest().isFailure)
            }
            // Agreeing and then taking it back is the same as never agreeing.
            ai.setPreference(AiPreference.CLOUD)
            ai.setCloudConsent(true)
            assertEquals(AiEngineKind.CLOUD, ai.ready())
            ai.setCloudConsent(false)
            assertNull(ai.ready())
            assertEquals(LlmFailure.NOT_READY, ai.failure().failure)
        }
        assertEquals(0, h.server.requestCount)
    }

    @Test
    fun `a phone model is never replaced by the cloud under LOCAL_ONLY and the cloud never answers a RULES_ONLY person`() {
        val h = harness()
        val ai = h.build()
        h.server.enqueue(cloudReply())
        run {
            ai.setCloudKey(key)
            ai.setCloudConsent(true)
            ai.setPreference(AiPreference.LOCAL_ONLY)
            assertNull(ai.ready())
            ai.setPreference(AiPreference.RULES_ONLY)
            assertNull(ai.ready())
            assertEquals(LlmFailure.NOT_READY, ai.failure().failure)
        }
        assertEquals(0, h.server.requestCount)
    }

    @Test
    fun `choices, consent and key survive a restart`() {
        val h = harness()
        h.installModel(ModelCatalog.QWEN_ID)
        run {
            val first = h.build()
            first.setCloudKey(key)
            first.setCloudConsent(true)
            first.setPreference(AiPreference.CLOUD)

            val second = h.build()
            val status = second.status.awaitFirst { it.cloudKeySet }
            assertTrue(status.cloudConsent)
            assertEquals(AiPreference.CLOUD, status.preference)
            assertEquals(ModelCatalog.QWEN_ID, status.installedModel?.id)
            assertEquals(AiEngineKind.CLOUD, second.ready())
        }
    }

    // ---- the cloud ------------------------------------------------------------------------------------------------------

    @Test
    fun `the cloud call uses the stored key, and a new key replaces it`() {
        val h = harness()
        val ai = h.build()
        h.server.enqueue(cloudReply())
        h.server.enqueue(cloudReply())
        run {
            ai.setCloudKey("  $key \n")
            ai.setCloudConsent(true)
            ai.setPreference(AiPreference.CLOUD)
            val reply = ai.complete(request)
            assertEquals(AiEngineKind.CLOUD, reply.engine)
            assertEquals("claude-opus-5-5", reply.model)
            assertEquals(key, h.server.takeRequest(40, TimeUnit.SECONDS)?.getHeader("x-api-key"))

            ai.setCloudKey("sk-ant-api03-another")
            ai.complete(request)
            assertEquals("sk-ant-api03-another", h.server.takeRequest(40, TimeUnit.SECONDS)?.getHeader("x-api-key"))
        }
    }

    @Test
    fun `the key is stored encrypted, never shown, and erased with null`() {
        val h = harness()
        val ai = h.build()
        run {
            ai.setCloudKey(key)
            assertTrue(ai.status.value.cloudKeySet)
            assertTrue(h.keys.hasKey())
            assertFalse(h.secretPreferences.all.values.joinToString().contains(key))
            assertFalse(ai.status.value.toString().contains(key))

            ai.setCloudKey(null)
            assertFalse(ai.status.value.cloudKeySet)
            assertFalse(h.keys.hasKey())
            assertTrue(h.secretPreferences.all.isEmpty())
            assertEquals(1, (h.cipher as SoftwareCipher).destroyed)

            ai.setCloudKey(key)
            ai.setCloudKey("   ")
            assertFalse(ai.status.value.cloudKeySet)
        }
    }

    @Test
    fun `a key that cannot be an HTTP header value is refused with a French message`() {
        val h = harness()
        val ai = h.build()
        run {
            for (bad in listOf("sk ant key", "clé-secrète", "sk-ant- x", "line\nbreak")) {
                ai.setCloudKey(bad)
                assertFalse(bad, ai.status.value.cloudKeySet)
                assertEquals(AiTexts(h.context).get(R.string.ai_error_key_format), ai.status.value.lastError)
            }
            assertFalse(h.keys.hasKey())
        }
    }

    @Test
    fun `a failing key storage is reported and the key is not kept`() {
        val failing =
            object : SecretCipher {
                override fun encrypt(plain: ByteArray): ByteArray = throw java.security.GeneralSecurityException("no keystore")

                override fun decrypt(sealed: ByteArray): ByteArray = throw java.security.GeneralSecurityException("no keystore")

                override fun destroyKey() = Unit
            }
        val h = harness(cipher = failing)
        val ai = h.build()
        run {
            ai.setCloudKey(key)
            assertFalse(ai.status.value.cloudKeySet)
            assertEquals(AiTexts(h.context).get(R.string.ai_error_key_storage), ai.status.value.lastError)
        }
    }

    @Test
    fun `a stored key that can no longer be read is dropped without any network call`() {
        val h = harness()
        h.server.enqueue(cloudReply())
        run {
            val first = h.build()
            first.setCloudKey(key)
            first.setCloudConsent(true)
            // The phone's key is gone (as after restoring the app on another phone): a new cipher cannot read the old ciphertext.
            val second = h.build(CloudKeyStore(h.secretPreferences, SoftwareCipher()))
            second.status.awaitFirst { it.cloudKeySet }
            val failure = second.failure()
            assertEquals(LlmFailure.UNAUTHORIZED, failure.failure)
            assertFalse(second.status.value.cloudKeySet)
            assertNull(second.ready())
        }
        assertEquals(0, h.server.requestCount)
    }

    @Test
    fun `taking back the agreement stops a request already on its way`() {
        val h = harness()
        val ai = h.build()
        h.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        run {
            ai.setCloudKey(key)
            ai.setCloudConsent(true)
            val call = async(Dispatchers.Default) { runCatching { ai.complete(request) } }
            assertNotNull(h.server.takeRequest(40, TimeUnit.SECONDS))

            ai.setCloudConsent(false)
            val outcome = withTimeout(20_000) { call.await() }
            val failure = outcome.exceptionOrNull() as LlmException
            assertEquals(LlmFailure.NOT_READY, failure.failure)
            assertEquals(AiTexts(h.context).get(R.string.ai_error_cloud_withdrawn), failure.message)
            assertFalse(ai.status.value.busy)
        }
    }

    @Test
    fun `removing the key stops a request already on its way`() {
        val h = harness()
        val ai = h.build()
        h.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        run {
            ai.setCloudKey(key)
            ai.setCloudConsent(true)
            val call = async(Dispatchers.Default) { runCatching { ai.complete(request) } }
            assertNotNull(h.server.takeRequest(40, TimeUnit.SECONDS))
            ai.setCloudKey(null)
            val failure = withTimeout(20_000) { call.await() }.exceptionOrNull() as LlmException
            assertEquals(AiTexts(h.context).get(R.string.ai_error_cloud_key_removed), failure.message)
        }
    }

    @Test
    fun `a cloud error reaches the caller as a failure and the status as a French sentence`() {
        val h = harness()
        val ai = h.build()
        h.server.enqueue(MockResponse().setResponseCode(401).setHeader("x-should-retry", "false").setBody("""{"type":"error","error":{"type":"authentication_error","message":"invalid"}}"""))
        run {
            ai.setCloudKey(key)
            ai.setCloudConsent(true)
            val failure = ai.failure()
            assertEquals(LlmFailure.UNAUTHORIZED, failure.failure)
            assertEquals(AiTexts(h.context).get(R.string.ai_error_cloud_unauthorized), ai.status.value.lastError)
            assertFalse(ai.status.value.busy)

            h.server.enqueue(cloudReply())
            ai.complete(request)
            assertNull("a success clears the last error", ai.status.value.lastError)
        }
    }

    @Test
    fun `a request that names its route neither sets nor clears the error of question writing`() {
        val h = harness()
        val ai = h.build()
        h.server.enqueue(MockResponse().setResponseCode(401).setHeader("x-should-retry", "false").setBody("""{"type":"error","error":{"type":"authentication_error","message":"invalid"}}"""))
        run {
            ai.setCloudKey(key)
            ai.setCloudConsent(true)
            ai.failure()
            val questionError = ai.status.value.lastError
            assertNotNull(questionError)

            // A success on a named route does not clear it...
            h.server.enqueue(cloudReply())
            ai.complete(request.copy(route = LlmRoute.CLOUD))
            assertEquals(questionError, ai.status.value.lastError)

            // ... and a failure on a named route does not replace it.
            h.server.enqueue(MockResponse().setResponseCode(429).setHeader("x-should-retry", "false").setBody("""{"type":"error","error":{"type":"rate_limit_error","message":"slow"}}"""))
            assertEquals(LlmFailure.RATE_LIMITED, runCatching { ai.complete(request.copy(route = LlmRoute.CLOUD)) }.exceptionOrNull().let { (it as LlmException).failure })
            assertEquals(questionError, ai.status.value.lastError)
            assertFalse(ai.status.value.busy)
        }
    }

    @Test
    fun `the self test asks one short question in French and returns the reply or the failure`() {
        val h = harness()
        h.engines.reply = { system, prompt -> "Paris. (${system.orEmpty().length > 0}, $prompt)" }
        h.installModel()
        val ai = h.build()
        run {
            val result = ai.selfTest()
            assertTrue(result.isSuccess)
            assertEquals(AiEngineKind.LOCAL_MODEL, result.getOrThrow().engine)
            assertTrue(result.getOrThrow().text.contains("Quelle est la capitale de la France ?"))
            assertTrue(h.engines.requests.single().third <= 128)
        }

        val none = harness().build()
        run {
            val result = none.selfTest()
            assertTrue(result.isFailure)
            assertEquals(LlmFailure.NOT_READY, (result.exceptionOrNull() as LlmException).failure)
        }
    }

    @Test
    fun `the self test goes to the cloud when only the cloud is ready`() {
        val h = harness()
        h.server.enqueue(cloudReply())
        val ai = h.build()
        run {
            ai.setCloudKey(key)
            ai.setCloudConsent(true)
            val result: Result<LlmReply> = ai.selfTest()
            assertEquals(AiEngineKind.CLOUD, result.getOrThrow().engine)
        }
        assertTrue(h.server.takeRequest().body.readUtf8().contains("Quelle est la capitale de la France"))
    }

    // ---- the model on the phone -----------------------------------------------------------------------------------------

    @Test
    fun `answers from the phone carry the model, set busy while working and clear the error`() {
        val h = harness()
        h.installModel(ModelCatalog.GEMMA_ID)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        h.engines.generateGate = { gate.await() }
        val ai = h.build()
        run {
            val call = async(Dispatchers.Default) { ai.complete(request) }
            ai.status.awaitFirst { it.busy }
            gate.complete(Unit)
            val reply = withTimeout(10_000) { call.await() }
            ai.status.awaitFirst { !it.busy }

            assertEquals(AiEngineKind.LOCAL_MODEL, reply.engine)
            assertEquals(ModelCatalog.GEMMA_ID, reply.model)
            assertEquals("Réponse du modèle.", reply.text)
            assertNull(ai.status.value.lastError)
            // The context size of the catalogue entry goes to the engine.
            assertEquals(8192, h.engines.contextTokens)
        }
    }

    @Test
    fun `an imported model has no known context size and is named after its file`() {
        val h = harness()
        h.installModel(ModelCatalog.IMPORTED_ID)
        val ai = h.build()
        run {
            val reply = ai.complete(request)
            assertTrue(reply.model, reply.model.startsWith("imported:"))
            assertNull(h.engines.contextTokens)
            assertEquals(ModelCatalog.IMPORTED_ID, ai.status.value.installedModel?.id)
        }
    }

    @Test
    fun `a failure of the engine is a French error in the status and the caller gets the failure`() {
        val h = harness()
        h.installModel()
        h.engines.generateFailure = RuntimeException("native crash report")
        val ai = h.build()
        run {
            val failure = ai.failure()
            assertEquals(LlmFailure.OTHER, failure.failure)
            assertEquals(failure.message, ai.status.value.lastError)
            assertEquals(AiTexts(h.context).get(R.string.ai_error_local_reply), ai.status.value.lastError)
            assertFalse(ai.status.value.busy)
        }
    }

    @Test
    fun `memory pressure on a model that is out of memory is reported as such`() {
        val h = harness()
        h.installModel()
        h.engines.generateFailure = OutOfMemoryError()
        val ai = h.build()
        assertEquals(LlmFailure.OUT_OF_MEMORY, ai.failure().failure)
    }

    @Test
    fun `a missing native library switches the phone model off for good`() {
        val h = harness()
        h.installModel()
        h.engines.openFailure = UnsatisfiedLinkError("no liblitertlm_jni.so")
        val ai = h.build()
        run {
            assertEquals(AiEngineKind.LOCAL_MODEL, ai.ready())
            assertEquals(LlmFailure.NOT_READY, ai.failure().failure)
            assertFalse(ai.status.value.localSupported)
            assertNull(ai.ready())
        }
    }

    @Test
    fun `a phone that cannot run the model never offers it, whatever is installed, and refuses the download`() {
        val h = harness(device = DeviceProfile(is64Bit = false, totalMemoryBytes = 12_000_000_000L))
        h.installModel()
        val ai = h.build()
        run {
            assertFalse(ai.status.value.localSupported)
            assertNull(ai.ready())
            ai.downloadModel(ModelCatalog.GEMMA_ID, allowMetered = true)
            assertEquals(AiTexts(h.context).get(R.string.ai_error_local_unsupported), ai.status.value.lastError)
            ai.importModel("content://nothing/here")
            assertEquals(AiTexts(h.context).get(R.string.ai_error_local_unsupported), ai.status.value.lastError)
        }
        assertEquals(0, h.server.requestCount)
    }

    @Test
    fun `trimming memory frees the model when idle`() {
        val h = harness()
        h.installModel()
        val ai = h.build()
        run {
            ai.complete(request)
            assertEquals(0, h.engines.closes.get())
            ai.trimMemory()
            withTimeout(10_000) { while (h.engines.closes.get() == 0) delay(20) }
            ai.complete(request)
            assertEquals(2, h.engines.opens.get())
        }
    }

    @Test
    fun `deleting the model unloads it and removes everything`() {
        val h = harness()
        h.installModel()
        val ai = h.build()
        run {
            ai.complete(request)
            ai.deleteModel()
            assertEquals(1, h.engines.closes.get())
            assertNull(ai.status.value.installedModel)
            assertFalse(h.store.modelFile.exists())
            assertNull(h.store.installed())
            assertNull(ai.ready())
            assertEquals(LlmFailure.NOT_READY, ai.failure().failure)
        }
    }

    // ---- downloading and importing --------------------------------------------------------------------------------------

    private val bytes = modelBytes(700_000)

    private fun downloadHarness(
        dispatcher: ModelServer = ModelServer(bytes),
        attempts: Int = 3,
        free: () -> Long = { Long.MAX_VALUE / 4 },
        network: FakeNetwork = FakeNetwork(),
        settings: FakeSettings = FakeSettings(),
        engines: FakeEngineFactory = FakeEngineFactory(),
    ): Pair<Harness, ModelServer> {
        // The server starts when its address is asked for: the catalogue entry needs the port.
        val server = MockWebServer()
        val entry = entryFor(bytes, server.url("/model.litertlm").toString())
        val h = harness(downloadAttempts = attempts, freeBytes = free, network = network, settings = settings, engines = engines, entries = listOf(entry), server = server)
        server.dispatcher = dispatcher
        return h to dispatcher
    }

    @Test
    fun `a download installs the model and reports its progress`() {
        val (h, _) = downloadHarness(ModelServer(bytes, throttle = 120_000))
        val ai = h.build()
        run {
            val seen = java.util.Collections.synchronizedList(mutableListOf<Float>())
            val collector = async(Dispatchers.Default) { ai.status.collect { status -> status.downloadProgress?.let { seen += it } } }
            ai.downloadModel("fake-model", allowMetered = false)
            val done = ai.status.awaitFirst(30_000) { it.installedModel != null && it.downloadProgress == null && it.downloadingModelId == null }
            collector.cancel()

            assertEquals("fake-model", done.installedModel?.id)
            assertNull(done.lastError)
            val shown = seen.toList()
            assertTrue("progress was shown: $shown", shown.isNotEmpty())
            assertTrue(shown.all { it in 0f..1f })
            assertEquals(shown.sorted(), shown)
            assertArrayEquals(bytes, h.store.modelFile.readBytes())
            assertEquals(AiEngineKind.LOCAL_MODEL, ai.ready())
        }
    }

    @Test
    fun `mobile data is refused unless the call or the settings allow it, and nothing is requested`() {
        val network = FakeNetwork(metered = true)
        val settings = FakeSettings(wifiOnly = true)
        val (h, dispatcher) = downloadHarness(network = network, settings = settings)
        val ai = h.build()
        run {
            ai.downloadModel("fake-model", allowMetered = false)
            ai.status.awaitFirst { it.lastError != null && it.downloadingModelId == null }
            assertEquals(AiTexts(h.context).get(R.string.ai_error_download_metered), ai.status.value.lastError)
            assertEquals(0, dispatcher.requests.size)
            assertNull(ai.status.value.installedModel)

            // The person says so in the call.
            ai.downloadModel("fake-model", allowMetered = true)
            ai.status.awaitFirst(30_000) { it.installedModel != null }
        }
        assertEquals(1, dispatcher.requests.size)
    }

    @Test
    fun `switching Wi-Fi only off in the settings allows mobile data`() {
        val (h, dispatcher) = downloadHarness(network = FakeNetwork(metered = true), settings = FakeSettings(wifiOnly = false))
        val ai = h.build()
        run {
            ai.downloadModel("fake-model", allowMetered = false)
            ai.status.awaitFirst(30_000) { it.installedModel != null }
        }
        assertEquals(1, dispatcher.requests.size)
    }

    @Test
    fun `no connection is said plainly and nothing is requested`() {
        val (h, dispatcher) = downloadHarness(network = FakeNetwork(online = false))
        val ai = h.build()
        run {
            ai.downloadModel("fake-model", allowMetered = true)
            ai.status.awaitFirst { it.lastError != null && it.downloadingModelId == null }
            assertEquals(AiTexts(h.context).get(R.string.ai_error_download_offline), ai.status.value.lastError)
        }
        assertEquals(0, dispatcher.requests.size)
    }

    @Test
    fun `too little free space is refused with the missing amount in French`() {
        val (h, _) = downloadHarness(free = { 100_000 })
        val ai = h.build()
        run {
            ai.downloadModel("fake-model", allowMetered = true)
            val status = ai.status.awaitFirst { it.lastError != null && it.downloadingModelId == null }
            assertTrue(status.lastError.orEmpty(), status.lastError.orEmpty().startsWith("Espace insuffisant"))
            assertTrue(status.lastError.orEmpty().contains(" Mo"))
            assertNull(status.installedModel)
        }
    }

    @Test
    fun `an unknown model id is refused, and a second download while one runs is refused`() {
        val (h, dispatcher) = downloadHarness(ModelServer(bytes, throttle = 100_000))
        val ai = h.build()
        run {
            ai.downloadModel("nope", allowMetered = true)
            assertEquals(AiTexts(h.context).get(R.string.ai_error_download_unknown), ai.status.value.lastError)

            ai.downloadModel("fake-model", allowMetered = true)
            ai.status.awaitFirst { (it.downloadProgress ?: 0f) > 0f }
            ai.downloadModel("fake-model", allowMetered = true)
            assertEquals(AiTexts(h.context).get(R.string.ai_error_download_busy), ai.status.value.lastError)
            ai.status.awaitFirst(30_000) { it.installedModel != null }
        }
        assertEquals(1, dispatcher.requests.size)
    }

    @Test
    fun `cancelling a download frees the space and leaves no model`() {
        val (h, _) = downloadHarness(ModelServer(bytes, throttle = 50_000))
        val ai = h.build()
        run {
            ai.downloadModel("fake-model", allowMetered = true)
            ai.status.awaitFirst { (it.downloadProgress ?: 0f) > 0.05f }
            ai.cancelDownload()
            ai.status.awaitFirst { it.downloadProgress == null && it.downloadingModelId == null }
            withTimeout(10_000) { while (h.store.partial() != null || h.store.partFile.exists()) delay(20) }
            assertNull(ai.status.value.installedModel)
            assertFalse(h.store.modelFile.exists())
        }
    }

    @Test
    fun `a download cut by the network keeps its part, says so, and resumes on the next try`() {
        val dispatcher = ModelServer(bytes, cutFirst = true)
        val (h, _) = downloadHarness(dispatcher, attempts = 1)
        val ai = h.build()
        run {
            ai.downloadModel("fake-model", allowMetered = true)
            val status = ai.status.awaitFirst(30_000) { it.lastError != null && it.downloadingModelId == null }
            assertEquals(AiTexts(h.context).get(R.string.ai_error_download_interrupted), status.lastError)
            val partLength = h.store.partial()!!.second
            assertTrue(partLength > 0)

            // A new session: another object, the same files.
            val again = h.build()
            again.downloadModel("fake-model", allowMetered = true)
            val done = again.status.awaitFirst(30_000) { it.installedModel != null }
            assertNull("the error is cleared when a download starts", done.lastError)
            assertEquals("bytes=$partLength-", dispatcher.requests.last().getHeader("Range"))
            assertArrayEquals(bytes, h.store.modelFile.readBytes())
        }
    }

    @Test
    fun `a downloaded file that is not a model is refused and the installed model stays`() {
        val junk = ByteArray(bytes.size) { 4 }
        val (h, _) = downloadHarness(ModelServer(junk))
        h.installModel("old-model")
        val ai = h.build()
        run {
            ai.downloadModel("fake-model", allowMetered = true)
            val status = ai.status.awaitFirst(30_000) { it.lastError != null && it.downloadingModelId == null }
            assertEquals(AiTexts(h.context).get(R.string.ai_error_download_invalid), status.lastError)
            // The installed model is still there, under its own id.
            assertEquals("old-model", status.installedModel?.id)
            assertNull(h.store.partial())
        }
    }

    @Test
    fun `a new model replaces the old one and the old one is let go of`() {
        val engines = FakeEngineFactory()
        val (h, _) = downloadHarness(engines = engines)
        h.installModel("old-model")
        val ai = h.build()
        run {
            ai.complete(request)
            assertEquals(1, engines.opens.get())
            ai.downloadModel("fake-model", allowMetered = true)
            ai.status.awaitFirst(30_000) { it.installedModel?.id == "fake-model" }
            assertEquals(1, engines.closes.get())
            ai.complete(request)
            assertEquals(2, engines.opens.get())
        }
    }

    @Test
    fun `an imported file becomes the model, with its progress`() {
        val h = harness()
        val ai = h.build()
        run {
            val uri = Uri.parse("content://lectio.test.documents/doc/my-model.litertlm")
            shadowOf(h.context.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))
            ai.importModel(uri.toString())
            val status = ai.status.awaitFirst(30_000) { it.installedModel != null && it.downloadProgress == null }
            assertEquals(ModelCatalog.IMPORTED_ID, status.installedModel?.id)
            assertEquals("my-model.litertlm", status.installedModel?.name)
            assertEquals(bytes.size.toLong(), status.installedModel?.sizeBytes)
            assertNull(status.downloadingModelId)
            assertArrayEquals(bytes, h.store.modelFile.readBytes())
            assertEquals(AiEngineKind.LOCAL_MODEL, ai.ready())
        }
    }

    @Test
    fun `an imported file that is not a model is refused in French`() {
        val h = harness()
        val ai = h.build()
        run {
            val uri = Uri.parse("content://lectio.test.documents/doc/notes.txt")
            shadowOf(h.context.contentResolver).registerInputStream(uri, ByteArrayInputStream("Ce n'est pas un modèle.".toByteArray()))
            ai.importModel(uri.toString())
            val status = ai.status.awaitFirst(30_000) { it.lastError != null && it.downloadProgress == null }
            assertEquals(AiTexts(h.context).get(R.string.ai_error_import_invalid), status.lastError)
            assertNull(status.installedModel)

            ai.importModel("content://lectio.test.documents/missing")
            val missing = ai.status.awaitFirst(30_000) { it.lastError != status.lastError && it.downloadProgress == null }
            assertEquals(AiTexts(h.context).get(R.string.ai_error_import_unreadable), missing.lastError)
        }
    }

    @Test
    fun `deleting a model leaves a download in progress alone`() {
        val (h, _) = downloadHarness(ModelServer(bytes, throttle = 50_000))
        h.installModel(ModelCatalog.IMPORTED_ID)
        val ai = h.build()
        run {
            ai.downloadModel("fake-model", allowMetered = true)
            ai.status.awaitFirst { (it.downloadProgress ?: 0f) > 0f }
            ai.deleteModel(ModelCatalog.IMPORTED_ID)
            assertNull(ai.status.value.installedModel)
            assertEquals("fake-model", ai.status.value.downloadingModelId)
            assertTrue(h.store.partFile.exists())

            ai.cancelDownload()
            ai.status.awaitFirst { it.downloadProgress == null }
        }
    }

    // ---- several models on the phone ---------------------------------------------------------------------------------------

    @Test
    fun `several models stay on the phone, and the one installed last answers`() {
        val h = harness()
        h.installModel(ModelCatalog.QWEN_ID)
        h.installModel(ModelCatalog.GEMMA_E4B_ID)
        h.installModel(ModelCatalog.GEMMA_ID)
        val ai = h.build()
        run {
            val status = ai.status.awaitFirst { it.installedModel != null }
            // In the order of the catalogue, whatever the order they came in.
            assertEquals(listOf("gemma-4-e4b", "gemma-4-e2b", "qwen2.5-1.5b"), status.installedModels.map { it.id })
            assertEquals(ModelCatalog.GEMMA_ID, status.installedModel?.id)
            assertEquals("Gemma 4 E2B", status.installedModel?.name)
            assertEquals(ModelCatalog.GEMMA_ID, ai.complete(request).model)
        }
    }

    @Test
    fun `the person chooses which installed model answers, and the engine follows`() {
        val h = harness()
        h.installModel(ModelCatalog.GEMMA_ID)
        h.installModel(ModelCatalog.GEMMA_E4B_ID)
        val ai = h.build()
        run {
            assertEquals(ModelCatalog.GEMMA_E4B_ID, ai.complete(request).model)

            ai.selectModel(ModelCatalog.GEMMA_ID)
            assertEquals(ModelCatalog.GEMMA_ID, ai.status.value.installedModel?.id)
            assertEquals(2, ai.status.value.installedModels.size)
            // The model in memory let go, and the next answer comes from the file of the model chosen.
            assertEquals(1, h.engines.closes.get())
            assertEquals(ModelCatalog.GEMMA_ID, ai.complete(request).model)
            assertEquals(listOf(h.store.modelFile(ModelCatalog.GEMMA_E4B_ID), h.store.modelFile(ModelCatalog.GEMMA_ID)), h.engines.opened.toList())
            // Each model was opened with the working memory its own entry gives.
            assertEquals(8192, h.engines.contextTokens)

            // The choice is kept: a manager built again on the same storage finds it.
            val again = h.build()
            assertEquals(ModelCatalog.GEMMA_ID, again.status.awaitFirst { it.installedModel != null }.installedModel?.id)
        }
    }

    @Test
    fun `a model that the list no longer names keeps its id, and can still be chosen and deleted`() {
        val h = harness()
        h.installModel("qwen3.5-4b")
        h.installModel(ModelCatalog.GEMMA_ID)
        val ai = h.build()
        run {
            val status = ai.status.awaitFirst { it.installedModel != null }
            // After the models of the catalogue, under its own id and the name it was installed with.
            assertEquals(listOf("gemma-4-e2b", "qwen3.5-4b"), status.installedModels.map { it.id })
            val unlisted = status.installedModels.last()
            assertEquals("Modèle", unlisted.name)
            assertEquals(AiTexts(h.context).get(R.string.ai_model_unlisted_note), unlisted.note)

            ai.selectModel("qwen3.5-4b")
            assertEquals("qwen3.5-4b", ai.status.value.installedModel?.id)
            assertEquals("qwen3.5-4b", ai.complete(request).model)
            assertEquals(h.store.modelFile("qwen3.5-4b"), h.engines.opened.last())

            ai.deleteModel("qwen3.5-4b")
            assertEquals(listOf("gemma-4-e2b"), ai.status.value.installedModels.map { it.id })
            assertFalse(h.store.modelFile("qwen3.5-4b").exists())
            assertNull(ai.status.value.lastError)
        }
    }

    @Test
    fun `choosing the model that already answers, or one that is not installed, changes nothing`() {
        val h = harness()
        h.installModel(ModelCatalog.GEMMA_ID)
        val ai = h.build()
        run {
            ai.complete(request)
            ai.selectModel(ModelCatalog.GEMMA_ID)
            ai.selectModel(ModelCatalog.QWEN_ID)
            ai.selectModel("no-such-model")
            assertEquals(ModelCatalog.GEMMA_ID, ai.status.value.installedModel?.id)
            assertEquals(0, h.engines.closes.get())
            assertNull(ai.status.value.lastError)
        }
    }

    @Test
    fun `deleting the model that answers hands over to another one, and deleting another leaves it in memory`() {
        val h = harness()
        h.installModel(ModelCatalog.QWEN_ID)
        h.installModel(ModelCatalog.GEMMA_ID)
        h.installModel(ModelCatalog.GEMMA_E4B_ID)
        val ai = h.build()
        run {
            ai.complete(request)
            ai.deleteModel(ModelCatalog.QWEN_ID)
            assertEquals(0, h.engines.closes.get())
            assertEquals(ModelCatalog.GEMMA_E4B_ID, ai.status.value.installedModel?.id)
            assertEquals(listOf("gemma-4-e4b", "gemma-4-e2b"), ai.status.value.installedModels.map { it.id })
            assertFalse(h.store.modelFile(ModelCatalog.QWEN_ID).exists())

            // With no id, the model that answers is the one that goes.
            ai.deleteModel()
            assertEquals(1, h.engines.closes.get())
            assertEquals(ModelCatalog.GEMMA_ID, ai.status.value.installedModel?.id)
            assertEquals(listOf("gemma-4-e2b"), ai.status.value.installedModels.map { it.id })
            assertEquals(ModelCatalog.GEMMA_ID, ai.complete(request).model)

            ai.deleteModel()
            assertNull(ai.status.value.installedModel)
            assertTrue(ai.status.value.installedModels.isEmpty())
            assertNull(ai.ready())
        }
    }

    // ---- the real factory ------------------------------------------------------------------------------------------------

    @Test
    fun `the factory builds a working manager and keeps the person's choices in its own storage`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val first = LectioAi.create(context, FakeSettings())
        run {
            assertNull(first.ready())
            assertEquals(3, first.catalog.size)
            assertEquals("claude-opus-5-5", first.status.value.cloudModel)
            first.setCloudConsent(true)
            first.setPreference(AiPreference.LOCAL_ONLY)

            val second = LectioAi.create(context, FakeSettings())
            val status = second.status.awaitFirst { it.cloudConsent }
            assertEquals(AiPreference.LOCAL_ONLY, status.preference)
            first.setCloudConsent(false)
            first.setPreference(AiPreference.AUTO)
        }
        assertThrows(LlmException::class.java) { runBlocking { first.setPreference(AiPreference.RULES_ONLY); first.complete(request) } }
    }

    @Test
    fun `a request that names the cloud gets the cloud whatever the preference, and only with a key and the agreement`() {
        for (preference in AiPreference.entries) for (local in listOf(false, true)) for (key in listOf(false, true)) for (consent in listOf(false, true)) {
            val label = "preference=$preference local=$local key=$key consent=$consent"
            val h = harness()
            if (local) h.installModel()
            val ai = h.build()
            h.server.enqueue(cloudReply())
            run {
                if (key) ai.setCloudKey(this@LectioAiTest.key)
                ai.setCloudConsent(consent)
                ai.setPreference(preference)
                val cloud = key && consent
                assertEquals(label, if (cloud) AiEngineKind.CLOUD else null, ai.ready(LlmRoute.CLOUD))
                if (cloud) {
                    assertEquals(label, AiEngineKind.CLOUD, ai.complete(request.copy(route = LlmRoute.CLOUD)).engine)
                    assertEquals(label, 1, h.server.requestCount)
                    assertEquals(label, 0, h.engines.opens.get())
                } else {
                    // Never a silent fallback to the phone's model.
                    assertEquals(label, LlmFailure.NOT_READY, runCatching { ai.complete(request.copy(route = LlmRoute.CLOUD)) }.exceptionOrNull().let { (it as LlmException).failure })
                    assertEquals(label, 0, h.server.requestCount)
                    assertEquals(label, 0, h.engines.opens.get())
                }
            }
            h.close()
            harnesses.remove(h)
        }
    }

    @Test
    fun `a request that names the phone gets the phone whatever the preference, and nothing else`() {
        for (preference in AiPreference.entries) for (local in listOf(false, true)) {
            val label = "preference=$preference local=$local"
            val h = harness()
            if (local) h.installModel()
            val ai = h.build()
            h.server.enqueue(cloudReply())
            run {
                ai.setCloudKey(key)
                ai.setCloudConsent(true)
                ai.setPreference(preference)
                assertEquals(label, if (local) AiEngineKind.LOCAL_MODEL else null, ai.ready(LlmRoute.LOCAL))
                if (local) {
                    assertEquals(label, AiEngineKind.LOCAL_MODEL, ai.complete(request.copy(route = LlmRoute.LOCAL)).engine)
                } else {
                    assertEquals(label, LlmFailure.NOT_READY, runCatching { ai.complete(request.copy(route = LlmRoute.LOCAL)) }.exceptionOrNull().let { (it as LlmException).failure })
                }
                assertEquals(label, 0, h.server.requestCount)
            }
            h.close()
            harnesses.remove(h)
        }
    }

    @Test
    fun `the default route is the preference, and ready without a route is the same`() {
        val h = harness()
        h.installModel()
        val ai = h.build()
        run {
            ai.setCloudKey(key)
            ai.setCloudConsent(true)
            for (preference in AiPreference.entries) {
                ai.setPreference(preference)
                assertEquals(preference.name, ai.ready(), ai.ready(LlmRoute.PREFERENCE))
            }
        }
    }

    @Test
    fun `taking back the agreement stops a request that named the cloud`() {
        val h = harness()
        val ai = h.build()
        run {
            ai.setCloudKey(key)
            ai.setCloudConsent(true)
            ai.setPreference(AiPreference.RULES_ONLY)
            ai.setCloudConsent(false)
            assertEquals(LlmFailure.NOT_READY, runCatching { ai.complete(request.copy(route = LlmRoute.CLOUD)) }.exceptionOrNull().let { (it as LlmException).failure })
        }
        assertEquals(0, h.server.requestCount)
    }

    // ---- files kept at the cloud service --------------------------------------------------------------------------------

    private fun pagesFile(): File = File.createTempFile("pages", ".pdf").apply { writeBytes("%PDF-1.4 pages".toByteArray()) }

    private fun deposited(id: String): MockResponse =
        MockResponse()
            .setHeader("content-type", "application/json")
            .setBody("""{"id":"$id","type":"file","filename":"pages-1-2.pdf","mime_type":"application/pdf","size_bytes":14,"created_at":"2026-12-15T10:00:00Z","downloadable":false}""")

    private suspend fun failureOf(block: suspend () -> Any?): LlmFailure =
        try {
            block()
            throw AssertionError("expected an LlmException")
        } catch (e: LlmException) {
            e.failure
        }

    @Test
    fun `a file goes to the service only with the person's key and agreement, and never for a person who chose the phone alone`() {
        val h = harness()
        val ai = h.build()
        val file = pagesFile()
        run {
            // Neither a key nor an agreement, then a key without the agreement: nothing leaves, and nothing is asked either.
            assertEquals(LlmFailure.NOT_READY, failureOf { ai.deposit(file, "pages-1-2.pdf", keepDays = 30) })
            ai.setCloudKey(key)
            assertEquals(LlmFailure.NOT_READY, failureOf { ai.deposit(file, "pages-1-2.pdf", keepDays = 30) })
            assertEquals(LlmFailure.NOT_READY, failureOf { ai.holds("file_abc") })
            // The agreement without a key.
            ai.setCloudKey(null)
            ai.setCloudConsent(true)
            assertEquals(LlmFailure.UNAUTHORIZED, failureOf { ai.deposit(file, "pages-1-2.pdf", keepDays = 30) })
            // Both, for a person who chose that only the phone's model answers.
            ai.setCloudKey(key)
            ai.setPreference(AiPreference.LOCAL_ONLY)
            assertEquals(LlmFailure.NOT_READY, failureOf { ai.deposit(file, "pages-1-2.pdf", keepDays = 30) })
            assertEquals(LlmFailure.NOT_READY, failureOf { ai.holds("file_abc") })
            assertEquals(0, h.server.requestCount)

            ai.setPreference(AiPreference.AUTO)
            h.server.enqueue(deposited("file_011abc"))
            assertEquals("file_011abc", ai.deposit(file, "pages-1-2.pdf", keepDays = 30))
            val sent = h.server.takeRequest(40, TimeUnit.SECONDS)!!
            assertTrue(sent.path.orEmpty().startsWith("/v1/files"))
            assertEquals(key, sent.getHeader("x-api-key"))
            val body = sent.body.readUtf8()
            assertTrue(body.contains("%PDF-1.4 pages"))
            // Thirty days, in seconds.
            assertTrue(body.contains("2592000"))

            h.server.enqueue(deposited("file_011abc"))
            assertTrue(ai.holds("file_011abc"))
            h.server.enqueue(MockResponse().setResponseCode(404).setHeader("content-type", "application/json").setHeader("x-should-retry", "false").setBody("""{"type":"error","error":{"type":"not_found_error","message":"gone"}}"""))
            assertFalse(ai.holds("file_gone"))
        }
        file.delete()
    }

    @Test
    fun `a deposit is never kept longer than the service allows, nor for less than a day`() {
        val h = harness()
        val ai = h.build()
        val file = pagesFile()
        run {
            ai.setCloudKey(key)
            ai.setCloudConsent(true)
            h.server.enqueue(deposited("file_a"))
            ai.deposit(file, "pages-1-2.pdf", keepDays = 4_000)
            // Ninety days.
            assertTrue(h.server.takeRequest(40, TimeUnit.SECONDS)!!.body.readUtf8().contains("7776000"))
            h.server.enqueue(deposited("file_b"))
            ai.deposit(file, "pages-1-2.pdf", keepDays = 0)
            assertTrue(h.server.takeRequest(40, TimeUnit.SECONDS)!!.body.readUtf8().contains("86400"))
        }
        file.delete()
    }

    @Test
    fun `taking back the agreement stops a deposit already on its way`() {
        val h = harness()
        val ai = h.build()
        val file = pagesFile()
        h.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        run {
            ai.setCloudKey(key)
            ai.setCloudConsent(true)
            val call = async(Dispatchers.Default) { runCatching { ai.deposit(file, "pages-1-2.pdf", keepDays = 30) } }
            assertNotNull(h.server.takeRequest(40, TimeUnit.SECONDS))

            ai.setCloudConsent(false)
            val outcome = withTimeout(20_000) { call.await() }
            assertEquals(LlmFailure.NOT_READY, (outcome.exceptionOrNull() as LlmException).failure)
        }
        file.delete()
    }

    @Test
    fun `a request that carries files is never answered by the model on the phone`() {
        val h = harness()
        h.installModel(ModelCatalog.GEMMA_ID)
        val ai = h.build()
        run {
            assertEquals(AiEngineKind.LOCAL_MODEL, ai.ready())
            // The model on the phone would answer without having seen the pages: better no answer than that one.
            assertEquals(LlmFailure.NOT_READY, failureOf { ai.complete(request.copy(documents = listOf(LlmDocument("file_abc")))) })
            // Nor one that carries a picture, with the message or with an earlier one.
            assertEquals(LlmFailure.NOT_READY, failureOf { ai.complete(request.copy(images = listOf(LlmImage("file_img")))) })
            val earlier = listOf(LlmTurn(false, "Voici", listOf(LlmImage("file_img"))), LlmTurn(true, "Je lis un quart."))
            assertEquals(LlmFailure.NOT_READY, failureOf { ai.complete(request.copy(history = earlier)) })
            assertEquals(AiEngineKind.LOCAL_MODEL, ai.complete(request).engine)
        }
        assertEquals(0, h.server.requestCount)
    }
}
