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
import org.junit.Assert.assertNull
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
            return LlmReply(answer, engine ?: AiEngineKind.CLOUD, if (engine == AiEngineKind.LOCAL_MODEL) "gemma-4-e2b" else "claude-opus-5-5")
        }
    }

    private val passage = TutorPassage("Cours de psychologie", "La mémoire de travail", "La mémoire de travail garde peu d'éléments à la fois.", 1, 1)

    private fun reader(text: String) = TutorMessage(fromTutor = false, text = text)

    private fun tutor(text: String) = TutorMessage(fromTutor = true, text = text)

    /** A phone with a model installed and a cloud key with the agreement: either can answer. */
    private class Both : LlmClient {
        override suspend fun ready(): AiEngineKind? = AiEngineKind.LOCAL_MODEL

        override suspend fun ready(route: LlmRoute): AiEngineKind? = if (route == LlmRoute.CLOUD) AiEngineKind.CLOUD else AiEngineKind.LOCAL_MODEL

        override suspend fun complete(request: LlmRequest): LlmReply = LlmReply("Oui ?", AiEngineKind.CLOUD, "claude-opus-5-5")
    }

    @Test
    fun `the cloud model answers when it can, else the model on the phone, and the phone alone when the person asked for it`() =
        runTest {
            assertEquals(AiEngineKind.CLOUD, Tutor(Recording(AiEngineKind.CLOUD)).engine())
            assertEquals(AiEngineKind.LOCAL_MODEL, Tutor(Recording(AiEngineKind.LOCAL_MODEL)).engine())
            assertTrue(Tutor(Recording(AiEngineKind.LOCAL_MODEL)).ready())
            assertNull(Tutor(Recording(null)).engine())
            assertFalse(Tutor(Recording(null)).ready())

            // With both, the cloud leads the dialogue: it does it best.
            assertEquals(AiEngineKind.CLOUD, Tutor(Both()).engine())
            // « IA sur le téléphone uniquement » : nothing leaves the phone, even with a key.
            assertEquals(AiEngineKind.LOCAL_MODEL, Tutor(Both(), phoneOnly = { true }).engine())
            assertNull(Tutor(Recording(AiEngineKind.CLOUD), phoneOnly = { true }).engine())
        }

    @Test
    fun `the model on the phone gets the start of the passage, the last messages and a small answer`() =
        runTest {
            val llm = Recording(AiEngineKind.LOCAL_MODEL, answer = "Que dit la première phrase ?")
            val paragraph = "Une phrase du passage. ".repeat(52).trim()
            val long = passage.copy(text = listOf(paragraph, paragraph, paragraph).joinToString("\n\n"))
            assertTrue(long.text.length > 3_000)
            val said =
                listOf(
                    reader("Un."), tutor("Première question ?"), reader("Deux."), tutor("Deuxième question ?"),
                    reader("x".repeat(900)), tutor("Troisième question ?"), reader("Quatre."),
                )
            val reply = Tutor(llm).reply(long, said)
            assertEquals(AiEngineKind.LOCAL_MODEL, reply.engine)

            val request = llm.requests.single()
            assertEquals(LlmRoute.LOCAL, request.route)
            assertEquals(400, request.maxOutputTokens)
            assertFalse(request.cacheSystem)
            assertEquals("Quatre.", request.prompt)
            // Two whole paragraphs fit in 3 000 characters, the third does not: the tutor is told that it has the beginning only.
            val system = request.system.orEmpty()
            assertTrue(system.contains("<passage>\n$paragraph\n\n$paragraph\n</passage>"))
            assertTrue(system.endsWith("seul le début est donné ci-dessus."))
            // The last four messages only, the long one shortened.
            assertEquals(listOf(false, true, false, true), request.history.map { it.fromModel })
            assertEquals(listOf("Deux.", "Deuxième question ?", "x".repeat(500), "Troisième question ?"), request.history.map { it.text })
        }

    @Test
    fun `what the phone's model adds in another voice after its answer is not shown to the reader`() =
        runTest {
            suspend fun shown(answer: String, engine: AiEngineKind = AiEngineKind.LOCAL_MODEL) =
                Tutor(Recording(engine, answer = answer)).reply(passage, listOf(reader("Un."))).text
            val question = "Le texte dit autre chose. Qu'en pensez-vous ?"

            // Seen with Gemma 4 E4B and E2B on the tutor's real rules.
            assertEquals(question, shown("$question\n\n[Application : Le rappel actif]"))
            assertEquals(question, shown("$question\n\nApplication :"))
            // A label before its first words, then its own answer to its own question: only what it said as the tutor is kept.
            assertEquals(question, shown("Application : $question\n\nApplication :\n\nApplication : La différence est la suivante.\n\nApplication :"))
            assertEquals(question, shown("Assistant : $question\n\nPersonne : Je ne sais pas.\n\nAssistant : Alors voici la réponse."))
            // Several paragraphs of its own are all kept, a word that merely starts like a name is not one, and neither is a
            // line of its own that begins with the word.
            assertEquals("Oui.\n\nApplications possibles : lesquelles ?", shown("Oui.\n\nApplications possibles : lesquelles ?"))
            assertEquals("Oui.\n\nApplication : calculons avec 5 %.", shown("Oui.\n\nApplication : calculons avec 5 %."))
            // A line of the app first, then its answer.
            assertEquals(question, shown("[Application : Le rappel actif]\n\n$question"))
            // The cloud model's words are left as they are.
            assertEquals("$question\n\nApplication :", shown("$question\n\nApplication :", AiEngineKind.CLOUD))
        }

    @Test
    fun `a phone's model that said nothing of its own is a failure, not an empty answer`() =
        runTest {
            for (answer in listOf("Application :\n\nPersonne : Je ne sais pas.", "Personne : Je ne sais pas.\n\nAssistant : Voici.", "[Application : rien]", "Tuteur :")) {
                try {
                    Tutor(Recording(AiEngineKind.LOCAL_MODEL, answer = answer)).reply(passage, listOf(reader("Un.")))
                    fail("expected a failure for « $answer »")
                } catch (e: LlmException) {
                    assertEquals(LlmFailure.OTHER, e.failure)
                }
            }
        }

    @Test
    fun `when the person chose the phone alone the cloud is never asked, even when no model is left on the phone`() =
        runTest {
            // The screen was open on the phone's model; the model was deleted since, and a cloud key exists.
            val llm = Recording(AiEngineKind.CLOUD)
            Tutor(llm, phoneOnly = { true }).reply(passage, listOf(reader("Un.")))
            assertEquals(LlmRoute.LOCAL, llm.requests.single().route)
            // Without that choice and with nobody ready, the cloud is the one asked: its refusal says what is missing.
            val nobody = Recording(null)
            Tutor(nobody).reply(passage, listOf(reader("Un.")))
            assertEquals(LlmRoute.CLOUD, nobody.requests.single().route)
        }

    @Test
    fun `whatever is said, what the phone's model is asked fits the smallest working memory of the catalogue`() =
        runTest {
            val llm = Recording(AiEngineKind.LOCAL_MODEL)
            val tutor = Tutor(llm)
            val long = passage.copy(documentTitle = "T".repeat(60), heading = "S".repeat(80), text = ("Mot ".repeat(300).trim() + ".\n\n").repeat(10).trim())
            val said = ArrayList<TutorMessage>()
            repeat(tutor.limits.maxReaderMessages) { turn ->
                said.add(reader("r".repeat(tutor.limits.maxMessageChars)))
                tutor.reply(long, said)
                if (turn < tutor.limits.maxReaderMessages - 1) said.add(tutor("t".repeat(2_000)))
            }
            assertEquals(tutor.limits.maxReaderMessages, llm.requests.size)
            for (request in llm.requests) {
                // As the phone's runner counts: three characters to a token, the labels of the folded conversation included.
                val chars = request.system.orEmpty().length + request.prompt.length + request.history.sumOf { it.text.length + 14 } + 28
                val tokens = Math.ceil(chars / 3.0).toInt() + request.maxOutputTokens
                assertTrue("$tokens tokens", tokens <= 4096)
            }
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
