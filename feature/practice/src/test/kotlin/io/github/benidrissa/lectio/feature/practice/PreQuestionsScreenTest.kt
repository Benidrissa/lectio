package io.github.benidrissa.lectio.feature.practice

import android.Manifest
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class PreQuestionsScreenTest {
    @get:Rule val compose = createComposeRule()

    private var done = 0
    private var sources = 0
    private var back = 0

    private val questions = Samples.questions()

    private fun show(graph: LectioGraph, sessionId: Long? = null, registry: ActivityResultRegistryOwner? = null) {
        compose.setContent {
            val providers = listOfNotNull(LocalGraph provides graph, registry?.let { LocalActivityResultRegistryOwner provides it })
            CompositionLocalProvider(*providers.toTypedArray()) {
                LectioTheme(ThemeMode.LIGHT) {
                    PreQuestionsScreen(
                        documentId = ArticleId,
                        sessionId = sessionId,
                        onDone = { done++ },
                        onOpenSources = { sources++ },
                        onBack = { back++ },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun grantMicrophone() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    private fun denyMicrophone() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO)
    }

    @Test
    fun `questions are generated and shown one by one`() {
        val graph = FakeGraph()
        show(graph)

        compose.onNodeWithText("Question 1 sur 3").assertIsDisplayed()
        compose.onNodeWithText(questions[0].text).assertIsDisplayed()
        assertEquals(3, graph.questions.all.value.size)

        compose.onNodeWithTag(SkipTag).performScrollTo().performClick()
        compose.waitForIdle()

        // In reading order: the summary, then the method (the question to complete), then the results.
        compose.onNodeWithText("Question 2 sur 3").assertIsDisplayed()
        compose.onNodeWithText(questions[2].text).assertIsDisplayed()
    }

    @Test
    fun `who writes the questions and how many were kept and thrown away is said`() {
        val graph = FakeGraph()
        graph.questions.currentEngine = AiEngineKind.LOCAL_MODEL
        show(graph)

        compose.onNodeWithText("3 questions gardées").assertIsDisplayed()
        compose.onNodeWithText(fr("Qui les écrit : IA sur le téléphone")).assertIsDisplayed()
        compose.onNodeWithText("1 question a été écartée car son passage source était introuvable.", substring = true).assertIsDisplayed()
    }

    @Test
    fun `the person is told why to answer before reading`() {
        show(FakeGraph())

        compose.onNodeWithText("Essayer de répondre avant de lire aide à retenir, même quand on se trompe.").assertIsDisplayed()
    }

    @Test
    fun `the honest warning is always on screen and its badge opens the sources`() {
        show(FakeGraph())

        compose.onNodeWithText("Les pré-questions aident surtout à retenir ce sur quoi elles portent.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Preuve élevée", substring = true).assertIsDisplayed().performClick()
        assertEquals(1, sources)
    }

    @Test
    fun `a typed guess is saved as typed`() {
        val graph = FakeGraph()
        show(graph)

        compose.onNodeWithTag(SaveAnswerTag).assertIsNotEnabled()
        compose.onNodeWithTag(AnswerFieldTag).performTextInput("Les idées importantes")
        compose.onNodeWithTag(SaveAnswerTag).assertIsEnabled().performScrollTo().performClick()
        compose.waitForIdle()

        val saved = graph.question(1)
        assertEquals("Les idées importantes", saved.guess)
        assertEquals(AnswerMode.TYPED, saved.guessMode)
        compose.onNodeWithText("Question 2 sur 3").assertIsDisplayed()
    }

    @Test
    fun `thinking in one's head is saved as mental`() {
        val graph = FakeGraph()
        show(graph)

        compose.onNodeWithText("Je réfléchis dans ma tête").assertIsDisplayed()
        compose.onNodeWithText("Variante dont l'effet est encore à l'étude", substring = true).assertIsDisplayed()
        compose.onNodeWithTag(ThinkTag).performScrollTo().performClick()
        compose.waitForIdle()

        val saved = graph.question(1)
        assertEquals(AnswerMode.MENTAL, saved.guessMode)
        assertNull(saved.guess)
        compose.onNodeWithText("Question 2 sur 3").assertIsDisplayed()
    }

    @Test
    fun `skipping a question leaves no guess`() {
        val graph = FakeGraph()
        show(graph)

        compose.onNodeWithTag(SkipTag).performScrollTo().performClick()
        compose.waitForIdle()

        assertNull(graph.question(1).guessMode)
    }

    @Test
    fun `the answer is not visible before the reading`() {
        val graph = FakeGraph()
        show(graph)

        compose.onNodeWithText("Les idées importantes, pas les détails.", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Le survol améliore la mémoire", substring = true).assertDoesNotExist()
        // Nor once everything has been answered: the list shows the person's own words only.
        compose.onNodeWithTag(AnswerFieldTag).performTextInput("ma réponse")
        compose.onNodeWithTag(SaveAnswerTag).performScrollTo().performClick()
        compose.onNodeWithTag(SkipTag).performScrollTo().performClick()
        compose.onNodeWithTag(ThinkTag).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Vos questions").assertIsDisplayed()
        compose.onNodeWithText("Les idées importantes, pas les détails.", substring = true).assertDoesNotExist()
        compose.onNodeWithText("trente-deux", substring = true).assertDoesNotExist()
    }

    @Test
    fun `reporting a question removes it and says so in one line`() {
        val graph = FakeGraph()
        show(graph)

        compose.onNodeWithTag(FlagTag).performScrollTo().performClick()
        compose.waitForIdle()

        assertTrue(graph.question(1).flagged)
        compose.onNodeWithText("Question signalée comme incorrecte. Elle ne sera plus proposée.").assertIsDisplayed()
        compose.onNodeWithText("Question 1 sur 2").assertIsDisplayed()
        compose.onNodeWithText(questions[0].text).assertDoesNotExist()
    }

    @Test
    fun `each question shows its kind discreetly`() {
        show(FakeGraph())

        compose.onNodeWithText("Concept").assertIsDisplayed()
    }

    @Test
    fun `reading can begin before every question is answered`() {
        show(FakeGraph())

        compose.onNodeWithTag(StartReadingTag).performClick()

        assertEquals(1, done)
    }

    @Test
    fun `the back arrow goes back`() {
        show(FakeGraph())

        compose.onNodeWithContentDescription("Retour").performClick()

        assertEquals(1, back)
    }

    @Test
    fun `the cloud is announced before any text is sent`() {
        val graph = FakeGraph()
        graph.questions.currentEngine = AiEngineKind.CLOUD
        show(graph)

        compose.onNodeWithText("sera envoyé au service cloud", substring = true).assertIsDisplayed()
        assertTrue(graph.questions.all.value.isEmpty())

        compose.onNodeWithTag(CloudGoTag).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Question 1 sur 3").assertIsDisplayed()
        compose.onNodeWithText(fr("Qui les écrit : IA cloud")).assertIsDisplayed()
    }

    @Test
    fun `a failure offers to retry or to read without questions`() {
        val graph = FakeGraph()
        val scripted = ScriptedQuestions(graph.questions) { _, _, _ -> flowOf(GenerationProgress.Failed("Le modèle ne répond pas.")) }
        show(TestGraph(graph, questions = scripted))

        compose.onNodeWithText("Les questions n'ont pas pu être écrites.").assertIsDisplayed()
        compose.onNodeWithText("Le modèle ne répond pas.").assertIsDisplayed()
        compose.onNodeWithTag(RetryTag).assertIsDisplayed()

        scripted.script = { id, plan, max -> graph.questions.generate(id, plan.focus, max) }
        compose.onNodeWithTag(RetryTag).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Question 1 sur 3").assertIsDisplayed()
    }

    @Test
    fun `after a failure the person can read without questions`() {
        val graph = FakeGraph()
        val scripted = ScriptedQuestions(graph.questions) { _, _, _ -> flowOf(GenerationProgress.Failed("")) }
        show(TestGraph(graph, questions = scripted))

        compose.onNodeWithText("Lire sans questions").assertIsDisplayed().performClick()

        assertEquals(1, done)
    }

    @Test
    fun `progress is shown in plain words while the questions are written`() {
        val graph = FakeGraph()
        val scripted =
            ScriptedQuestions(graph.questions) { _, _, _ ->
                flow {
                    emit(GenerationProgress.Working(1, 3, AiEngineKind.LOCAL_MODEL))
                    awaitCancellation()
                }
            }
        show(TestGraph(graph, questions = scripted))

        compose.onNodeWithText("Écriture des questions").assertIsDisplayed()
        compose.onNodeWithText(fr("Qui les écrit : IA sur le téléphone")).assertIsDisplayed()
        compose.onNodeWithText(fr("Parties du texte traitées : 1 sur 3")).assertIsDisplayed()
        // The screen stays usable: the person can read without waiting.
        compose.onNodeWithTag(StartReadingTag).performClick()
        assertEquals(1, done)
    }

    @Test
    fun `the questions of the part are asked and the part is named`() {
        val graph = FakeGraph()
        graph.storeQuestions()
        val session = graph.session(PartPlan)
        show(graph, session.id)

        compose.onNodeWithText(fr("Partie travaillée : Méthode")).assertIsDisplayed()
        compose.onNodeWithText("Question 1 sur 2").assertIsDisplayed()
        compose.onNodeWithText(questions[0].text).assertDoesNotExist()
    }

    @Test
    fun `a person who comes back sees what remains to answer`() {
        val graph = FakeGraph()
        graph.storeQuestions { question ->
            when (question.id) {
                1L -> question.copy(guess = "ma réponse", guessMode = AnswerMode.TYPED)
                3L -> question.copy(guessMode = AnswerMode.MENTAL)
                else -> question
            }
        }
        show(graph)

        compose.onNodeWithText("Vos questions").assertIsDisplayed()
        compose.onNodeWithText("2 réponses sur 3").assertIsDisplayed()
        compose.onNodeWithText("À répondre").assertExists()
        compose.onNodeWithText("Réfléchi dans ma tête").assertExists()
        compose.onNodeWithText("ma réponse").assertExists()

        compose.onNodeWithText("Répondre").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Question 3 sur 3").assertIsDisplayed()
    }

    // ---- dictation ----

    @Test
    fun `dictation adds the words heard to the answer, which stays editable`() {
        grantMicrophone()
        val graph = FakeGraph()
        show(graph)

        compose.onNodeWithTag(MicButtonTag).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(AnswerFieldTag).assertTextContains("Le survol aide à retenir les idées importantes.", substring = true)
        compose.onNodeWithTag(AnswerFieldTag).performTextReplacement("Le survol aide à retenir les idées importantes. Merci.")
        compose.onNodeWithTag(SaveAnswerTag).performScrollTo().performClick()
        compose.waitForIdle()
        val saved = graph.question(1)
        assertEquals(AnswerMode.DICTATED, saved.guessMode)
        assertEquals("Le survol aide à retenir les idées importantes. Merci.", saved.guess)
    }

    @Test
    fun `the words heard are shown live and stopping keeps them`() {
        grantMicrophone()
        val dictation = ControlledDictation()
        show(TestGraph(FakeGraph(), dictation = dictation))

        compose.onNodeWithTag(MicButtonTag).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("J'écoute…").assertIsDisplayed()

        runBlocking { dictation.events.emit(DictationEvent.Partial("le survol retient")) }
        compose.waitForIdle()
        compose.onNodeWithTag(PartialWordsTag).assertTextContains("le survol retient")
        compose.onNodeWithContentDescription("Arrêter la dictée").assertIsDisplayed().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(AnswerFieldTag).assertTextContains("le survol retient", substring = true)
        compose.onNodeWithContentDescription("Dicter ma réponse au micro").assertIsDisplayed()
    }

    @Test
    fun `a missing offline language pack is explained and typing still works`() {
        grantMicrophone()
        val graph = FakeGraph()
        graph.dictation.result = DictationEvent.Failed(offlineMissing = true)
        show(graph)

        compose.onNodeWithTag(MicButtonTag).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("La reconnaissance vocale hors connexion n'est pas installée", substring = true).assertIsDisplayed()
        compose.onNodeWithTag(AnswerFieldTag).performTextInput("Je tape")
        compose.onNodeWithTag(SaveAnswerTag).assertIsEnabled()
    }

    @Test
    fun `a dictation that fails says so`() {
        grantMicrophone()
        val graph = FakeGraph()
        graph.dictation.result = DictationEvent.Failed()
        show(graph)

        compose.onNodeWithTag(MicButtonTag).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("La dictée n'a pas fonctionné.", substring = true).assertIsDisplayed()
    }

    @Test
    fun `the microphone permission is asked first, and a refusal leaves the typed way`() {
        denyMicrophone()
        val graph = FakeGraph()
        show(graph, registry = registryAnswering(granted = false))

        compose.onNodeWithTag(MicButtonTag).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Le micro n'est pas autorisé", substring = true).assertIsDisplayed()
        compose.onNodeWithTag(AnswerFieldTag).performTextInput("Je tape")
        compose.onNodeWithTag(SaveAnswerTag).assertIsEnabled()
    }

    @Test
    fun `dictation starts once the permission is granted at the request`() {
        denyMicrophone()
        show(FakeGraph(), registry = registryAnswering(granted = true))

        compose.onNodeWithTag(MicButtonTag).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(AnswerFieldTag).assertTextContains("Le survol aide", substring = true)
    }

    @Test
    fun `without a speech recogniser the screen says so`() {
        val graph = FakeGraph()
        graph.dictation.available = false
        show(graph)

        compose.onNodeWithText("La dictée n'est pas disponible sur ce téléphone", substring = true).assertIsDisplayed()
        compose.onNodeWithTag(MicButtonTag).assertDoesNotExist()
        compose.onNodeWithTag(AnswerFieldTag).performTextInput("Je tape")
        compose.onNodeWithTag(SaveAnswerTag).assertIsEnabled()
    }

    // ---- accessibility ----

    @Test
    fun `every control is a touch target of at least 48 dp`() {
        show(FakeGraph())

        listOf(SaveAnswerTag, ThinkTag, SkipTag, FlagTag, MicButtonTag, StartReadingTag).forEach { tag ->
            compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        }
        compose.onNodeWithContentDescription("Preuve élevée", substring = true).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `nothing is asked of the person who has no question to answer`() {
        val graph = FakeGraph()
        val scripted = ScriptedQuestions(graph.questions) { _, _, _ -> flowOf(GenerationProgress.Done(0, 0, AiEngineKind.RULES)) }
        show(TestGraph(graph, questions = scripted))

        compose.onNodeWithText("Aucune question n'est disponible pour cette lecture", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Lire sans questions").assertIsDisplayed()
        assertFalse(done > 0)
    }
}
