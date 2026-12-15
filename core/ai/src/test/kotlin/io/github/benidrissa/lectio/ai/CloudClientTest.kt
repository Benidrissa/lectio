package io.github.benidrissa.lectio.ai

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.CloudFiles
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmDocument
import io.github.benidrissa.lectio.model.LlmEffort
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmImage
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmTurn
import io.github.benidrissa.lectio.model.LlmUsage
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class CloudClientTest {
    private val server = MockWebServer()
    private val texts = AiTexts(ApplicationProvider.getApplicationContext())
    private val key = "sk-ant-api03-test-key-0123456789"
    private lateinit var cloud: ClaudeCloud

    @Before
    fun setUp() {
        server.start()
        cloud = newCloud()
    }

    @After
    fun tearDown() {
        cloud.reset()
        server.shutdown()
    }

    private fun newCloud(timeouts: CloudTimeouts = CloudTimeouts()) =
        ClaudeCloud(texts, baseUrl = server.url("/").toString().trimEnd('/'), timeouts = timeouts, maxRetries = 0)

    private fun error(status: Int, type: String): MockResponse =
        MockResponse()
            .setResponseCode(status)
            .setHeader("content-type", "application/json")
            .setHeader("x-should-retry", "false")
            .setBody("""{"type":"error","error":{"type":"$type","message":"detail for $type"},"request_id":"req_1"}""")

    private fun failureOf(request: LlmRequest = LlmRequest(prompt = "Bonjour")): LlmException =
        runBlocking {
            try {
                cloud.complete(key, request)
                fail("expected an LlmException")
                error("unreachable")
            } catch (e: LlmException) {
                e
            }
        }

    @Test
    fun `request carries the model, low effort, the fallback opt-in and no sampling parameters`() {
        server.enqueue(cloudReply())
        runBlocking { cloud.complete(key, LlmRequest(system = "Sois bref.", prompt = "Bonjour", maxOutputTokens = 700, temperature = 0.2f)) }

        val request = server.takeRequest(40, TimeUnit.SECONDS)
        assertNotNull(request)
        request!!
        assertEquals("POST", request.method)
        assertTrue(request.path.orEmpty().startsWith("/v1/messages"))
        assertEquals(key, request.getHeader("x-api-key"))
        assertEquals("the key goes in x-api-key only", null, request.getHeader("Authorization"))
        assertNotNull(request.getHeader("anthropic-version"))
        assertTrue(request.getHeader("anthropic-beta").orEmpty().contains("server-side-fallback-2026-07-01"))

        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("claude-opus-5-5", body.getValue("model").jsonPrimitive.content)
        assertEquals(16000, body.getValue("max_tokens").jsonPrimitive.int)
        assertEquals("low", body.getValue("output_config").jsonObject.getValue("effort").jsonPrimitive.content)
        assertEquals(JsonPrimitive("default"), body.getValue("fallbacks"))
        assertEquals("Sois bref.", body.getValue("system").jsonPrimitive.content)
        for (rejected in listOf("temperature", "top_p", "top_k", "thinking", "tool_choice", "tools", "stream")) {
            assertFalse("$rejected must not be sent to this model", rejected in body.keys)
        }

        // One user message, and nothing after it: no prefill.
        val messages = body.getValue("messages").jsonArray
        assertEquals(1, messages.size)
        val message = messages[0].jsonObject
        assertEquals("user", message.getValue("role").jsonPrimitive.content)
        assertEquals("Bonjour", textOf(message))
    }

    @Test
    fun `a request for the small model names it and leaves the refusal fallback out`() {
        server.enqueue(cloudReply())
        runBlocking { cloud.complete(key, LlmRequest(system = "Sois bref.", prompt = "Bonjour", cloudModel = CloudModel.SMALL)) }

        val request = server.takeRequest(40, TimeUnit.SECONDS)!!
        assertFalse(request.getHeader("anthropic-beta").orEmpty().contains("server-side-fallback"))
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("claude-haiku-5-5", body.getValue("model").jsonPrimitive.content)
        assertEquals("low", body.getValue("output_config").jsonObject.getValue("effort").jsonPrimitive.content)
        for (absent in listOf("fallbacks", "temperature", "top_p", "top_k", "thinking", "tool_choice", "tools", "stream")) {
            assertFalse("$absent must not be sent to the small model", absent in body.keys)
        }
    }

    private fun textOf(message: JsonObject): String {
        val content = message.getValue("content")
        return if (content is JsonPrimitive) content.content else content.jsonArray.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.content.orEmpty() }
    }

    @Test
    fun `a request without a system prompt sends none`() {
        server.enqueue(cloudReply())
        runBlocking { cloud.complete(key, LlmRequest(prompt = "Bonjour")) }
        val body = Json.parseToJsonElement(server.takeRequest(40, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
        assertFalse("system" in body.keys)
    }

    @Test
    fun `an output budget above the default is kept, a smaller one is raised to cover the thinking`() {
        server.enqueue(cloudReply())
        server.enqueue(cloudReply())
        runBlocking {
            cloud.complete(key, LlmRequest(prompt = "a", maxOutputTokens = 40_000))
            cloud.complete(key, LlmRequest(prompt = "b", maxOutputTokens = 50))
        }
        val first = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val second = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(40_000, first.getValue("max_tokens").jsonPrimitive.int)
        assertEquals(16_000, second.getValue("max_tokens").jsonPrimitive.int)
    }

    @Test
    fun `the reply is the text blocks only, from the model that served it`() {
        server.enqueue(
            cloudReply(
                """
                {"id":"msg_02","type":"message","role":"assistant","model":"claude-opus-4-8",
                 "content":[
                   {"type":"thinking","thinking":"","signature":"sig"},
                   {"type":"text","text":"Première partie. "},
                   {"type":"text","text":"Deuxième partie."}],
                 "stop_reason":"end_turn","stop_sequence":null,
                 "usage":{"input_tokens":10,"output_tokens":5}}
                """.trimIndent(),
            ),
        )
        val reply = runBlocking { cloud.complete(key, LlmRequest(prompt = "Bonjour")) }
        assertEquals("Première partie. Deuxième partie.", reply.text)
        assertEquals(AiEngineKind.CLOUD, reply.engine)
        assertEquals("claude-opus-4-8", reply.model)
    }

    @Test
    fun `a refusal is an error with a French message, whatever the content holds`() {
        server.enqueue(
            cloudReply(
                """
                {"id":"msg_03","type":"message","role":"assistant","model":"claude-opus-5-5",
                 "content":[{"type":"text","text":"Je ne peux pas."}],
                 "stop_reason":"refusal","stop_sequence":null,
                 "stop_details":{"type":"refusal","category":"cyber","explanation":null},
                 "usage":{"input_tokens":10,"output_tokens":5}}
                """.trimIndent(),
            ),
        )
        val failure = failureOf()
        assertEquals(LlmFailure.OTHER, failure.failure)
        assertEquals(texts.get(R.string.ai_error_cloud_refused), failure.message)
    }

    @Test
    fun `a reply cut before any text is reported as cut, an empty one as empty`() {
        server.enqueue(
            cloudReply(
                """
                {"id":"msg_04","type":"message","role":"assistant","model":"claude-opus-5-5",
                 "content":[{"type":"thinking","thinking":"","signature":"sig"}],
                 "stop_reason":"max_tokens","stop_sequence":null,
                 "usage":{"input_tokens":10,"output_tokens":16000}}
                """.trimIndent(),
            ),
        )
        server.enqueue(
            cloudReply(
                """
                {"id":"msg_05","type":"message","role":"assistant","model":"claude-opus-5-5","content":[],
                 "stop_reason":"end_turn","stop_sequence":null,"usage":{"input_tokens":1,"output_tokens":0}}
                """.trimIndent(),
            ),
        )
        assertEquals(texts.get(R.string.ai_error_cloud_truncated), failureOf().message)
        assertEquals(texts.get(R.string.ai_error_cloud_empty), failureOf().message)
    }

    @Test
    fun `errors map to the failures of the contract, most specific first`() {
        val cases =
            listOf(
                Triple(401, "authentication_error", LlmFailure.UNAUTHORIZED to R.string.ai_error_cloud_unauthorized),
                Triple(403, "permission_error", LlmFailure.UNAUTHORIZED to R.string.ai_error_cloud_unauthorized),
                Triple(429, "rate_limit_error", LlmFailure.RATE_LIMITED to R.string.ai_error_cloud_rate_limited),
                Triple(504, "timeout_error", LlmFailure.NETWORK to R.string.ai_error_cloud_network),
                Triple(529, "overloaded_error", LlmFailure.OTHER to R.string.ai_error_cloud_overloaded),
                Triple(500, "api_error", LlmFailure.OTHER to R.string.ai_error_cloud_other),
                Triple(402, "billing_error", LlmFailure.OTHER to R.string.ai_error_cloud_billing),
                Triple(404, "not_found_error", LlmFailure.OTHER to R.string.ai_error_cloud_model_unavailable),
                Triple(400, "invalid_request_error", LlmFailure.OTHER to R.string.ai_error_cloud_other),
            )
        for ((status, type, expected) in cases) {
            server.enqueue(error(status, type))
            val failure = failureOf()
            assertEquals("HTTP $status", expected.first, failure.failure)
            assertEquals("HTTP $status", texts.get(expected.second), failure.message)
            assertFalse("the key must never appear in an error", failure.toString().contains(key))
        }
    }

    @Test
    fun `a connection that drops is a network failure`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val failure = failureOf()
        assertEquals(LlmFailure.NETWORK, failure.failure)
        assertEquals(texts.get(R.string.ai_error_cloud_network), failure.message)
    }

    @Test
    fun `a server that never answers is a network failure after the timeout`() {
        val impatient = newCloud(CloudTimeouts(Duration.ofSeconds(2), Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(3)))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val failure =
            runBlocking {
                try {
                    impatient.complete(key, LlmRequest(prompt = "Bonjour"))
                    null
                } catch (e: LlmException) {
                    e
                }
            }
        impatient.reset()
        assertEquals(LlmFailure.NETWORK, failure?.failure)
    }

    @Test
    fun `cancelling the caller returns at once and is not turned into an error`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        runBlocking {
            val call = async(start = CoroutineStart.UNDISPATCHED) { cloud.complete(key, LlmRequest(prompt = "Bonjour")) }
            assertNotNull(server.takeRequest(40, TimeUnit.SECONDS))
            call.cancel()
            withTimeout(5_000) { call.join() }
            assertTrue(call.isCancelled)
        }
    }

    @Test
    fun `the client is rebuilt when the key changes and reused otherwise`() {
        server.enqueue(cloudReply())
        server.enqueue(cloudReply())
        server.enqueue(cloudReply())
        runBlocking {
            cloud.complete(key, LlmRequest(prompt = "1"))
            cloud.complete(key, LlmRequest(prompt = "2"))
            cloud.complete("sk-ant-other", LlmRequest(prompt = "3"))
        }
        assertEquals(key, server.takeRequest().getHeader("x-api-key"))
        assertEquals(key, server.takeRequest().getHeader("x-api-key"))
        assertEquals("sk-ant-other", server.takeRequest().getHeader("x-api-key"))
    }

    @Test
    fun `plain network exceptions are mapped too`() {
        assertEquals(LlmFailure.NETWORK, mapCloudError(IOException("reset"), texts).failure)
        assertEquals(LlmFailure.OTHER, mapCloudError(IllegalStateException("bug"), texts).failure)
        val already = LlmException(LlmFailure.RATE_LIMITED, "déjà")
        assertEquals(already, mapCloudError(already, texts))
    }

    @Test
    fun `a system prompt marked for the cache is one block with cache_control, and the effort follows the request`() {
        server.enqueue(cloudReply())
        runBlocking {
            cloud.complete(key, LlmRequest(system = "Règle. ".repeat(600), prompt = "Bonjour", cacheSystem = true, effort = LlmEffort.MEDIUM))
        }
        val body = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
        val system = body.getValue("system").jsonArray
        assertEquals(1, system.size)
        assertEquals("ephemeral", system[0].jsonObject.getValue("cache_control").jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals("medium", body.getValue("output_config").jsonObject.getValue("effort").jsonPrimitive.content)
        // The default stays what it was: a plain string and the lowest effort.
        server.enqueue(cloudReply())
        runBlocking { cloud.complete(key, LlmRequest(system = "Sois bref.", prompt = "Bonjour")) }
        val plain = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
        assertEquals("Sois bref.", plain.getValue("system").jsonPrimitive.content)
        assertEquals("low", plain.getValue("output_config").jsonObject.getValue("effort").jsonPrimitive.content)
    }

    @Test
    fun `a conversation marked for the cache carries the mark on its last message only`() {
        server.enqueue(cloudReply())
        val history = listOf(LlmTurn(fromModel = false, text = "Première question"), LlmTurn(fromModel = true, text = "Première réponse"))
        runBlocking { cloud.complete(key, LlmRequest(prompt = "Deuxième question", history = history, cacheConversation = true)) }
        val messages = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject.getValue("messages").jsonArray
        assertEquals(3, messages.size)
        // The earlier messages go as they were held, plain text.
        assertEquals("Première question", messages[0].jsonObject.getValue("content").jsonPrimitive.content)
        assertEquals("Première réponse", messages[1].jsonObject.getValue("content").jsonPrimitive.content)
        val last = messages[2].jsonObject
        assertEquals("user", last.getValue("role").jsonPrimitive.content)
        val blocks = last.getValue("content").jsonArray
        assertEquals(1, blocks.size)
        assertEquals("Deuxième question", blocks[0].jsonObject.getValue("text").jsonPrimitive.content)
        assertEquals("ephemeral", blocks[0].jsonObject.getValue("cache_control").jsonObject.getValue("type").jsonPrimitive.content)

        // Without the mark the last message stays a plain string, as before.
        server.enqueue(cloudReply())
        runBlocking { cloud.complete(key, LlmRequest(prompt = "Deuxième question", history = history)) }
        val plain = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject.getValue("messages").jsonArray
        assertEquals("Deuxième question", plain[2].jsonObject.getValue("content").jsonPrimitive.content)
    }

    @Test
    fun `the files of a conversation go at the head of its first message, named and never carried`() {
        val pages = listOf(LlmDocument("file_abc", "Pages 41 à 55 du livre"))
        val history = listOf(LlmTurn(fromModel = false, text = "Début de la séance"), LlmTurn(fromModel = true, text = "Première réponse"))
        server.enqueue(cloudReply())
        runBlocking { cloud.complete(key, LlmRequest(system = "Règles", prompt = "Ma réponse", history = history, cacheSystem = true, cacheConversation = true, documents = pages)) }
        val messages = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject.getValue("messages").jsonArray
        assertEquals(3, messages.size)
        val first = messages[0].jsonObject.getValue("content").jsonArray
        assertEquals(2, first.size)
        val document = first[0].jsonObject
        assertEquals("document", document.getValue("type").jsonPrimitive.content)
        assertEquals("file", document.getValue("source").jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals("file_abc", document.getValue("source").jsonObject.getValue("file_id").jsonPrimitive.content)
        assertEquals("Pages 41 à 55 du livre", document.getValue("title").jsonPrimitive.content)
        // The file is the same for the whole conversation: it is marked, so that the service keeps it with the rules before it.
        assertEquals("ephemeral", document.getValue("cache_control").jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals("Début de la séance", first[1].jsonObject.getValue("text").jsonPrimitive.content)
        // Nothing of the file itself travels, and the later messages are as they always were.
        assertFalse("data" in document.getValue("source").jsonObject.keys)
        assertEquals("Première réponse", messages[1].jsonObject.getValue("content").jsonPrimitive.content)
        val last = messages[2].jsonObject.getValue("content").jsonArray
        assertEquals(1, last.size)
        assertEquals("Ma réponse", last[0].jsonObject.getValue("text").jsonPrimitive.content)

        // The first message of a conversation carries the file itself, before its own text.
        server.enqueue(cloudReply())
        runBlocking { cloud.complete(key, LlmRequest(prompt = "Début de la séance", cacheConversation = true, documents = pages)) }
        val opening = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject.getValue("messages").jsonArray
        assertEquals(1, opening.size)
        val blocks = opening[0].jsonObject.getValue("content").jsonArray
        assertEquals(listOf("document", "text"), blocks.map { it.jsonObject.getValue("type").jsonPrimitive.content })
        assertEquals("ephemeral", blocks[1].jsonObject.getValue("cache_control").jsonObject.getValue("type").jsonPrimitive.content)

        // A request that does not ask for the cache marks nothing.
        server.enqueue(cloudReply())
        runBlocking { cloud.complete(key, LlmRequest(prompt = "Début de la séance", documents = pages)) }
        val plain = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject.getValue("messages").jsonArray
        val unmarked = plain[0].jsonObject.getValue("content").jsonArray
        assertEquals(2, unmarked.size)
        assertFalse("cache_control" in unmarked[0].jsonObject.keys)
        assertFalse("cache_control" in unmarked[1].jsonObject.keys)
    }

    @Test
    fun `the pictures of a message go before its words, named and never carried, in the message they came with`() {
        val pages = listOf(LlmDocument("file_pages"))
        val history =
            listOf(
                LlmTurn(fromModel = false, text = "Début de la séance"),
                LlmTurn(fromModel = true, text = "Combien font trois quarts plus un quart ?"),
                LlmTurn(fromModel = false, text = "Voici mon calcul", images = listOf(LlmImage("file_feuille"))),
                LlmTurn(fromModel = true, text = "Je lis quatre quarts. Et ensuite ?"),
            )
        server.enqueue(cloudReply())
        runBlocking { cloud.complete(key, LlmRequest(prompt = "[Application : image jointe]", history = history, cacheConversation = true, documents = pages, images = listOf(LlmImage("file_dessin")))) }
        val messages = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject.getValue("messages").jsonArray
        assertEquals(5, messages.size)
        fun kinds(index: Int) = messages[index].jsonObject.getValue("content").jsonArray.map { it.jsonObject.getValue("type").jsonPrimitive.content }
        // The files of the conversation stay at the head of its first message; a picture stays in the message it came with.
        assertEquals(listOf("document", "text"), kinds(0))
        assertEquals("Combien font trois quarts plus un quart ?", messages[1].jsonObject.getValue("content").jsonPrimitive.content)
        assertEquals(listOf("image", "text"), kinds(2))
        val sheet = messages[2].jsonObject.getValue("content").jsonArray[0].jsonObject.getValue("source").jsonObject
        assertEquals("file", sheet.getValue("type").jsonPrimitive.content)
        assertEquals("file_feuille", sheet.getValue("file_id").jsonPrimitive.content)
        assertFalse("data" in sheet.keys)
        assertEquals("Voici mon calcul", messages[2].jsonObject.getValue("content").jsonArray[1].jsonObject.getValue("text").jsonPrimitive.content)
        // The message being sent: its picture, then its words, which carry the mark for the cache.
        assertEquals(listOf("image", "text"), kinds(4))
        val last = messages[4].jsonObject.getValue("content").jsonArray
        assertEquals("file_dessin", last[0].jsonObject.getValue("source").jsonObject.getValue("file_id").jsonPrimitive.content)
        assertEquals("ephemeral", last[1].jsonObject.getValue("cache_control").jsonObject.getValue("type").jsonPrimitive.content)

        // A message that is nothing but a picture goes without an empty text, which the service refuses.
        server.enqueue(cloudReply())
        runBlocking { cloud.complete(key, LlmRequest(prompt = " ", cacheConversation = true, images = listOf(LlmImage("file_dessin")))) }
        val alone = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject.getValue("messages").jsonArray
        assertEquals(listOf("image"), alone[0].jsonObject.getValue("content").jsonArray.map { it.jsonObject.getValue("type").jsonPrimitive.content })
        server.enqueue(cloudReply())
        runBlocking { cloud.complete(key, LlmRequest(prompt = "Suite", history = listOf(LlmTurn(false, "", listOf(LlmImage("file_a"))), LlmTurn(true, "Je lis un quart.")))) }
        val earlier = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject.getValue("messages").jsonArray
        assertEquals(listOf("image"), earlier[0].jsonObject.getValue("content").jsonArray.map { it.jsonObject.getValue("type").jsonPrimitive.content })
    }

    @Test
    fun `a picture is deposited as a picture`() {
        server.enqueue(fileMetadata("file_img"))
        val file = File.createTempFile("reponse", ".jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)) }
        try {
            assertEquals("file_img", runBlocking { cloud.deposit(key, file, "reponse.jpg", keepSeconds = 2_592_000, type = CloudFiles.JPEG) })
        } finally {
            file.delete()
        }
        val body = server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(body.contains("filename=\"reponse.jpg\""))
        assertTrue(body.contains("image/jpeg"))
        assertFalse(body.contains("application/pdf"))
    }

    private fun fileMetadata(id: String): MockResponse =
        MockResponse()
            .setHeader("content-type", "application/json")
            .setBody("""{"id":"$id","type":"file","filename":"pages-41-55.pdf","mime_type":"application/pdf","size_bytes":8,"created_at":"2026-12-15T10:00:00Z","downloadable":false}""")

    @Test
    fun `a file is deposited as a PDF under its name, to be erased after the time given`() {
        server.enqueue(fileMetadata("file_011abc"))
        val file = File.createTempFile("pages", ".pdf").apply { writeBytes("%PDF-1.4 pages".toByteArray()) }
        try {
            val id = runBlocking { cloud.deposit(key, file, "pages-41-55.pdf", keepSeconds = 2_592_000, type = CloudFiles.PDF) }
            assertEquals("file_011abc", id)
        } finally {
            file.delete()
        }
        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertTrue(request.path.orEmpty().startsWith("/v1/files"))
        assertEquals(key, request.getHeader("x-api-key"))
        assertEquals("the key goes in x-api-key only", null, request.getHeader("Authorization"))
        assertTrue(request.getHeader("content-type").orEmpty().startsWith("multipart/form-data"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("filename=\"pages-41-55.pdf\""))
        assertTrue(body.contains("application/pdf"))
        assertTrue(body.contains("%PDF-1.4 pages"))
        assertTrue(body.contains("expires_in_seconds"))
        assertTrue(body.contains("2592000"))
    }

    @Test
    fun `a deposit that fails is an error of the contract, and nothing is retried behind the caller's back`() {
        server.enqueue(error(413, "request_too_large"))
        val file = File.createTempFile("pages", ".pdf").apply { writeBytes("%PDF-1.4".toByteArray()) }
        try {
            runBlocking { cloud.deposit(key, file, "pages-1-2.pdf", keepSeconds = 86_400, type = CloudFiles.PDF) }
            fail("expected an LlmException")
        } catch (e: LlmException) {
            assertEquals(LlmFailure.OTHER, e.failure)
            assertFalse(e.message.isNullOrBlank())
        } finally {
            file.delete()
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a deposit the service keeps is held, one that is gone or another account's is not, and a failing service says so`() {
        server.enqueue(fileMetadata("file_abc"))
        assertTrue(runBlocking { cloud.holds(key, "file_abc") })
        val asked = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("GET", asked.method)
        assertTrue(asked.path.orEmpty().startsWith("/v1/files/file_abc"))

        server.enqueue(error(404, "not_found_error"))
        assertFalse(runBlocking { cloud.holds(key, "file_gone") })
        server.enqueue(error(403, "permission_error"))
        assertFalse(runBlocking { cloud.holds(key, "file_theirs") })
        server.enqueue(error(400, "invalid_request_error"))
        assertFalse(runBlocking { cloud.holds(key, "not-a-file") })

        // A service that is down has not said the deposit is gone: sending the pages again would be a guess.
        server.enqueue(error(500, "api_error"))
        try {
            runBlocking { cloud.holds(key, "file_abc") }
            fail("expected an LlmException")
        } catch (e: LlmException) {
            assertEquals(LlmFailure.OTHER, e.failure)
        }
        server.enqueue(error(401, "authentication_error"))
        try {
            runBlocking { cloud.holds(key, "file_abc") }
            fail("expected an LlmException")
        } catch (e: LlmException) {
            assertEquals(LlmFailure.UNAUTHORIZED, e.failure)
        }
    }

    @Test
    fun `usage and truncation reach the caller`() {
        server.enqueue(
            cloudReply(
                """
                {"id":"msg_06","type":"message","role":"assistant","model":"claude-opus-5-5",
                 "content":[{"type":"text","text":"Une partie"}],
                 "stop_reason":"max_tokens","stop_sequence":null,
                 "usage":{"input_tokens":120,"output_tokens":900,"cache_creation_input_tokens":1900,"cache_read_input_tokens":0,
                          "output_tokens_details":{"thinking_tokens":300}}}
                """.trimIndent(),
            ),
        )
        val reply = runBlocking { cloud.complete(key, LlmRequest(prompt = "Bonjour")) }
        assertTrue(reply.truncated)
        assertEquals(LlmUsage(inputTokens = 120, outputTokens = 900, thinkingTokens = 300, cacheReadTokens = 0, cacheWriteTokens = 1900), reply.usage)

        server.enqueue(cloudReply())
        val normal = runBlocking { cloud.complete(key, LlmRequest(prompt = "Bonjour")) }
        assertFalse(normal.truncated)
        assertNotNull(normal.usage)
    }

    @Test
    fun `the reason of a failure reaches the caller`() {
        server.enqueue(error(529, "overloaded_error"))
        assertEquals(LlmDetail.OVERLOADED, failureOf().detail)
        server.enqueue(error(402, "billing_error"))
        assertEquals(LlmDetail.BILLING, failureOf().detail)
        server.enqueue(error(504, "timeout_error"))
        assertEquals(LlmDetail.TIMEOUT, failureOf().detail)
        server.enqueue(error(500, "api_error"))
        assertEquals(LlmDetail.OVERLOADED, failureOf().detail)
        server.enqueue(error(502, "api_error"))
        assertEquals(LlmDetail.OVERLOADED, failureOf().detail)
        // A plain 400 is nothing to wait for.
        server.enqueue(error(400, "invalid_request_error"))
        assertEquals(LlmDetail.NONE, failureOf().detail)
        // A 429 is a rate limit unless it says that the spend is the cause.
        server.enqueue(error(429, "rate_limit_error"))
        failureOf().also {
            assertEquals(LlmFailure.RATE_LIMITED, it.failure)
            assertEquals(LlmDetail.NONE, it.detail)
        }
        server.enqueue(
            MockResponse().setResponseCode(429).setHeader("content-type", "application/json").setHeader("x-should-retry", "false")
                .setBody("""{"type":"error","error":{"type":"rate_limit_error","message":"You have reached your workspace spend limit."},"request_id":"req_2"}"""),
        )
        failureOf().also {
            assertEquals(LlmFailure.RATE_LIMITED, it.failure)
            assertEquals(LlmDetail.BILLING, it.detail)
        }
    }

    @Test
    fun `a spent credit balance, answered 400, is a billing failure`() {
        for (message in listOf(
            "Your credit balance is too low to access the Anthropic API. Please go to Plans & Billing to upgrade or purchase credits.",
            "You have reached your specified API usage limits. You will regain access on 2027-01-01 at 00:00 UTC.",
        )) {
            server.enqueue(
                MockResponse().setResponseCode(400).setHeader("content-type", "application/json").setHeader("x-should-retry", "false")
                    .setBody("""{"type":"error","error":{"type":"invalid_request_error","message":"$message"},"request_id":"req_3"}"""),
            )
            val failure = failureOf()
            assertEquals(message, LlmDetail.BILLING, failure.detail)
            assertEquals(message, texts.get(R.string.ai_error_cloud_billing), failure.message)
        }
    }

    @Test
    fun `a request that names its route is not retried by the SDK, one that does not name it is`() {
        val retrying = ClaudeCloud(texts, baseUrl = server.url("/").toString().trimEnd('/'))
        try {
            val failing = MockResponse().setResponseCode(500).setHeader("content-type", "application/json").setHeader("x-should-retry", "true")
                .setBody("""{"type":"error","error":{"type":"api_error","message":"boom"}}""")
            fun send(request: LlmRequest) =
                runBlocking { runCatching { retrying.complete(key, request) }.exceptionOrNull() as LlmException }
            val before = server.requestCount
            repeat(3) { server.enqueue(failing) }
            send(LlmRequest(prompt = "Bonjour", route = io.github.benidrissa.lectio.model.LlmRoute.CLOUD))
            assertEquals(1, server.requestCount - before)
            val mid = server.requestCount
            repeat(3) { server.enqueue(failing) }
            send(LlmRequest(prompt = "Bonjour"))
            assertEquals(3, server.requestCount - mid)
        } finally {
            retrying.reset()
        }
    }

    @Test
    fun `a refusal, a cut and an empty reply carry what they used`() {
        server.enqueue(
            cloudReply(
                """
                {"id":"msg_10","type":"message","role":"assistant","model":"claude-opus-5-5","content":[],
                 "stop_reason":"refusal","stop_sequence":null,"usage":{"input_tokens":7,"output_tokens":3}}
                """.trimIndent(),
            ),
        )
        server.enqueue(
            cloudReply(
                """
                {"id":"msg_11","type":"message","role":"assistant","model":"claude-opus-5-5",
                 "content":[{"type":"thinking","thinking":"","signature":"sig"}],
                 "stop_reason":"max_tokens","stop_sequence":null,"usage":{"input_tokens":10,"output_tokens":16000}}
                """.trimIndent(),
            ),
        )
        server.enqueue(
            cloudReply(
                """
                {"id":"msg_12","type":"message","role":"assistant","model":"claude-opus-5-5","content":[],
                 "stop_reason":"end_turn","stop_sequence":null,"usage":{"input_tokens":4,"output_tokens":0}}
                """.trimIndent(),
            ),
        )
        val refused = failureOf().usage
        assertEquals(7, refused?.inputTokens)
        assertEquals(3, refused?.outputTokens)
        assertEquals(16_000, failureOf().usage?.outputTokens)
        assertEquals(4, failureOf().usage?.inputTokens)
        // A failure without an answer from the service has no usage.
        server.enqueue(error(500, "api_error"))
        assertEquals(null, failureOf().usage)
    }

    @Test
    fun `a refusal, a cut and an empty reply have their own reason`() {
        server.enqueue(
            cloudReply(
                """
                {"id":"msg_07","type":"message","role":"assistant","model":"claude-opus-5-5","content":[],
                 "stop_reason":"refusal","stop_sequence":null,"usage":{"input_tokens":1,"output_tokens":0}}
                """.trimIndent(),
            ),
        )
        server.enqueue(
            cloudReply(
                """
                {"id":"msg_08","type":"message","role":"assistant","model":"claude-opus-5-5",
                 "content":[{"type":"thinking","thinking":"","signature":"sig"}],
                 "stop_reason":"max_tokens","stop_sequence":null,"usage":{"input_tokens":10,"output_tokens":16000}}
                """.trimIndent(),
            ),
        )
        server.enqueue(
            cloudReply(
                """
                {"id":"msg_09","type":"message","role":"assistant","model":"claude-opus-5-5","content":[],
                 "stop_reason":"end_turn","stop_sequence":null,"usage":{"input_tokens":1,"output_tokens":0}}
                """.trimIndent(),
            ),
        )
        assertEquals(LlmDetail.REFUSED, failureOf().detail)
        assertEquals(LlmDetail.TRUNCATED, failureOf().detail)
        assertEquals(LlmDetail.EMPTY, failureOf().detail)
    }
}
