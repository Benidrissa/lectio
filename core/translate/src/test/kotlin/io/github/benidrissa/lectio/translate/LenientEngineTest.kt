package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.TranslationFlag
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A translation that is right costs one request, not four: the checks let through what they cannot judge, flagged. */
@OptIn(ExperimentalCoroutinesApi::class)
class LenientEngineTest {
    @Test
    fun `titles kept in the original cost one request and are flagged, not failed`() = runTest {
        val titles = "Les Mots et les choses, Surveiller et punir, Histoire de la folie à l'âge classique"
        val llm = ScriptedLlm()
        llm.respond = { request, _ -> ScriptedLlm.honest(request) { it } }
        val rig = rig(frDoc(para(titles)), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        val block = session.state.value.view[0]!!
        assertEquals(titles, block.text.replace('’', '\''))
        assertTrue(TranslationFlag.UNVERIFIED in block.flags)
        assertNull(session.state.value.view.failure(0))
        session.close()
    }

    @Test
    fun `two centuries and a number in words are right the first time`() = runTest {
        val source = "Cette pratique s'est répandue du XIXe au XXe siècle, et quarante-deux villes dans le groupe en ont fait la mesure."
        val target = "This practice spread from the 19th to the 20th century, and 42 cities in the group made the measurement."
        val llm = ScriptedLlm()
        llm.respond = { request, _ -> ScriptedLlm.honest(request) { if (it == source) target else it } }
        val rig = rig(frDoc(para(source)), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertEquals(1, llm.requests.size)
        val block = session.state.value.view[0]!!
        assertEquals(target, block.text)
        assertTrue("nothing to flag: the numbers are the same", block.flags.isEmpty())
        assertNotNull(block)
        session.close()
    }

    @Test
    fun `a number changed is still sent back`() = runTest {
        val source = "Cette pratique s'est répandue du XIXe au XXe siècle, et quarante-deux villes dans le groupe en ont fait la mesure."
        val wrong = "This practice spread from the 19th to the 20th century, and 43 cities in the group made the measurement."
        val llm = ScriptedLlm()
        llm.respond = { request, _ -> ScriptedLlm.honest(request) { if (it == source) wrong else it } }
        val rig = rig(frDoc(para(source)), llm)
        val session = rig.open()
        session.follow(0, 0)
        advanceUntilIdle()
        assertTrue("sent again up the ladder: ${llm.requests.size}", llm.requests.size >= 2)
        // At the last step the text is kept and flagged.
        assertTrue(TranslationFlag.UNVERIFIED in session.state.value.view[0]!!.flags)
        session.close()
    }
}
