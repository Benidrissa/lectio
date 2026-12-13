package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.TranslatedOrigin
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.TranslationSettings
import io.github.benidrissa.lectio.model.AppSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The titles of the table of contents: the ones it shows are translated together, as the outline they are, and nothing else of the
 * document is. A title is the heading of its section, so what the table paid for serves the text, and the other way round.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TitlesTest {
    /** A book of [chapters] chapters: a heading "Chapitre k" and one paragraph of [sentences] sentences each. Heading k is block 2(k-1). */
    private fun book(chapters: Int, sentences: Int = 3): DocumentContent {
        val blocks = ArrayList<RawBlock>()
        for (k in 1..chapters) {
            blocks.add(heading("Chapitre $k", level = 1))
            blocks.add(para(Corpus.paragraph(k * 10, sentences)))
        }
        return frDoc(*blocks.toTypedArray())
    }

    private fun headingOf(chapter: Int) = 2 * (chapter - 1)

    /** A model that knows the corpus, sentence by sentence, and the word "Chapitre". */
    private fun llm() =
        ScriptedLlm().also {
            it.respond = { request, _ ->
                ScriptedLlm.honest(request) { s -> if (s.startsWith("Chapitre ")) s.replace("Chapitre", "Chapter") else s.split(Regex("(?<=\\.)\\s+")).joinToString(" ") { one -> Corpus.translate(one) } }
            }
        }

    private fun headingsAskedFor(prompt: String) = ScriptedLlm.segments(prompt).map { it.third }

    @Test
    fun `the titles the table shows are translated together in one request, and nothing else of the document`() = runTest {
        val content = book(12)
        val llm = llm()
        val rig = rig(content, llm)
        val session = rig.open()
        session.followTitles((1..8).map { headingOf(it) })
        advanceUntilIdle()

        assertEquals("one request for what the table shows", 1, llm.requests.size)
        val prompt = llm.requests.single().prompt
        assertEquals((1..8).map { "Chapitre $it" }, headingsAskedFor(prompt))
        // Each title is said to be a heading, and the excerpt to be the table of contents; the text of the chapters is not sent, not
        // even as context.
        assertEquals(8, Regex("""⟦block \d+: heading, level 1⟧""").findAll(prompt).count())
        assertTrue(prompt.contains("Section: ${Planner.TABLE_OF_CONTENTS}"))
        assertFalse(prompt.contains("Le résultat de la mesure"))
        assertFalse(prompt.contains("<following_text"))
        assertFalse(prompt.contains("<preceding_text"))

        val view = session.state.value.view
        for (k in 1..8) {
            val title = view[headingOf(k)]
            assertNotNull(title)
            assertEquals("Chapter $k", title!!.text)
            assertEquals(TranslatedOrigin.MODEL, title.origin)
        }
        // Nothing else: no paragraph, no title the table does not show.
        assertNull(view[1])
        assertNull(view[headingOf(9)])
        assertEquals(TranslationPhase.IDLE, session.state.value.phase)
        assertEquals(0, session.state.value.pendingBlocks)
        session.close()
    }

    @Test
    fun `nothing is sent while the table is moving, and the titles scrolled past are never translated`() = runTest {
        val llm = llm()
        val rig = rig(book(30), llm)
        val session = rig.open()
        session.followTitles((1..5).map { headingOf(it) })
        advanceTimeBy(200)
        session.followTitles((8..12).map { headingOf(it) })
        advanceTimeBy(200)
        session.followTitles((20..24).map { headingOf(it) })
        advanceTimeBy(499)
        assertEquals("a reader who scrolls the table pays nothing", 0, llm.requests.size)
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        assertEquals((20..24).map { "Chapitre $it" }, headingsAskedFor(llm.requests.single().prompt))
        assertNull(session.state.value.view[headingOf(1)])
        assertNull(session.state.value.view[headingOf(8)])
        // The same titles again change nothing.
        session.followTitles((20..24).map { headingOf(it) })
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        session.close()
    }

    @Test
    fun `a title the person has scrolled past is dropped at once, not when the list has settled again`() = runTest {
        // The model on the phone takes the titles one at a time: the second must not leave once the table has moved on.
        val llm = llm().also {
            it.cloudReady = false
            it.localReady = true
        }
        val honest = llm.respond
        llm.respond = { request, n ->
            delay(300)
            honest(request, n)
        }
        val rig = rig(book(30), llm)
        val session = rig.open()
        session.followTitles((1..5).map { headingOf(it) })
        // Settled at 500: the first title is with the model until 800. The table moves at 700, and settles again at 1,200.
        advanceTimeBy(700)
        session.followTitles((20..24).map { headingOf(it) })
        advanceUntilIdle()
        val asked = llm.requests.map { it.prompt.substringAfter(">\n").substringBeforeLast("\n</text") }
        assertEquals(listOf("Chapitre 1") + (20..24).map { "Chapitre $it" }, asked)
        session.close()
    }

    @Test
    fun `a table that is closed, or covered, before the list has settled costs nothing`() = runTest {
        val llm = llm()
        val rig = rig(book(10), llm)
        val session = rig.open()
        session.followTitles((1..5).map { headingOf(it) })
        advanceTimeBy(300)
        session.followTitles(emptyList())
        advanceUntilIdle()
        assertEquals(0, llm.requests.size)

        session.followTitles((1..5).map { headingOf(it) })
        advanceTimeBy(300)
        session.rest()
        advanceUntilIdle()
        assertEquals("the rest drops the titles with the text", 0, llm.requests.size)
        assertEquals(0, session.state.value.pendingBlocks)

        // After a rest, the same titles are taken as new.
        session.followTitles((1..5).map { headingOf(it) })
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        session.close()
    }

    @Test
    fun `a title paid for in the table is not paid for again in the text, nor the other way round`() = runTest {
        val content = book(6)
        val llm = llm()
        val rig = rig(content, llm, settings = FakeSettings(AppSettings(translation = TranslationSettings(readAhead = false))))
        val session = rig.open()
        session.followTitles(listOf(headingOf(1), headingOf(2)))
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)

        // The reader shows chapter 1: its heading is known, only the paragraph is asked for.
        session.follow(headingOf(1), headingOf(1) + 1)
        advanceUntilIdle()
        assertEquals(2, llm.requests.size)
        assertEquals(listOf(Corpus.paragraph(10, 3)), listOf(headingsAskedFor(llm.requests[1].prompt).joinToString(" ")))

        // The other way round: chapter 5 is read first, then the table shows it with chapter 6.
        session.follow(headingOf(5), headingOf(5) + 1)
        advanceUntilIdle()
        assertEquals(3, llm.requests.size)
        session.followTitles(listOf(headingOf(5), headingOf(6)))
        advanceUntilIdle()
        assertEquals(4, llm.requests.size)
        assertEquals(listOf("Chapitre 6"), headingsAskedFor(llm.requests[3].prompt))

        // And a new session finds them all in what is stored.
        val again = rig.open()
        again.followTitles(listOf(headingOf(1), headingOf(2), headingOf(5), headingOf(6)))
        advanceUntilIdle()
        assertEquals(4, llm.requests.size)
        assertEquals("Chapter 6", again.state.value.view[headingOf(6)]!!.text)
        session.close()
        again.close()
    }

    @Test
    fun `the table is no way to ask for the text - blocks that are not headings are ignored, and forty titles are the most at a time`() = runTest {
        // Paragraphs of one sentence: short enough to be taken for titles by their length alone.
        val content = book(60, sentences = 1)
        val llm = llm()
        val rig = rig(content, llm)
        val session = rig.open()
        // Paragraphs passed off as titles.
        session.followTitles(content.blocks.filter { it.kind == BlockKind.PARAGRAPH }.map { it.index })
        advanceUntilIdle()
        assertEquals(0, llm.requests.size)
        assertEquals(0, session.state.value.pendingBlocks)

        // A table that says it shows every title of the book.
        session.followTitles((1..60).map { headingOf(it) })
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        assertEquals((1..40).map { "Chapitre $it" }, headingsAskedFor(llm.requests.single().prompt))
        assertNull(session.state.value.view[headingOf(41)])
        session.close()
    }

    @Test
    fun `a paragraph that the import took for a heading is not translated through the table`() = runTest {
        // 48 words under a heading's name: the table would turn into pages of text.
        val content = frDoc(heading("Chapitre 1", level = 1), para(Corpus.paragraph(10, 3)), heading(Corpus.paragraph(20, 3), level = 1), para(Corpus.paragraph(30, 3)))
        assertEquals("the sample must keep the long block as a heading", BlockKind.HEADING, content.blocks[2].kind)
        val llm = llm()
        val rig = rig(content, llm)
        val session = rig.open()
        session.followTitles(listOf(0, 2))
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        assertEquals(listOf("Chapitre 1"), headingsAskedFor(llm.requests.single().prompt))
        assertNull(session.state.value.view[2])
        assertEquals(0, session.state.value.pendingBlocks)
        // It is translated where it is read, as text: with what surrounds it, not as a line of the table.
        session.follow(2, 2)
        advanceUntilIdle()
        assertNotNull(session.state.value.view[2])
        assertFalse(llm.requests.drop(1).any { it.prompt.contains(Planner.TABLE_OF_CONTENTS) })
        session.close()
    }

    @Test
    fun `the next titles are translated with the ones before them in the outline as context`() = runTest {
        val llm = llm()
        val rig = rig(book(12), llm)
        val session = rig.open()
        session.followTitles((1..4).map { headingOf(it) })
        advanceUntilIdle()
        session.followTitles((5..8).map { headingOf(it) })
        advanceUntilIdle()
        assertEquals(2, llm.requests.size)
        val prompt = llm.requests[1].prompt
        assertEquals((5..8).map { "Chapitre $it" }, headingsAskedFor(prompt))
        val before = prompt.substringAfter("<preceding_text").substringBefore("</preceding_text")
        // The two titles before the first one asked for, each with its translation; never a paragraph.
        assertTrue(before.contains("Chapitre 3\n=> Chapter 3\n"))
        assertTrue(before.contains("Chapitre 4\n=> Chapter 4\n"))
        assertFalse(before.contains("Chapitre 2"))
        assertFalse(before.contains("Le résultat de la mesure"))
        session.close()
    }

    @Test
    fun `the model on the phone translates the titles one at a time, in the order of the table`() = runTest {
        val llm = llm().also {
            it.cloudReady = false
            it.localReady = true
        }
        val rig = rig(book(6), llm)
        val session = rig.open()
        session.followTitles(listOf(headingOf(3), headingOf(4), headingOf(5)))
        advanceUntilIdle()
        assertEquals(3, llm.requests.size)
        assertTrue(llm.requests.all { it.route == LlmRoute.LOCAL })
        assertEquals(listOf("Chapitre 3", "Chapitre 4", "Chapitre 5"), llm.requests.map { it.prompt.substringAfter(">\n").substringBeforeLast("\n</text") })
        assertTrue(llm.requests.all { it.prompt.startsWith("Translate this heading.") })
        assertEquals(1, llm.maxInFlight)
        assertEquals("Chapter 4", session.state.value.view[headingOf(4)]!!.text)
        assertEquals(AiEngineKind.LOCAL_MODEL, session.state.value.view[headingOf(4)]!!.engine)
        session.close()
    }

    @Test
    fun `the titles wait at a spending pause like the text does`() = runTest {
        val llm = llm()
        val rig = rig(book(6), llm, settings = FakeSettings(AppSettings(translation = TranslationSettings(spendingStepUsd = 1))))
        llm.respond = { request, _ -> ScriptedLlm.honest(request) { s -> s.replace("Chapitre", "Chapter") }.copy(usage = ScriptedLlm.costing(1.5)) }
        val session = rig.open()
        session.followTitles(listOf(headingOf(1), headingOf(2)))
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        // The step is passed: the next titles are not sent until the person says so.
        session.followTitles(listOf(headingOf(3), headingOf(4)))
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        assertEquals(TranslationProblem.SPENDING_PAUSE, session.state.value.problem)
        session.resume()
        advanceUntilIdle()
        assertEquals(2, llm.requests.size)
        assertEquals("Chapter 3", session.state.value.view[headingOf(3)]!!.text)
        session.close()
    }
}
