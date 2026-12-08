package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.DocumentTranslation
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.TranslationSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What is remembered about a document, where its translations are kept, and what happens when the language is wrong. */
@OptIn(ExperimentalCoroutinesApi::class)
class StateTest {
    @Test
    fun `how a document is shown, its corrected language and what it cost are remembered, and a screen sees each change`() = runTest {
        val dir = tempDir("state")
        val rig = rig(numberedDoc(3), dir = dir)
        assertEquals(DocumentTranslation(), rig.translator.document("doc").first())

        val seen = ArrayList<DocumentTranslation>()
        val watcher = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        watcher.launch { rig.translator.document("doc").toList(seen) }
        runCurrent()
        rig.translator.setDisplay("doc", TranslationDisplay.BOTH)
        rig.translator.setSourceLanguage("doc", "en")
        runCurrent()
        assertEquals(listOf(DocumentTranslation(), DocumentTranslation(TranslationDisplay.BOTH), DocumentTranslation(TranslationDisplay.BOTH, "en")), seen)
        watcher.coroutineContext[kotlinx.coroutines.Job]?.cancel()

        // Written beside the translations, whole.
        assertTrue(File(dir, "doc/state.json").isFile)
        assertTrue(dir.walkTopDown().none { it.name.endsWith(".tmp") })
        // Another translator reading the same directory (the app restarted) finds the same.
        val again = rig(numberedDoc(3), dir = dir)
        assertEquals(DocumentTranslation(TranslationDisplay.BOTH, "en"), again.translator.document("doc").first())
        // null goes back to the language found at import; anything but "fr" or "en" is not a language of this app.
        again.translator.setSourceLanguage("doc", "de")
        assertEquals("en", again.translator.document("doc").first().sourceLanguage)
        again.translator.setSourceLanguage("doc", null)
        assertNull(again.translator.document("doc").first().sourceLanguage)
        assertEquals(TranslationDisplay.BOTH, again.translator.document("doc").first().display)
    }

    @Test
    fun `nothing is remembered for a document that does not exist`() = runTest {
        val dir = tempDir("state2")
        val rig = rig(numberedDoc(3), dir = dir)
        rig.translator.setDisplay("nobody", TranslationDisplay.TRANSLATION)
        rig.translator.setSourceLanguage("nobody", "fr")
        assertFalse(File(dir, "nobody").exists())
        assertEquals(DocumentTranslation(), rig.translator.document("nobody").first())
    }

