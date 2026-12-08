package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LookupRequest
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationException
import io.github.benidrissa.lectio.model.TranslationFlag
import io.github.benidrissa.lectio.model.TranslationHint
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.TranslationSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What happens when the cloud cannot be used, and who is never allowed to take its place unasked. */
@OptIn(ExperimentalCoroutinesApi::class)
class FailureTest {
    private val phoneOnly = FakeSettings(AppSettings(translation = TranslationSettings(phoneOnly = true)))

    private fun sentencesOf(k: Int, count: Int) = (k until k + count).joinToString(" ") { Corpus.en(it) }

    @Test
    fun `when the network fails the work waits, says it is offline, never turns to the phone, and goes on by itself when the network is back`() = runTest {
        val llm = ScriptedLlm(cloudReady = true, localReady = true)
        llm.respond = { request, _ -> if (request.route == LlmRoute.CLOUD && testScheduler.currentTime < 1_000) throw LlmException(LlmFailure.NETWORK, "offline") else ScriptedLlm.honest(request) }
        val rig = rig(numberedDoc(3, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 2)
        advanceTimeBy(700) // the request left at 500 and failed after its backoff; the next attempt is in a few hundred milliseconds
        assertEquals(TranslationPhase.WAITING, session.state.value.phase)
        assertEquals(TranslationProblem.OFFLINE, session.state.value.problem)
        assertEquals(AiEngineKind.CLOUD, session.state.value.engine)
        assertNull(session.state.value.view[0])
        advanceUntilIdle()
        assertEquals(TranslationPhase.IDLE, session.state.value.phase)
        assertNull(session.state.value.problem)
        assertEquals(sentencesOf(1, 3), session.state.value.view[0]!!.text)
        assertEquals(AiEngineKind.CLOUD, session.state.value.view[0]!!.engine)
        assertTrue("the phone's model never took over", llm.localRequests.isEmpty())
        session.close()
    }

    @Test
    fun `when the network stays down the work stops, still offline, and only the person can turn to the phone`() = runTest {
        val llm = ScriptedLlm(cloudReady = true, localReady = true)
        llm.respond = { request, _ -> if (request.route == LlmRoute.CLOUD) throw LlmException(LlmFailure.NETWORK, "offline") else ScriptedLlm.honest(request) }
        val rig = rig(numberedDoc(3, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 2)
        advanceUntilIdle()
        assertEquals(TranslationPhase.STOPPED, session.state.value.phase)
        assertEquals(TranslationProblem.OFFLINE, session.state.value.problem)
        assertEquals("one request and its three waits, three times: bounded", 12, llm.cloudRequests.size)
        assertTrue(llm.localRequests.isEmpty())

        session.continueOnPhone()
        advanceUntilIdle()
        val state = session.state.value
        assertEquals(AiEngineKind.LOCAL_MODEL, state.engine)
        assertEquals(TranslationPhase.IDLE, state.phase)
        assertNull(state.problem)
        assertEquals(3, llm.localRequests.size) // one block a request
        assertEquals(12, llm.cloudRequests.size) // and nothing more for the cloud
        val block = state.view[0]!!
        assertEquals(AiEngineKind.LOCAL_MODEL, block.engine)
        assertEquals(sentencesOf(1, 3), block.text)
        assertEquals(listOf(0, 1, 2), block.sentenceMap)
        assertTrue(TranslationFlag.ALIGNMENT_GUESSED in block.flags)
        assertTrue(llm.localRequests.all { !it.cacheSystem && it.system!!.length < 1_200 })
        session.close()
    }

    @Test
    fun `a transient failure is tried again when the reader moves on, without being asked`() = runTest {
        val llm = ScriptedLlm()
        var online = false
        llm.respond = { request, _ -> if (!online) throw LlmException(LlmFailure.NETWORK, "offline") else ScriptedLlm.honest(request) }
        val rig = rig(numberedDoc(30, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(TranslationPhase.STOPPED, session.state.value.phase)
        online = true
        session.follow(10, 10)
        advanceUntilIdle()
        assertNull(session.state.value.problem)
        assertNotNull(session.state.value.view[10])
        session.close()
    }

    @Test
    fun `without network and without a model on the phone the work waits, then stops, then resumes`() = runTest {
        val llm = ScriptedLlm()
        var online = false
        llm.respond = { request, _ -> if (!online) throw LlmException(LlmFailure.NETWORK, "offline") else ScriptedLlm.honest(request) }
        val rig = rig(numberedDoc(2, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceTimeBy(600)
        assertEquals(TranslationPhase.WAITING, session.state.value.phase)
        assertEquals(TranslationProblem.OFFLINE, session.state.value.problem)
        advanceUntilIdle()
        assertEquals(TranslationPhase.STOPPED, session.state.value.phase)
        val sent = llm.requests.size
        online = true
        session.resume()
        advanceUntilIdle()
        assertTrue(llm.requests.size > sent)
        assertNotNull(session.state.value.view[0])
        assertEquals(TranslationPhase.IDLE, session.state.value.phase)
        session.close()
    }

    @Test
    fun `a failing service is waited for and the work goes on by itself, and still never turns to the phone`() = runTest {
        for (failure in listOf(LlmException(LlmFailure.OTHER, "529", detail = LlmDetail.OVERLOADED), LlmException(LlmFailure.OTHER, "500"))) {
            val start = testScheduler.currentTime
            val llm = ScriptedLlm(cloudReady = true, localReady = true)
            llm.respond = { request, _ -> if (testScheduler.currentTime < start + 1_000) throw failure else ScriptedLlm.honest(request) }
            val rig = rig(numberedDoc(2, sentences = 3), llm)
            val session = rig.open()
            session.follow(0, 0)
            advanceTimeBy(600)
            assertEquals(TranslationPhase.WAITING, session.state.value.phase)
            assertEquals(TranslationProblem.SERVICE_BUSY, session.state.value.problem)
            advanceUntilIdle()
            assertEquals(TranslationPhase.IDLE, session.state.value.phase)
            assertNotNull(session.state.value.view[0])
            assertTrue(llm.localRequests.isEmpty())
            session.close()
        }
    }

    @Test
    fun `the rate limit is waited out with the backoff, then one request at a time`() = runTest {
        val llm = ScriptedLlm()
        val times = ArrayList<Long>()
        llm.respond = { request, n ->
            times.add(testScheduler.currentTime)
            if (n < 2) throw LlmException(LlmFailure.RATE_LIMITED, "429") else ScriptedLlm.honest(request)
        }
        val rig = rig(numberedDoc(3, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(listOf(500L, 550L, 650L), times.take(3))
        assertNotNull(session.state.value.view[0])
        session.close()
    }

    @Test
    fun `a refused key stops everything at once, and a new window does not try again`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { _, _ -> throw LlmException(LlmFailure.UNAUTHORIZED, "401") }
        val rig = rig(numberedDoc(30), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        assertEquals(TranslationProblem.KEY_REFUSED, session.state.value.problem)
        assertEquals(TranslationPhase.STOPPED, session.state.value.phase)
        session.follow(10, 10)
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        session.close()
    }

    @Test
    fun `an agreement taken back stops the work and does not fall back on the phone`() = runTest {
        val llm = ScriptedLlm(cloudReady = true, localReady = true)
        llm.respond = { request, n -> if (n >= 1) throw LlmException(LlmFailure.NOT_READY, "withdrawn") else ScriptedLlm.honest(request) }
        val rig = rig(numberedDoc(30, sentences = 5), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(TranslationProblem.CONSENT_WITHDRAWN, session.state.value.problem)
        assertTrue(llm.localRequests.isEmpty())
        // The person presses "carry on" and the agreement is still withdrawn: the work stops again, it does not go to the phone.
        session.resume()
        advanceUntilIdle()
        assertEquals(TranslationProblem.CONSENT_WITHDRAWN, session.state.value.problem)
        assertTrue(llm.localRequests.isEmpty())
        session.close()
    }

    @Test
    fun `a billing problem stops the work`() = runTest {
        val billing = ScriptedLlm()
        billing.respond = { _, _ -> throw LlmException(LlmFailure.OTHER, "402", detail = LlmDetail.BILLING) }
        val rig = rig(numberedDoc(2, sentences = 3), billing)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(1, billing.requests.size)
        assertEquals(TranslationProblem.BILLING, session.state.value.problem)
        session.close()
    }

    @Test
    fun `a spend limit that comes back as a rate limit stops the work at once, with no waiting and no second request`() = runTest {
        val limit = ScriptedLlm()
        limit.respond = { _, _ -> throw LlmException(LlmFailure.RATE_LIMITED, "429", detail = LlmDetail.BILLING) }
        val rig = rig(numberedDoc(2, sentences = 3), limit)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(1, limit.requests.size)
        assertEquals(TranslationProblem.BILLING, session.state.value.problem)
        session.close()
    }

    // ---- the phone ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `with the phone only, nothing is ever sent to the cloud, not a translation and not a word`() = runTest {
        val llm = ScriptedLlm(cloudReady = true, localReady = true)
        llm.respond = { request, _ ->
            if (request.prompt.contains("<selection")) LlmReply("TRANSLATION: sensitive", AiEngineKind.LOCAL_MODEL, "gemma-4-e2b") else ScriptedLlm.honest(request)
        }
        val rig = rig(numberedDoc(3, sentences = 3), llm, settings = phoneOnly)
        val session = rig.open()
        session.follow(0, 2)
        advanceUntilIdle()
        assertEquals(AiEngineKind.LOCAL_MODEL, session.state.value.engine)
        assertEquals(3, llm.localRequests.size)
        assertTrue(llm.cloudRequests.isEmpty())
        assertEquals(0.0, session.state.value.spentUsd, 0.0)
        val meaning = rig.translator.lookup(LookupRequest(TranslationDirection.FR_TO_EN, "sensible", "Le seuil est sensible.")).getOrThrow()
        assertEquals(AiEngineKind.LOCAL_MODEL, meaning.engine)
        assertTrue(llm.cloudRequests.isEmpty())
        val availability = rig.translator.availability()
        assertEquals(AiEngineKind.LOCAL_MODEL, availability.engine)
        assertEquals(false, availability.cloudReady)
        session.close()
    }

    @Test
    fun `choosing the phone only while the cloud is at work moves the next requests to the phone`() = runTest {
        val llm = ScriptedLlm(cloudReady = true, localReady = true)
        val rig = rig(numberedDoc(30, sentences = 5), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        val cloud = llm.cloudRequests.size
        assertTrue(cloud > 0 && llm.localRequests.isEmpty())
        rig.settings.update { it.copy(translation = TranslationSettings(phoneOnly = true)) }
        session.follow(20, 20)
        advanceUntilIdle()
        assertEquals(cloud, llm.cloudRequests.size)
        assertTrue(llm.localRequests.isNotEmpty())
        assertEquals(AiEngineKind.LOCAL_MODEL, session.state.value.engine)
        // Taking the choice back brings the cloud back.
        rig.settings.update { it.copy(translation = TranslationSettings(phoneOnly = false)) }
        session.follow(25, 25)
        advanceUntilIdle()
        assertEquals(AiEngineKind.CLOUD, session.state.value.engine)
        session.close()
    }

    @Test
    fun `with the phone only and no model on the phone nothing is sent anywhere`() = runTest {
        val llm = ScriptedLlm(cloudReady = true, localReady = false)
        val rig = rig(numberedDoc(3), llm, settings = phoneOnly)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(0, llm.requests.size)
        assertEquals(TranslationProblem.NO_ENGINE, session.state.value.problem)
        assertEquals(TranslationPhase.STOPPED, session.state.value.phase)
        assertEquals(TranslationHint.INSTALL_LOCAL_MODEL, rig.translator.availability().hint)
        assertEquals(TranslationProblem.NO_ENGINE, (rig.translator.lookup(LookupRequest(TranslationDirection.FR_TO_EN, "x", "y")).exceptionOrNull() as TranslationException).problem)
        session.close()
    }

    @Test
    fun `with no key and a model installed the phone translates by itself, and the availability agrees`() = runTest {
        val llm = ScriptedLlm(cloudReady = false, localReady = true)
        val rig = rig(numberedDoc(2, sentences = 3), llm, status = AiStatus(cloudKeySet = false))
        val availability = rig.translator.availability()
        assertEquals(AiEngineKind.LOCAL_MODEL, availability.engine)
        assertTrue(availability.localReady)
        assertEquals(TranslationHint.ADD_CLOUD_KEY, availability.hint)
        val session = rig.open()
        session.follow(0, 1)
        advanceUntilIdle()
        assertEquals(2, llm.localRequests.size)
        assertEquals(0, llm.cloudRequests.size)
        assertEquals(AiEngineKind.LOCAL_MODEL, session.state.value.engine)
        assertNull(session.state.value.problem)
        assertNotNull(session.state.value.view[1])
        // A word is looked up by the phone as well.
        llm.respond = { request, _ -> LlmReply("TRANSLATION: sensitive", AiEngineKind.LOCAL_MODEL, "gemma-4-e2b") }
        val meaning = rig.translator.lookup(LookupRequest(TranslationDirection.FR_TO_EN, "x", "y"))
        assertEquals(AiEngineKind.LOCAL_MODEL, meaning.getOrNull()?.engine)
        session.close()
    }

    @Test
    fun `without the agreement the hint asks for the agreement while the phone translates`() = runTest {
        val rig = rig(numberedDoc(1), ScriptedLlm(cloudReady = false, localReady = true), status = AiStatus(cloudKeySet = true, cloudConsent = false))
        val availability = rig.translator.availability()
        assertEquals(AiEngineKind.LOCAL_MODEL, availability.engine)
        assertEquals(TranslationHint.GIVE_CONSENT, availability.hint)
    }

    @Test
    fun `with no key and no model nothing is sent anywhere, and a word is not sent either`() = runTest {
        val llm = ScriptedLlm(cloudReady = false, localReady = false)
        val rig = rig(numberedDoc(2, sentences = 3), llm, status = AiStatus(cloudKeySet = false))
        assertNull(rig.translator.availability().engine)
        val session = rig.open()
        session.follow(0, 1)
        advanceUntilIdle()
        assertEquals(0, llm.requests.size)
        assertEquals(TranslationProblem.NO_ENGINE, session.state.value.problem)
        assertEquals(TranslationPhase.STOPPED, session.state.value.phase)
        assertEquals(TranslationProblem.NO_ENGINE, (rig.translator.lookup(LookupRequest(TranslationDirection.FR_TO_EN, "x", "y")).exceptionOrNull() as TranslationException).problem)
        assertEquals(0, llm.requests.size)
        session.close()
    }

    @Test
    fun `a session on the phone for want of a key moves to the cloud for its next requests once a key and the agreement appear`() = runTest {
        val llm = ScriptedLlm(cloudReady = false, localReady = true)
        val rig = rig(numberedDoc(30, sentences = 5), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(AiEngineKind.LOCAL_MODEL, session.state.value.engine)
        val phone = llm.localRequests.size
        assertTrue(phone > 0 && llm.cloudRequests.isEmpty())
        llm.cloudReady = true
        session.follow(20, 20)
        advanceUntilIdle()
        assertEquals(phone, llm.localRequests.size)
        assertTrue(llm.cloudRequests.isNotEmpty())
        assertEquals(AiEngineKind.CLOUD, session.state.value.engine)
        session.close()
    }

    @Test
    fun `a cloud that is set up and fails does not give way to the phone by itself`() = runTest {
        val llm = ScriptedLlm(cloudReady = true, localReady = true)
        llm.respond = { request, _ -> if (request.route == LlmRoute.CLOUD) throw LlmException(LlmFailure.OTHER, "busy") else ScriptedLlm.honest(request) }
        val rig = rig(numberedDoc(3, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 2)
        advanceUntilIdle()
        assertTrue(llm.cloudRequests.isNotEmpty())
        assertTrue(llm.localRequests.isEmpty())
        assertEquals(AiEngineKind.CLOUD, session.state.value.engine)
        assertNotNull(session.state.value.problem)
        session.close()
    }

    @Test
    fun `an agreement withdrawn in the middle stops the work, and carrying on chooses the engine again, the phone here`() = runTest {
        val llm = ScriptedLlm(cloudReady = true, localReady = true)
        var withdrawn = false
        llm.respond = { request, _ ->
            if (request.route == LlmRoute.CLOUD && withdrawn) throw LlmException(LlmFailure.NOT_READY, "no agreement") else ScriptedLlm.honest(request)
        }
        val rig = rig(numberedDoc(30, sentences = 5), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(AiEngineKind.CLOUD, session.state.value.engine)
        withdrawn = true
        llm.cloudReady = false
        session.follow(20, 20)
        advanceUntilIdle()
        assertEquals(TranslationProblem.CONSENT_WITHDRAWN, session.state.value.problem)
        assertTrue(llm.localRequests.isEmpty())
        session.resume()
        advanceUntilIdle()
        assertEquals(AiEngineKind.LOCAL_MODEL, session.state.value.engine)
        assertTrue(llm.localRequests.isNotEmpty())
        session.close()
    }

    @Test
    fun `continuing on the phone is still offered and works with no key and no model installed before, then the model`() = runTest {
        val llm = ScriptedLlm(cloudReady = false, localReady = false)
        val rig = rig(numberedDoc(2, sentences = 3), llm, status = AiStatus(cloudKeySet = false))
        val session = rig.open()
        session.follow(0, 1)
        advanceUntilIdle()
        assertEquals(TranslationProblem.NO_ENGINE, session.state.value.problem)
        llm.localReady = true
        session.continueOnPhone()
        advanceUntilIdle()
        assertEquals(AiEngineKind.LOCAL_MODEL, session.state.value.engine)
        assertEquals(2, llm.localRequests.size)
        session.close()
    }

    @Test
    fun `when the phone is chosen in the settings and installed it is the engine, and the availability says so`() = runTest {
        val llm = ScriptedLlm(cloudReady = false, localReady = true)
        val rig = rig(numberedDoc(2, sentences = 3), llm, settings = phoneOnly)
        assertEquals(AiEngineKind.LOCAL_MODEL, rig.translator.availability().engine)
        val session = rig.open()
        session.follow(0, 1)
        advanceUntilIdle()
        assertEquals(2, llm.localRequests.size)
        assertNotNull(session.state.value.view[1])
        session.close()
    }

    @Test
    fun `with no engine at all the work says so, and starts when a model is installed and the person resumes`() = runTest {
        val llm = ScriptedLlm(cloudReady = false, localReady = false)
        val rig = rig(numberedDoc(2, sentences = 3), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(TranslationProblem.NO_ENGINE, session.state.value.problem)
        assertEquals(TranslationPhase.STOPPED, session.state.value.phase)
        llm.cloudReady = true
        session.resume()
        advanceUntilIdle()
        assertEquals(AiEngineKind.CLOUD, session.state.value.engine)
        assertNotNull(session.state.value.view[0])
        session.close()
    }

    @Test
    fun `a phone that runs out of memory stops the work, and resuming tries again`() = runTest {
        val llm = ScriptedLlm(cloudReady = false, localReady = true)
        var memory = false
        llm.respond = { request, _ -> if (!memory) throw LlmException(LlmFailure.OUT_OF_MEMORY, "oom") else ScriptedLlm.honest(request) }
        val rig = rig(numberedDoc(2, sentences = 3), llm, settings = phoneOnly)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(TranslationProblem.OUT_OF_MEMORY, session.state.value.problem)
        memory = true
        session.resume()
        advanceUntilIdle()
        assertNotNull(session.state.value.view[0])
        session.close()
    }

    @Test
    fun `the cloud translation wins in the view when both exist, and the two are kept apart`() = runTest {
        val llm = ScriptedLlm(cloudReady = true, localReady = true)
        val rig = rig(numberedDoc(3, sentences = 3), llm)
        val a = rig.open()
        a.continueOnPhone()
        a.follow(0, 0)
        advanceUntilIdle()
        assertEquals(AiEngineKind.LOCAL_MODEL, a.state.value.view[0]!!.engine)
        a.close()
        // A cloud session asked to translate that block again: the cloud's is written beside the phone's, and wins.
        val b = rig.open()
        b.follow(0, 0)
        advanceUntilIdle()
        assertEquals("what is stored is shown, the cloud is not asked for a block that is already translated", AiEngineKind.LOCAL_MODEL, b.state.value.view[0]!!.engine)
        b.retranslate(0)
        advanceUntilIdle()
        assertEquals(AiEngineKind.CLOUD, b.state.value.view[0]!!.engine)
        b.close()
        val c = rig.open()
        c.follow(0, 0)
        advanceUntilIdle()
        assertEquals(AiEngineKind.CLOUD, c.state.value.view[0]!!.engine)
        assertTrue(rig.root().resolve("fr_to_en/cloud/0.json").isFile && rig.root().resolve("fr_to_en/local_model/0.json").isFile)
        // On the phone, a block that the cloud has translated keeps the cloud's translation: nothing is asked of the phone for it.
        val before = llm.localRequests.size
        c.continueOnPhone()
        c.retranslate(0)
        advanceUntilIdle()
        assertEquals(before, llm.localRequests.size)
        assertEquals(AiEngineKind.CLOUD, c.state.value.view[0]!!.engine)
        c.close()
    }

    // ---- who would translate, and a word ------------------------------------------------------------------------------------

    @Test
    fun `availability says who translates and what would make it better`() = runTest {
        val both = rig(numberedDoc(1), ScriptedLlm(cloudReady = true, localReady = true)).translator.availability()
        assertEquals(AiEngineKind.CLOUD, both.engine)
        assertEquals(TranslationHint.NONE, both.hint)
        assertTrue(both.cloudReady && both.localReady)
        val none = rig(numberedDoc(1), ScriptedLlm(cloudReady = false, localReady = false)).translator.availability()
        assertNull(none.engine)
        assertEquals(TranslationHint.INSTALL_LOCAL_MODEL, none.hint)
        val noKey = rig(numberedDoc(1), ScriptedLlm(cloudReady = false, localReady = true), status = AiStatus(cloudKeySet = false)).translator.availability()
        assertEquals(AiEngineKind.LOCAL_MODEL, noKey.engine)
        assertEquals(TranslationHint.ADD_CLOUD_KEY, noKey.hint)
        val noConsent = rig(numberedDoc(1), ScriptedLlm(cloudReady = false, localReady = true), status = AiStatus(cloudKeySet = true, cloudConsent = false)).translator.availability()
        assertEquals(TranslationHint.GIVE_CONSENT, noConsent.hint)
        val nothing = rig(numberedDoc(1), ScriptedLlm(cloudReady = false, localReady = false), status = AiStatus(cloudKeySet = false)).translator.availability()
        assertNull(nothing.engine)
        assertEquals(TranslationHint.INSTALL_LOCAL_MODEL, nothing.hint)
    }

    @Test
    fun `a word is looked up with the cloud first, in one short request, and a bad answer is an error`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { _, _ ->
            LlmReply(
                "TRANSLATION: sensitive\nSENSE: qui réagit facilement à un changement\nOTHER: reasonable — raisonnable, sensé\nOTHER: noticeable — perceptible\nOTHER: third — ignored\n",
                AiEngineKind.CLOUD,
                "claude-opus-5-5",
            )
        }
        val rig = rig(numberedDoc(1), llm)
        val meaning = rig.translator.lookup(LookupRequest(TranslationDirection.FR_TO_EN, "sensible", "Le seuil est sensible à la température.", "Résultats")).getOrThrow()
        assertEquals("sensitive", meaning.translation)
        assertEquals("qui réagit facilement à un changement", meaning.sense)
        assertEquals(listOf("reasonable", "noticeable"), meaning.others.map { it.translation })
        assertEquals("raisonnable, sensé", meaning.others.first().gloss)
        val request = llm.requests.single()
        assertEquals(LlmRoute.CLOUD, request.route)
        assertTrue(!request.cacheSystem)
        assertTrue(request.prompt.contains("<selection id=\"id0\">sensible</selection id=\"id0\">"))

        llm.respond = { _, _ -> LlmReply("Désolé, je ne peux pas.", AiEngineKind.CLOUD, "m") }
        assertEquals(TranslationProblem.QUALITY, (rig.translator.lookup(LookupRequest(TranslationDirection.FR_TO_EN, "x", "y")).exceptionOrNull() as TranslationException).problem)
        llm.respond = { _, _ -> throw LlmException(LlmFailure.UNAUTHORIZED, "401") }
        assertEquals(TranslationProblem.KEY_REFUSED, (rig.translator.lookup(LookupRequest(TranslationDirection.FR_TO_EN, "x", "y")).exceptionOrNull() as TranslationException).problem)
        // The network is down: the answer is "offline", the phone's model is not used behind the person's back.
        val both = ScriptedLlm(cloudReady = true, localReady = true)
        both.respond = { _, _ -> throw LlmException(LlmFailure.NETWORK, "offline") }
        val r2 = rig(numberedDoc(1), both)
        assertEquals(TranslationProblem.OFFLINE, (r2.translator.lookup(LookupRequest(TranslationDirection.FR_TO_EN, "x", "y")).exceptionOrNull() as TranslationException).problem)
        assertTrue(both.localRequests.isEmpty())
    }

    @Test
    fun `a word from French into English is answered in English with the French typography of its sense`() = runTest {
        val llm = ScriptedLlm()
        llm.respond = { _, _ -> LlmReply("**TRANSLATION:** to take up\n**SENSE:** relever un défi : l'affronter\n", AiEngineKind.CLOUD, "m") }
        val rig = rig(numberedDoc(1), llm)
        val meaning = rig.translator.lookup(LookupRequest(TranslationDirection.FR_TO_EN, "relever", "Il faut relever le défi.")).getOrThrow()
        assertEquals("to take up", meaning.translation)
        assertEquals("relever un défi : l’affronter", meaning.sense)
    }
}
