package io.github.benidrissa.lectio.tutor

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmEffort
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LlmTurn
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TutorTest {
    /** A model that records what it is asked and answers what the test says. */
    private class Recording(var engine: AiEngineKind? = AiEngineKind.CLOUD, var answer: String = "  Que dit la première phrase ?  ") : LlmClient {
        val requests = ArrayList<LlmRequest>()
        var failure: LlmException? = null

        override suspend fun ready(): AiEngineKind? = engine

        override suspend fun complete(request: LlmRequest): LlmReply {
            requests.add(request)
            failure?.let { throw it }
            return LlmReply(answer, AiEngineKind.CLOUD, "claude-opus-5-5")
        }
    }

    private val passage = TutorPassage("Cours de psychologie", "La mémoire de travail", "La mémoire de travail garde peu d'éléments à la fois.", 1, 1)

    private fun reader(text: String) = TutorMessage(fromTutor = false, text = text)

    private fun tutor(text: String) = TutorMessage(fromTutor = true, text = text)

    @Test
    fun `the tutor is ready only when the cloud model is`() =
        runTest {
            assertTrue(Tutor(Recording(AiEngineKind.CLOUD)).ready())
            // A model on the phone does not make the tutor ready: it has not been measured on this task.
            assertFalse(Tutor(Recording(AiEngineKind.LOCAL_MODEL)).ready())
            assertFalse(Tutor(Recording(null)).ready())
        }

    @Test
    fun `the first message goes to the cloud model with the passage in a system prompt kept in the cache`() =
        runTest {
            val llm = Recording()
            val reply = Tutor(llm).reply(passage, listOf(reader("Je ne comprends pas ce passage.")))
            assertEquals("Que dit la première phrase ?", reply.text)
            assertEquals(AiEngineKind.CLOUD, reply.engine)
            val request = llm.requests.single()
            assertEquals(LlmRoute.CLOUD, request.route)
            assertEquals(LlmEffort.LOW, request.effort)
            assertTrue(request.cacheSystem)
            assertEquals("Je ne comprends pas ce passage.", request.prompt)
            assertTrue(request.history.isEmpty())
            val system = request.system.orEmpty()
            assertTrue(system.contains("<titre_du_document>Cours de psychologie</titre_du_document>"))
            assertTrue(system.contains("<section>La mémoire de travail</section>"))
            assertTrue(system.contains("<passage>\nLa mémoire de travail garde peu d'éléments à la fois.\n</passage>"))
        }

    @Test
    fun `later messages carry what was said before, and the system prompt does not change`() =
        runTest {
            val llm = Recording()
            val tutor = Tutor(llm)
            tutor.reply(passage, listOf(reader("Je bloque.")))
            tutor.reply(passage, listOf(reader("Je bloque."), tutor("Où exactement ?"), reader("Sur « peu d'éléments ».")))
            val (first, second) = llm.requests
            assertEquals(first.system, second.system)
            assertEquals(listOf(LlmTurn(false, "Je bloque."), LlmTurn(true, "Où exactement ?")), second.history)
            assertEquals("Sur « peu d'éléments ».", second.prompt)
        }

    @Test
    fun `a passage that was cut says so, and a passage without heading has no section line`() {
        val cut = TutorPrompts.system(passage.copy(heading = "", cut = true))
        assertFalse(cut.contains("<section>"))
        assertTrue(cut.endsWith("seul le début est donné ci-dessus."))
        assertFalse(TutorPrompts.system(passage).contains("seul le début"))
    }

    @Test
    fun `the last allowed message asks the tutor to conclude, and the one after is refused`() =
        runTest {
            val llm = Recording()
            val tutor = Tutor(llm, TutorLimits(maxReaderMessages = 2))
            val two = listOf(reader("Un."), tutor("Question ?"), reader("Deux."))
            assertEquals(1, tutor.remaining(two.take(1)))
            assertEquals(0, tutor.remaining(two))
            tutor.reply(passage, two.take(1))
            assertEquals("Un.", llm.requests.last().prompt)
            tutor.reply(passage, two)
            assertTrue(llm.requests.last().prompt.startsWith("Deux.\n\n[Application : c'est le dernier message"))
            val three = two + tutor("Conclusion.") + reader("Trois.")
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { tutor.reply(passage, three) } }
            assertEquals(2, llm.requests.size)
        }

    @Test
    fun `a message longer than the limit is shortened, and blank or doubled messages are tidied`() =
        runTest {
            val llm = Recording()
            val tutor = Tutor(llm, TutorLimits(maxMessageChars = 10))
            tutor.reply(passage, listOf(reader("abcdefghijklmnop")))
            assertEquals("abcdefghij", llm.requests.last().prompt)
            tutor.reply(passage, listOf(reader("Un."), reader("Deux."), tutor("  "), tutor("Oui ?"), reader(" Trois ")))
            assertEquals(listOf(LlmTurn(false, "Un.\n\nDeux."), LlmTurn(true, "Oui ?")), llm.requests.last().history)
            assertEquals("Trois", llm.requests.last().prompt)
        }

    @Test
    fun `nothing to answer is an error of the caller, and a failure of the model is passed on`() =
        runTest {
            val llm = Recording()
            val tutor = Tutor(llm)
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { tutor.reply(passage, emptyList()) } }
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { tutor.reply(passage, listOf(reader("Un."), tutor("Deux ?"))) } }
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { tutor.reply(passage, listOf(tutor("Bonjour."), reader("Un."))) } }
            assertTrue(llm.requests.isEmpty())
            llm.failure = LlmException(LlmFailure.NETWORK, "Pas de réseau.")
            try {
                tutor.reply(passage, listOf(reader("Un.")))
                fail("expected an LlmException")
            } catch (e: LlmException) {
                assertEquals(LlmFailure.NETWORK, e.failure)
            }
        }
}