    @Test
    fun `the translations are kept in the directory the app gives, and nothing is left behind when the document is gone`() = runTest {
        val dir = tempDir("where")
        File(dir, "doc").mkdirs()
        val llm = ScriptedLlm()
        val documents = FakeDocuments(numberedDoc(3))
        var n = 0
        val translator =
            LectioTranslator(documents, llm, { null }, FakeSettings(), { File(File(dir, it), "translations") }, CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()), { 0L }, fastTuning, { "id${n++}" }, StandardTestDispatcher(testScheduler))
        val session = translator.open("doc", TranslationDirection.FR_TO_EN)
        session.follow(0, 0)
        advanceUntilIdle()
        assertTrue(File(dir, "doc/translations/fr_to_en/cloud/0.json").isFile)
        assertTrue(File(dir, "doc/translations/state.json").isFile)
        session.close()
        // The document is deleted by the library (its whole directory goes) while another screen is still working on it.
        File(dir, "doc").deleteRecursively()
        val late = translator.open("doc", TranslationDirection.FR_TO_EN)
        late.translateBlock(2)
        advanceUntilIdle()
        assertFalse("nothing is written for a document that is gone", File(dir, "doc").exists())
        late.close()
    }

    @Test
    fun `the stored translations are counted and cleared, one document or all of them, and what a document cost stays`() = runTest {
        val dir = tempDir("clear")
        val first = numberedDoc(5)
        val documents = FakeDocuments(mapOf("a" to info("a", content = first), "b" to info("b", content = first)), mapOf("a" to first, "b" to first))
        val llm = ScriptedLlm()
        val rig = rig(first, llm, dir = dir, documents = documents)
        assertEquals(0L, rig.translator.storedBytes())
        for (id in listOf("a", "b")) {
            val session = rig.open(id = id)
            session.follow(0, 0)
            advanceUntilIdle()
            session.close()
        }
        val both = rig.translator.storedBytes()
        assertTrue(both > 0)
        val spentA = rig.translator.document("a").first().spentUsd
        assertTrue(spentA > 0)

        rig.translator.setDisplay("a", TranslationDisplay.TRANSLATION)
        rig.translator.clear("a")
        assertTrue(File(dir, "b/fr_to_en").isDirectory)
        assertFalse(File(dir, "a/fr_to_en").exists())
        assertTrue(rig.translator.storedBytes() < both)
        assertEquals("what a document cost, and how it is read, do not become untrue", DocumentTranslation(TranslationDisplay.TRANSLATION, null, spentA), rig.translator.document("a").first())
        // Cleared translations are paid for again, as they should be, when the person asks for them again.
        val before = llm.requests.size
        val again = rig.open(id = "a")
        again.follow(0, 0)
        advanceUntilIdle()
        assertTrue(llm.requests.size > before)
        again.close()

        rig.translator.clear(null)
        assertFalse(File(dir, "b/fr_to_en").exists())
        assertEquals(true, rig.translator.storedBytes() < 1_000)
    }

    @Test
    fun `stored translations past their bound are removed, oldest document first, once when the translator is first used`() = runTest {
        val dir = tempDir("bound")
        val first = numberedDoc(5)
        val documents = FakeDocuments(mapOf("a" to info("a", content = first), "b" to info("b", content = first)), mapOf("a" to first, "b" to first))
        val rig = rig(first, dir = dir, documents = documents)
        for (id in listOf("a", "b")) {
            val session = rig.open(id = id)
            session.follow(0, 0)
            advanceUntilIdle()
            session.close()
            File(dir, "$id/fr_to_en/cloud/0.json").setLastModified(if (id == "a") 1_000L else 2_000L)
        }
        val small = rig(first, dir = dir, documents = documents, tuning = fastTuning.copy(maxStoreBytes = File(dir, "b/fr_to_en/cloud/0.json").length() + 600))
        small.open(id = "b").close()
        advanceUntilIdle()
        assertFalse(File(dir, "a/fr_to_en").exists())
        assertTrue(File(dir, "b/fr_to_en").isDirectory)
    }

    // ---- the language of the document is wrong -------------------------------------------------------------------------------

    @Test
    fun `when most of what is on screen is already in the target language nothing is sent, until the person says to carry on`() = runTest {
        val llm = ScriptedLlm()
        val rig = rig(numberedDoc(5, sentences = 3, french = false), llm) // an English document, opened as French to be translated into English
        val session = rig.open()
        session.follow(0, 4)
        advanceUntilIdle()
        assertEquals(0, llm.requests.size)
        assertEquals(TranslationPhase.STOPPED, session.state.value.phase)
        assertEquals(TranslationProblem.SAME_LANGUAGE, session.state.value.problem)
        assertNull(session.state.value.view[0])

        // Carry on anyway: the blocks that are in English stay as they are, kept, and still nothing is sent for them.
        session.resume()
        advanceUntilIdle()
        assertNull(session.state.value.problem)
        assertEquals(TranslationPhase.IDLE, session.state.value.phase)
        assertEquals(0, llm.requests.size)
        assertEquals(io.github.benidrissa.lectio.model.TranslatedOrigin.KEPT, session.state.value.view[0]!!.origin)
        session.close()
    }

    @Test
    fun `a window that is mostly in the language to translate is translated, the rest is kept`() = runTest {
        val llm = ScriptedLlm()
        val content = frDoc(para(Corpus.paragraph(1, 3)), para(Corpus.paragraph(4, 3)), para(Corpus.paragraph(7, 3)), para(Corpus.paragraph(10, 1, french = false)))
        val rig = rig(content, llm)
        val session = rig.open()
        session.follow(0, 3)
        advanceUntilIdle()
        assertNull(session.state.value.problem)
        assertEquals(1, llm.requests.size)
        assertEquals(io.github.benidrissa.lectio.model.TranslatedOrigin.KEPT, session.state.value.view[3]!!.origin)
        session.close()
    }

    @Test
    fun `a window with too little text to tell does not stop the work, and the next window is judged`() = runTest {
        val llm = ScriptedLlm()
        val content = frDoc(heading("Résumé", 1), para("Quelques mots."), para(Corpus.paragraph(1, 3, french = false)), para(Corpus.paragraph(4, 3, french = false)))
        val rig = rig(content, llm)
        val session = rig.open()
        session.follow(0, 1) // a heading and a few words: nothing to judge by
        advanceUntilIdle()
        assertNull(session.state.value.problem)
        assertEquals(1, llm.requests.size)
        session.follow(2, 3) // 96 words of English
        advanceUntilIdle()
        assertEquals(TranslationProblem.SAME_LANGUAGE, session.state.value.problem)
        assertEquals(1, llm.requests.size)
        session.close()
    }

    @Test
    fun `one passage asked for by itself is not judged by the language of the document`() = runTest {
        val llm = ScriptedLlm()
        val rig = rig(numberedDoc(5, sentences = 3, french = false), llm)
        val session = rig.open()
        session.translateBlock(1)
        advanceUntilIdle()
        assertNull(session.state.value.problem)
        assertEquals(0, llm.requests.size) // it is English already: nothing to translate, and nothing to pay
        session.close()
    }

    @Test
    fun `the direction follows the language of the document unless the person corrected it`() {
        assertEquals(TranslationDirection.FR_TO_EN, io.github.benidrissa.lectio.model.translationDirection("fr"))
        assertEquals(TranslationDirection.EN_TO_FR, io.github.benidrissa.lectio.model.translationDirection("fr", "en"))
        assertNull(io.github.benidrissa.lectio.model.translationDirection("de"))
        assertNotNull(io.github.benidrissa.lectio.model.translationDirection("de", "fr"))
    }
}
