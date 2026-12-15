package io.github.benidrissa.lectio.feature.tutor

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.tutor.SocraticUnits
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class SocraticScreenTest {
    @get:Rule val compose = createComposeRule()

    private val graph = FakeGraph()
    private var settingsOpened = 0
    private var wentBack = 0
    private var voicesOpened = 0
    private val passages = ArrayList<Int>()

    /** The sample article is short: as the app cuts it, it is one chapter. */
    private val unit = runBlocking { SocraticUnits.of(graph.documents.content(ArticleId)).single() }

    private fun launch() {
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme {
                    SocraticScreen(
                        ArticleId,
                        onOpenAiSettings = { settingsOpened++ },
                        onOpenPassage = { passages.add(it) },
                        onBack = { wentBack++ },
                        onOpenVoices = { voicesOpened++ },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun kept() = runBlocking { graph.socratic.read(ArticleId) }

    @Test
    fun `the chapters are listed with nothing sent, and a chapter starts only on its button`() {
        graph.ai.set(CloudReady)
        graph.ai.reply = FirstAnswer
        launch()
        compose.onNodeWithText("Maîtriser ce document en dialoguant").assertExists()
        compose.onNodeWithTag(SocraticStatusTag).assertTextContains(fr("Chapitres terminés : 0 sur 1"))
        compose.onNodeWithTag(socraticChapterTag(unit.key)).assertExists()
        assertTrue(graph.ai.requests.isEmpty())

        compose.onNodeWithTag(SocraticProposedTag).performClick()
        compose.waitForIdle()
        // The page of the chapter says what will happen and what leaves the phone; still nothing is sent.
        compose.onNodeWithTag(SocraticStartTag).assertExists()
        compose.onNodeWithTag(TutorFieldTag).assertDoesNotExist()
        assertTrue(graph.ai.requests.isEmpty())

        compose.onNodeWithTag(SocraticStartTag).performClick()
        compose.waitForIdle()
        assertEquals(1, graph.ai.requests.size)
        // The tutor speaks first; its plan and its mark are not shown, and the work is counted in ideas.
        compose.onNodeWithTag(tutorMessageTag(0)).assertExists()
        compose.onNodeWithText("Ce chapitre présente le survol. D'après vous, que gagne-t-on à ne lire qu'une partie des phrases ?").assertExists()
        compose.onNodeWithText("plan", substring = true).assertDoesNotExist()
        compose.onNodeWithTag(SocraticProgressTag).assertTextContains("Idée 1 sur 3")
        compose.onNodeWithTag(SocraticStartTag).assertDoesNotExist()
    }

    @Test
    fun `an answer is sent from the field, and the arrow goes back to the list where the chapter shows in progress`() {
        graph.ai.set(CloudReady)
        graph.ai.reply = FirstAnswer
        launch()
        compose.onNodeWithTag(SocraticProposedTag).performClick()
        compose.onNodeWithTag(SocraticStartTag).performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(TutorSendTag).assertIsNotEnabled()
        graph.ai.reply = "C'est cela. Et que retient-on ?\n[idée 2/3]"
        compose.onNodeWithTag(TutorFieldTag).performTextInput("On gagne du temps")
        compose.onNodeWithTag(TutorSendTag).assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("On gagne du temps").assertExists()
        compose.onNodeWithTag(SocraticProgressTag).assertTextContains("Idée 2 sur 3")
        assertEquals(4, kept().chapters.getValue(unit.key).turns.size)

        // The arrow leaves the chapter, not the tutor.
        compose.onNodeWithContentDescription("Retour").performClick()
        compose.waitForIdle()
        assertEquals(0, wentBack)
        compose.onNodeWithTag(SocraticProposedTag).assertTextContains("Continuer", substring = true)
        compose.onNodeWithContentDescription("En cours · idée 2 sur 3", substring = true).assertExists()
        compose.onNodeWithContentDescription("Retour").performClick()
        assertEquals(1, wentBack)
    }

    @Test
    fun `the person ends a chapter from the menu after confirming, and the book is one touch away`() {
        graph.ai.set(CloudReady)
        graph.ai.reply = FirstAnswer
        launch()
        compose.onNodeWithTag(SocraticProposedTag).performClick()
        // Before starting, the chapter can be read instead.
        compose.onNodeWithTag(TutorMessagesTag).performScrollToNode(hasTestTag(SocraticReadTag))
        compose.onNodeWithTag(SocraticReadTag).performClick()
        assertEquals(listOf(unit.firstBlock), passages)
        compose.onNodeWithTag(TutorMessagesTag).performScrollToNode(hasTestTag(SocraticStartTag))
        compose.onNodeWithTag(SocraticStartTag).performClick()
        compose.waitForIdle()

        graph.ai.reply = "Vous tenez la première idée. Les deux autres restent à voir.\n[chapitre terminé]"
        compose.onNodeWithTag(SocraticMenuTag).performClick()
        compose.onNodeWithTag(SocraticFinishTag).performClick()
        // Nothing is sent before the person confirms.
        assertEquals(1, graph.ai.requests.size)
        compose.onNodeWithText(fr("Terminer ce chapitre ?")).assertExists()
        compose.onNodeWithTag(SocraticConfirmTag).performClick()
        compose.waitForIdle()
        assertEquals(2, graph.ai.requests.size)
        assertTrue(kept().chapters.getValue(unit.key).done)
        compose.onNodeWithTag(TutorMessagesTag).performScrollToNode(hasTestTag(SocraticDoneTag))
        compose.onNodeWithTag(SocraticDoneTag).assertExists()
        // A closed chapter takes no more messages, and has no chapter after it here.
        compose.onNodeWithTag(TutorFieldTag).assertDoesNotExist()
        compose.onNodeWithTag(SocraticNextTag).assertDoesNotExist()
    }

    @Test
    fun `starting again asks first, then offers the chapter anew`() {
        graph.ai.set(CloudReady)
        graph.ai.reply = FirstAnswer
        launch()
        compose.onNodeWithTag(SocraticProposedTag).performClick()
        compose.onNodeWithTag(SocraticStartTag).performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(SocraticMenuTag).performClick()
        compose.onNodeWithTag(SocraticRestartTag).performClick()
        compose.onNodeWithText(fr("Recommencer ce chapitre ?")).assertExists()
        compose.onNodeWithText("Annuler").performClick()
        compose.waitForIdle()
        assertEquals(2, kept().chapters.getValue(unit.key).turns.size)

        compose.onNodeWithTag(SocraticMenuTag).performClick()
        compose.onNodeWithTag(SocraticRestartTag).performClick()
        compose.onNodeWithTag(SocraticConfirmTag).performClick()
        compose.waitForIdle()
        assertTrue(kept().chapters.getValue(unit.key).turns.isEmpty())
        compose.onNodeWithTag(SocraticStartTag).assertExists()
        compose.onNodeWithTag(tutorMessageTag(0)).assertDoesNotExist()
    }

    @Test
    fun `a message of the tutor can be listened to, and without a chosen voice the screen leads to the voices`() {
        graph.ai.set(CloudReady)
        graph.ai.reply = FirstAnswer
        launch()
        compose.onNodeWithTag(SocraticProposedTag).performClick()
        compose.onNodeWithTag(SocraticStartTag).performClick()
        compose.waitForIdle()
        // The microphone sits beside the field, and each message of the tutor has its « Écouter ».
        compose.onNodeWithTag(SocraticMicTag).assertExists()
        compose.onNodeWithTag(socraticListenTag(0)).assertTextContains("Écouter").performClick()
        compose.waitForIdle()
        // No voice was chosen on this phone: nothing is read, and the way to choose one is offered.
        compose.onNodeWithTag(SocraticSpeechNoticeTag).assertExists()
        compose.onNodeWithTag(SocraticVoicesTag).performClick()
        assertEquals(1, voicesOpened)

        // With a voice chosen, the button reads, then offers to stop.
        runBlocking { graph.voices.select("system:fr-fr-x-vlf-local") }
        compose.onNodeWithTag(socraticListenTag(0)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(socraticListenTag(0)).assertTextContains("Arrêter la lecture")
        assertEquals("Tuteur socratique", graph.audio.request?.title)
        compose.onNodeWithTag(socraticListenTag(0)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(socraticListenTag(0)).assertTextContains("Écouter")
    }

    @Test
    fun `reading the answers aloud is turned on from the menu and kept`() {
        graph.ai.set(CloudReady)
        graph.ai.reply = FirstAnswer
        launch()
        compose.onNodeWithTag(SocraticProposedTag).performClick()
        compose.onNodeWithTag(SocraticStartTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SocraticMenuTag).performClick()
        compose.onNodeWithTag(SocraticReadAloudTag).performClick()
        compose.waitForIdle()
        assertTrue(runBlocking { graph.settings.current() }.socraticReadAloud)
        compose.onNodeWithTag(SocraticMenuTag).performClick()
        compose.onNodeWithContentDescription("Lire les réponses à voix haute, activé").assertExists()
    }

    @Test
    fun `without a key it says that it needs the online model and leads to the settings`() {
        graph.ai.set(AiStatus(localSupported = true))
        launch()
        compose.onNodeWithTag(SocraticNeedsCloudTag).assertExists()
        compose.onNodeWithText("Ce tuteur a besoin de l'IA en ligne").assertExists()
        compose.onNodeWithTag(SocraticListTag).assertDoesNotExist()
        compose.onNodeWithTag(TutorSettingsTag).performClick()
        assertEquals(1, settingsOpened)
    }

    @Test
    fun `under phone only it says why it cannot run, even with a key`() {
        graph.ai.set(CloudReady.copy(preference = AiPreference.LOCAL_ONLY))
        launch()
        compose.onNodeWithText("Vous avez choisi", substring = true).assertExists()
        compose.onNodeWithTag(SocraticListTag).assertDoesNotExist()
        assertTrue(graph.ai.requests.isEmpty())
    }

    @Test
    fun `a failure shows its reason and leaves the chapter to start again`() {
        graph.ai.set(CloudReady)
        graph.ai.failure = io.github.benidrissa.lectio.model.LlmException(io.github.benidrissa.lectio.model.LlmFailure.UNAUTHORIZED, "La clé d'API est refusée.")
        launch()
        compose.onNodeWithTag(SocraticProposedTag).performClick()
        compose.onNodeWithTag(SocraticStartTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(TutorMessagesTag).performScrollToNode(hasTestTag(TutorErrorTag))
        compose.onNodeWithTag(TutorErrorTag).assertExists()
        compose.onNodeWithTag(TutorMessagesTag).performScrollToNode(hasTestTag(SocraticStartTag))
        compose.onNodeWithTag(SocraticStartTag).assertExists()
    }
}
