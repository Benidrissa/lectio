package io.github.benidrissa.lectio.feature.tutor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.tutor.SocraticUnit
import io.github.benidrissa.lectio.tutor.TutorMessage
import io.github.benidrissa.lectio.ui.LectioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The page that starts a chapter, when the chapter can be given with its original pages: what it says and what it lets choose. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class SocraticPagesScreenTest {
    @get:Rule val compose = createComposeRule()

    private val unit = SocraticUnit(key = "41-90", title = "2.1 Partager en parts égales", parent = "Les fractions", firstBlock = 41, lastBlock = 90, wordCount = 3_100)
    private val choices = ArrayList<Boolean>()

    private fun ui(open: OpenChapter) = SocraticUi(phase = SocraticPhase.READY, title = "Mathématiques, sixième", chapters = listOf(ChapterUi(unit)), open = open)

    private fun show(first: OpenChapter): (OpenChapter) -> Unit {
        var open by mutableStateOf(first)
        compose.setContent { LectioTheme { SocraticContent(ui = ui(open), draft = "", actions = SocraticActions(onChoosePages = { choices.add(it) })) } }
        compose.waitForIdle()
        return { next -> open = next }
    }

    private fun scrollTo(tag: String) = compose.onNodeWithTag(TutorMessagesTag).performScrollToNode(hasTestTag(tag))

    @Test
    fun `the choice says which pages, what they weigh, what they bring and what they cost, and is one switch`() {
        val update = show(OpenChapter(unit, pages = PagesOffer(first = 41, last = 55, bytes = 6_400_000, chosen = true)))
        scrollTo(SocraticPagesTag)
        compose.onNodeWithTag(SocraticPagesTag).assertIsOn()
        compose.onNodeWithTag(SocraticPagesTag).assertTextContains("Joindre les pages d'origine")
        compose.onNodeWithTag(SocraticPagesTag).assertTextContains("Pages 41 à 55 du livre (15 pages).", substring = true)
        compose.onNodeWithTag(SocraticPagesTag).assertTextContains("Environ 6,4", substring = true)
        compose.onNodeWithTag(SocraticPagesTag).assertTextContains("à envoyer.", substring = true)
        compose.onNodeWithText("plusieurs fois le prix du texte seul", substring = true).assertExists()
        // With the pages chosen, the page says where they go and how long they stay there.
        scrollTo(SocraticPagesNoticeTag)
        compose.onNodeWithTag(SocraticPagesNoticeTag).assertExists()
        compose.onNodeWithText("Anthropic les efface au bout de 30", substring = true).assertExists()
        // It does not promise more than is kept: a conversation taken up after that sends them again.
        compose.onNodeWithText("elles sont déposées de nouveau.", substring = true).assertExists()

        scrollTo(SocraticPagesTag)
        compose.onNodeWithTag(SocraticPagesTag).performClick()
        assertEquals(listOf(false), choices)
        update(OpenChapter(unit, pages = PagesOffer(41, 55, 6_400_000, chosen = false)))
        compose.waitForIdle()
        compose.onNodeWithTag(SocraticPagesTag).assertIsOff()
        compose.onNodeWithTag(SocraticPagesNoticeTag).assertDoesNotExist()
    }

    @Test
    fun `one page is said as one page, and a weight that is not known is not made up`() {
        show(OpenChapter(unit, pages = PagesOffer(first = 7, last = 7, bytes = 0, chosen = false)))
        scrollTo(SocraticPagesTag)
        compose.onNodeWithTag(SocraticPagesTag).assertTextContains("Page 7 du livre.")
        compose.onNodeWithText("à envoyer.", substring = true).assertDoesNotExist()
    }

    @Test
    fun `a chapter without pages to give shows no choice`() {
        show(OpenChapter(unit))
        compose.onNodeWithTag(SocraticStartTag).assertExists()
        compose.onNodeWithTag(SocraticPagesTag).assertDoesNotExist()
        compose.onNodeWithTag(SocraticPagesNoticeTag).assertDoesNotExist()
    }

    @Test
    fun `while the pages are on their way the screen says so, then that the tutor prepares`() {
        val update = show(OpenChapter(unit, ChapterStatus.STARTED, waiting = true, depositing = true))
        compose.onNodeWithText("Envoi des pages du chapitre…").assertExists()
        update(OpenChapter(unit, ChapterStatus.STARTED, waiting = true))
        compose.waitForIdle()
        compose.onNodeWithText("Envoi des pages du chapitre…").assertDoesNotExist()
        compose.onNodeWithText("Le tuteur lit le chapitre et prépare la séance…").assertExists()
    }

    @Test
    fun `pages that could not be cut, and pages that are gone, are each said for what they are`() {
        val notCut = TutorError(null, needsSettings = false, kept = false, pages = PagesTrouble.NOT_CUT)
        val update = show(OpenChapter(unit, error = notCut, pages = PagesOffer(41, 55, 0, chosen = false)))
        scrollTo(TutorErrorTag)
        compose.onNodeWithTag(TutorErrorTag).assertExists()
        // One sentence says both: nothing left the phone, and the chapter can start without the pages.
        compose.onNodeWithText("Rien n'a été envoyé. Le chapitre peut commencer sur le texte seul.", substring = true).assertExists()

        val talk = listOf(TutorMessage(true, "Que vaut une part ?"))
        update(OpenChapter(unit, ChapterStatus.STARTED, talk, error = TutorError(null, needsSettings = false, kept = true, pages = PagesTrouble.LOST)))
        compose.waitForIdle()
        scrollTo(TutorErrorTag)
        // The message that was not sent is in the field, and the screen says so in the same breath.
        compose.onNodeWithText("ne sont plus chez Anthropic", substring = true).assertExists()
        // It does not say the book is missing when it may only be locked or damaged.
        compose.onNodeWithText("le fichier du livre y est absent, protégé ou abîmé.", substring = true).assertExists()
        compose.onNodeWithText("il sera proposé sur le texte seul. Votre message est resté dans le champ.", substring = true).assertExists()
        compose.onNodeWithText("Le chapitre peut commencer sur le texte seul.", substring = true).assertDoesNotExist()
    }

    @Test
    fun `megabytes are written as the language writes them`() {
        assertNull(megabytes(0))
        assertEquals("0,1", megabytes(20_000))
        assertEquals("0,4", megabytes(430_000))
        assertEquals("6,4", megabytes(6_400_000))
        assertEquals("9,9", megabytes(9_940_000))
        // Never « 10,0 »: from what rounds to ten on, whole megabytes.
        assertEquals("10", megabytes(9_960_000))
        assertEquals("12", megabytes(12_300_000))
    }
}
