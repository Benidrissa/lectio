package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.LookupRequest
import io.github.benidrissa.lectio.model.TranslatedOrigin
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationFailure
import io.github.benidrissa.lectio.model.TranslationHint
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.UnavailableTranslator
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.FakeTranslator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stand-in that the screens' tests use. It lives in `:core:testing`, which has no tests of its own. */
class FakeTranslatorTest {
    @Test
    fun `the graph has a translator that translates in memory, with a visible mark in front of each sentence`() = runBlocking {
        val graph = FakeGraph()
        val translator: FakeTranslator = graph.translator
        assertNotNull(translator)
        val doc = graph.documents.all.value.first()
        val session = translator.open(doc.id, TranslationDirection.FR_TO_EN)
        session.follow(0, 1)
        val view = session.state.value.view
        val first = view[0]!!
        val source = graph.documents.content(doc.id).blocks[0]
        assertTrue(first.text.startsWith("[T] "))
        assertEquals(source.sentenceStarts.size, first.sentenceStarts.size)
        assertEquals(source.sentenceStarts.indices.toList(), first.sentenceMap)
        assertEquals(first.sentenceStarts.size, first.text.split("[T] ").size - 1)
        assertNotNull(view[1])
        assertNull(view[2])
        assertEquals(listOf("open ${doc.id} FR_TO_EN", "follow ${doc.id} 0 1"), translator.calls)
    }

    @Test
    fun `blocks that are not prose are kept, and the function that translates can be changed`() = runBlocking {
        val graph = FakeGraph()
        val doc = graph.documents.all.value.first()
        val content = graph.documents.content(doc.id)
        graph.translator.translate = { it.uppercase() }
        val session = graph.translator.open(doc.id, TranslationDirection.FR_TO_EN)
        session.translateBlock(0)
        assertTrue(session.state.value.view[0]!!.text.all { !it.isLowerCase() })
        val kept = content.blocks.indexOfFirst { it.text.isBlank() || it.kind.name in setOf("CODE", "FORMULA", "REFERENCE") }
        if (kept >= 0) {
            session.translateBlock(kept)
            assertEquals(TranslatedOrigin.KEPT, session.state.value.view[kept]!!.origin)
        }
    }

    @Test
    fun `availability, phase, problem and spending are set from the test, and every call is recorded`() = runBlocking {
        val graph = FakeGraph()
        val translator = graph.translator
        translator.availability = translator.availability.copy(engine = null, cloudReady = false, localReady = false, hint = TranslationHint.ADD_CLOUD_KEY)
        assertEquals(TranslationHint.ADD_CLOUD_KEY, translator.availability().hint)
        val doc = graph.documents.all.value.first()
        val session = translator.open(doc.id, TranslationDirection.EN_TO_FR)
        session.set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.SPENDING_PAUSE, spentUsd = 2.1, pauseAtUsd = 2.0, pendingBlocks = 4, engine = AiEngineKind.CLOUD)
        with(session.state.value) {
            assertEquals(TranslationPhase.STOPPED, phase)
            assertEquals(TranslationProblem.SPENDING_PAUSE, problem)
            assertEquals(2.1, spentUsd, 0.0)
            assertEquals(2.0, pauseAtUsd, 0.0)
            assertEquals(4, pendingBlocks)
        }
        session.resume()
        assertNull(session.state.value.problem)
        assertEquals(TranslationPhase.IDLE, session.state.value.phase)
        session.set(problem = TranslationProblem.OFFLINE, phase = TranslationPhase.WAITING)
        session.continueOnPhone()
        assertEquals(AiEngineKind.LOCAL_MODEL, session.state.value.engine)
        assertNull(session.state.value.problem)
        session.fail(3, TranslationFailure.REFUSED)
        assertEquals(TranslationFailure.REFUSED, session.state.value.view.failure(3))
        session.rest()
        session.pause()
        session.retranslate(2)
        session.close()
        assertTrue(session.closed)
        assertEquals(
            listOf("open ${doc.id} EN_TO_FR", "resume ${doc.id}", "continueOnPhone ${doc.id}", "rest ${doc.id}", "pause ${doc.id}", "retranslate ${doc.id} 2", "close ${doc.id}"),
            translator.calls,
        )
        assertSame(translator.sessions.single(), session)
    }

    @Test
    fun `a session can be kept waiting`() = runBlocking {
        val graph = FakeGraph()
        graph.translator.translateOnFollow = false
        val session = graph.translator.open(graph.documents.all.value.first().id, TranslationDirection.FR_TO_EN)
        session.follow(0, 3)
        assertNull(session.state.value.view[0])
    }

    @Test
    fun `what is remembered about a document is kept in memory, and a lookup and the storage answer`() = runBlocking {
        val translator = FakeGraph().translator
        assertEquals(TranslationDisplay.ORIGINAL, translator.document("a").first().display)
        translator.setDisplay("a", TranslationDisplay.BOTH)
        translator.setSourceLanguage("a", "en")
        translator.setSpent("a", 1.5)
        assertEquals(TranslationDisplay.BOTH, translator.document("a").first().display)
        assertEquals("en", translator.document("a").first().sourceLanguage)
        assertEquals(1.5, translator.document("a").first().spentUsd, 0.0)
        assertEquals(TranslationDisplay.ORIGINAL, translator.document("b").first().display)
        val meaning = translator.lookup(LookupRequest(TranslationDirection.FR_TO_EN, "sensible", "Il est sensible.")).getOrThrow()
        assertEquals("[T] sensible", meaning.translation)
        translator.stored = 4_096
        assertEquals(4_096L, translator.storedBytes())
        translator.clear(null)
        assertEquals(0L, translator.storedBytes())
        assertFalse(translator.calls.isEmpty())
        assertTrue("lookup sensible" in translator.calls && "clear null" in translator.calls && "setDisplay a BOTH" in translator.calls)
        // Without the graph's documents, nothing can be translated, and nothing crashes.
        val bare = FakeTranslator()
        val session = bare.open("x", TranslationDirection.FR_TO_EN)
        session.follow(0, 3)
        assertNull(session.state.value.view[0])
        assertEquals(TranslationHint.NONE, bare.availability().hint)
        assertTrue(UnavailableTranslator.availability().engine == null)
    }
}
