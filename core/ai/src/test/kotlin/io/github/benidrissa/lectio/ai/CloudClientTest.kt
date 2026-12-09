package io.github.benidrissa.lectio.ai

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmEffort
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmRequest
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
