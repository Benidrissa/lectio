package io.github.benidrissa.lectio.ai

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LlmTurn
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** A conversation ([LlmRequest.history]) as each model receives it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ConversationTest {
    private val server = MockWebServer()
    private val texts = AiTexts(ApplicationProvider.getApplicationContext())
    private lateinit var cloud: ClaudeCloud

    private val history =
        listOf(
            LlmTurn(fromModel = false, text = "Je ne comprends pas ce passage."),
            LlmTurn(fromModel = true, text = "Que dit la première phrase, avec tes mots ?"),
        )

    @Before
    fun setUp() {
        server.start()
        cloud = ClaudeCloud(texts, baseUrl = server.url("/").toString().trimEnd('/'), maxRetries = 0)
    }

    @After
    fun tearDown() {
        cloud.reset()
        server.shutdown()
    }

    @Test
    fun `the cloud model receives the earlier messages in order, each under its role, then the new one`() {
        server.enqueue(cloudReply())
        runBlocking {
            cloud.complete(
                "sk-ant-api03-test-key-0123456789",
                LlmRequest(system = "Tu es un tuteur.", prompt = "Qu'elle parle du survol.", history = history, route = LlmRoute.CLOUD, cacheSystem = true),
            )
        }
        val body = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
        val messages = body.getValue("messages").jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant", "user"), messages.map { it.getValue("role").jsonPrimitive.content })
        assertEquals(
            listOf("Je ne comprends pas ce passage.", "Que dit la première phrase, avec tes mots ?", "Qu'elle parle du survol."),
            messages.map { it.getValue("content").jsonPrimitive.content },
        )
        // The system prompt is the part that stays the same from one message to the next: it is the one marked for the cache.
        assertEquals("ephemeral", body.getValue("system").jsonArray[0].jsonObject.getValue("cache_control").jsonObject.getValue("type").jsonPrimitive.content)
    }

    @Test
    fun `a single question is still one user message`() {
        server.enqueue(cloudReply())
        runBlocking { cloud.complete("sk-ant-api03-test-key-0123456789", LlmRequest(prompt = "Bonjour")) }
        val body = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
        assertEquals(1, body.getValue("messages").jsonArray.size)
    }

    @Test
    fun `the model on the phone receives the conversation as one text that ends on its turn to speak`() {
        val folded = foldHistory(LlmRequest(system = "Tu es un tuteur.", prompt = "Qu'elle parle du survol.", history = history))
        assertTrue(folded.history.isEmpty())
        assertEquals("Tu es un tuteur.", folded.system)
        assertEquals(
            "Personne : Je ne comprends pas ce passage.\n\n" +
                "Assistant : Que dit la première phrase, avec tes mots ?\n\n" +
                "Personne : Qu'elle parle du survol.\n\n" +
                "Assistant :",
            folded.prompt,
        )
    }

    @Test
    fun `a request without history is not touched`() {
        val request = LlmRequest(prompt = "Bonjour")
        assertSame(request, foldHistory(request))
        assertFalse(foldHistory(request).prompt.startsWith("Personne"))
    }
}
