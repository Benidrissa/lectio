package io.github.benidrissa.lectio.feature.tutor

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class TutorScreenTest {
    @get:Rule val compose = createComposeRule()

    private val graph = FakeGraph()
    private var settingsOpened = 0
    private var wentBack = 0

    private fun launch(first: Int = 1, last: Int = 2, question: String? = null, given: String? = null) {
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme {
                    TutorScreen(ArticleId, first, last, onOpenAiSettings = { settingsOpened++ }, onBack = { wentBack++ }, question = question, given = given)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `opened on a missed question, it shows the question and the answer, and one button starts the talk on them`() {
        graph.ai.set(CloudReady)
        graph.ai.reply = "Que dit le passage du survol et des détails ?"
        launch(first = 2, last = 2, question = "Qu'améliore le survol ?", given = "La mémoire des détails")
        compose.onNodeWithTag(TutorOpeningTag).assertExists()
        compose.onNodeWithText("Qu'améliore le survol ?").assertExists()
        compose.onNodeWithText(fr("Votre réponse : La mémoire des détails")).assertExists()
        // The talk is about that question: the two general ways to start are not offered beside it.
        compose.onNodeWithTag(TutorStartHelpTag).assertDoesNotExist()
        compose.onNodeWithTag(TutorStartCheckTag).assertDoesNotExist()

        compose.onNodeWithTag(TutorStartOpeningTag).performClick()
        compose.waitForIdle()
        // What leaves is what the person sees as their own first message: the question and their answer, nothing else.
        compose.onNodeWithTag(tutorMessageTag(0)).assertExists()
        compose.onNodeWithText("Je n'ai pas su répondre à cette question : « Qu'améliore le survol ? » J'avais répondu : « La mémoire des détails ». Je voudrais y revenir avec vous.")
            .assertExists()
        compose.onNodeWithText("Que dit le passage du survol et des détails ?").assertExists()
        compose.onNodeWithTag(TutorOpeningTag).assertDoesNotExist()
    }

    @Test
    fun `a question answered by I do not know says so`() {
        graph.ai.set(CloudReady)
        launch(first = 2, last = 2, question = "Qu'améliore le survol ?")
        compose.onNodeWithText("Vous ne saviez pas.").assertExists()
        compose.onNodeWithTag(TutorStartOpeningTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Je n'ai pas su répondre à cette question : « Qu'améliore le survol ? » Je ne savais pas. Je voudrais y revenir avec vous.")
            .assertExists()
    }

    @Test
    fun `it opens on two ways to start and a field, and says what is sent to the cloud`() {
        graph.ai.set(CloudReady)
        launch()
        compose.onNodeWithTag(TutorStartHelpTag).assertExists()
        compose.onNodeWithTag(TutorStartCheckTag).assertExists()
        compose.onNodeWithTag(TutorFieldTag).assertIsEnabled()
        compose.onNodeWithTag(TutorSendTag).assertIsNotEnabled()
        compose.onNodeWithText("IA en ligne (Claude)", substring = true).assertExists()
        compose.onNodeWithTag(TutorRestartTag).assertDoesNotExist()
    }

    @Test
    fun `a way to start sends its sentence and the tutor's question appears`() {
        graph.ai.set(CloudReady)
        graph.ai.reply = "Que dit la première phrase, avec vos mots ?"
        launch()
        compose.onNodeWithTag(TutorStartHelpTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(tutorMessageTag(0)).assertExists()
        compose.onNodeWithText("Je ne comprends pas ce passage.").assertExists()
        compose.onNodeWithText("Que dit la première phrase, avec vos mots ?").assertExists()
        compose.onNodeWithTag(TutorStartHelpTag).assertDoesNotExist()
        compose.onNodeWithTag(TutorCountTag).assertTextContains("Message 1 sur 8")
        compose.onNodeWithTag(TutorRestartTag).assertExists()
    }

    @Test
    fun `what is written is sent with the button, and the field empties`() {
        graph.ai.set(CloudReady)
        graph.ai.reply = "Pourquoi, à votre avis ?"
        launch()
        compose.onNodeWithTag(TutorFieldTag).performTextInput("Le survol donne une vue d'ensemble.")
        compose.onNodeWithTag(TutorSendTag).assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Le survol donne une vue d'ensemble.").assertExists()
        compose.onNodeWithText("Pourquoi, à votre avis ?").assertExists()
        compose.onNodeWithTag(TutorSendTag).assertIsNotEnabled()
    }

    @Test
    fun `the passage is folded, and opens to be read again`() {
        graph.ai.set(CloudReady)
        launch()
        compose.onNodeWithTag(TutorPassageTextTag).assertDoesNotExist()
        compose.onNodeWithTag(TutorPassageTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(TutorPassageTextTag).assertExists()
    }

    @Test
    fun `with a model on the phone and no key the tutor opens, and says who answers and what to expect`() {
        graph.ai.set(AiStatus(localSupported = true, installedModel = graph.ai.catalog.first()))
        launch()
        compose.onNodeWithTag(TutorNeedsAiTag).assertDoesNotExist()
        compose.onNodeWithTag(TutorFieldTag).assertExists()
        compose.onNodeWithTag(TutorLocalNoticeTag).assertExists()
        compose.onNodeWithText(fr("Réponses écrites par le modèle installé sur le téléphone : rien n'est envoyé."), substring = true).assertExists()
    }

    @Test
    fun `without a key or a model it names the two ways to get an AI`() {
        graph.ai.set(AiStatus(localSupported = true))
        launch()
        compose.onNodeWithText("Le tuteur a besoin d'une IA").assertExists()
        compose.onNodeWithText("installer un modèle sur le téléphone", substring = true).assertExists()
    }

    @Test
    fun `without a key it says what the tutor needs and leads to the AI settings`() {
        graph.ai.set(AiStatus(localSupported = true))
        launch()
        compose.onNodeWithTag(TutorNeedsAiTag).assertExists()
        compose.onNodeWithTag(TutorFieldTag).assertDoesNotExist()
        compose.onNodeWithTag(TutorSettingsTag).performClick()
        assertEquals(1, settingsOpened)
    }

    @Test
    fun `starting again brings back the two ways to start`() {
        graph.ai.set(CloudReady)
        launch()
        compose.onNodeWithTag(TutorStartCheckTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(TutorRestartTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(TutorStartHelpTag).assertExists()
        compose.onNodeWithTag(tutorMessageTag(0)).assertDoesNotExist()
    }
}
