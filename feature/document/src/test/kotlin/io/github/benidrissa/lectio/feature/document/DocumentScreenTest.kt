package io.github.benidrissa.lectio.feature.document

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class DocumentScreenTest {
    @get:Rule val compose = createComposeRule()

    private var started: Long? = null
    private var sourcesOpened = 0
    private var wentBack = 0

    private fun show(graph: FakeGraph, documentId: String = Samples.ARTICLE_ID) {
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(ThemeMode.LIGHT) {
                    DocumentScreen(
                        documentId = documentId,
                        onStart = { started = it },
                        onOpenSources = { sourcesOpened++ },
                        onBack = { wentBack++ },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private val hasSetProgress = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)

    private fun suggestionTitle() = compose.onNodeWithTag(SuggestionTitleTag)

    private fun badges() = compose.onAllNodes(hasContentDescription("Preuve", substring = true) or hasContentDescription("Non testé", substring = true))

    private fun chooseGoal(label: String) {
        compose.onNode(hasContentDescription("Que voulez-vous", substring = true)).performScrollTo().performClick()
        compose.onNodeWithText(label).performClick()
    }

    @Test
    fun `opens with the last goal and time chosen and the suggestion already there`() {
        val graph = FakeGraph()
        runBlocking { graph.useLast(Goal.RETAIN, 30) }
        show(graph)
        suggestionTitle().assertTextEquals("Routine complète")
        compose.onNodeWithText("30 min").assertIsDisplayed()
        compose.onNodeWithTag(StartButtonTag).assertIsDisplayed()
    }

    @Test
    fun `shows what was detected, the length marked as indicative, the format and the source`() {
        show(FakeGraph())
        compose.onNodeWithText("Survoler un texte : ce que montrent les expériences").assertIsDisplayed()
        compose.onNodeWithText("G. Duggan, S. Payne").assertIsDisplayed()
        compose.onNode(hasContentDescription("Type détecté", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("(indicatif)", substring = true).assertIsDisplayed()
        compose.onNodeWithText("PDF · 12 pages").assertIsDisplayed()
        compose.onNodeWithText("Source\u00a0: Téléphone", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Ce n'est pas le bon type", substring = true).assertIsDisplayed()
    }

    @Test
    fun `shows the import warnings, such as the OCR quality`() {
        val scanned = Samples.article().copy(id = "scan", warnings = setOf(ImportWarning.OCR_USED, ImportWarning.OCR_LOW_QUALITY))
        show(FakeGraph(listOf(scanned)), "scan")
        compose.onNodeWithText("La qualité du scan est faible", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Texte reconnu à partir d'images", substring = true).assertIsDisplayed()
    }

    @Test
    fun `shows how many review cards this document has`() {
        val graph = FakeGraph()
        graph.reviews.seed()
        show(graph)
        compose.onNodeWithText("3 cartes de révision pour ce document").assertIsDisplayed()
    }

    @Test
    fun `shows the suggestion with its explanation, its badges and its indicative duration`() {
        show(FakeGraph())
        suggestionTitle().assertTextEquals("Pré-questions, survol, lecture ciblée")
        compose.onNodeWithText("Quelques questions avant de lire, puis un survol", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Pré-questions").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Survol").performScrollTo().assertIsDisplayed()
        badges().assertCountEquals(2)
        compose.onNodeWithText("Durée indicative", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `touching a badge opens the sources`() {
        show(FakeGraph())
        badges()[0].performScrollTo().performClick()
        assertEquals(1, sourcesOpened)
    }

    @Test
    fun `changing the goal changes the suggestion at once`() {
        show(FakeGraph())
        suggestionTitle().assertTextEquals("Pré-questions, survol, lecture ciblée")
        chooseGoal("Trier")
        suggestionTitle().assertTextEquals("Survol")
        compose.onNodeWithText("Ce document fait", substring = true).assertExists()
        badges().assertCountEquals(1)
        chooseGoal("Retenir")
        suggestionTitle().assertTextEquals("Routine complète")
        compose.onNodeWithText("Cette combinaison n'a pas été testée telle quelle", substring = true).assertExists()
    }

    @Test
    fun `the time slider has its four stops and the suggestion follows it`() {
        show(FakeGraph())
        compose.onNodeWithText("15 min").assertIsDisplayed()
        compose.onNode(hasSetProgress).performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        compose.onNodeWithText("Durée indicative\u00a0: environ 5\u00a0min", substring = true).assertExists()
        compose.onNode(hasSetProgress).performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
        compose.onNodeWithText("1 h ou plus").assertIsDisplayed()
        for (stop in listOf("5 min", "15 min", "30 min")) {
            compose.onNodeWithText(stop, useUnmergedTree = true).assertExists()
        }
        // The last stop is both the value and a mark under the slider.
        compose.onAllNodesWithText("1 h ou plus", useUnmergedTree = true).assertCountEquals(2)
    }

    @Test
    fun `a novel gets no technique, said simply, with the reason`() {
        show(FakeGraph(), Samples.NOVEL_ID)
        suggestionTitle().assertTextEquals("Lecture normale")
        badges().assertCountEquals(0)
        compose.onNodeWithText("Aucune technique", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("textes informatifs, pas sur des récits", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `correcting the type goes to the library and recomputes the method`() {
        val graph = FakeGraph()
        show(graph)
        compose.onNode(hasContentDescription("Type détecté", substring = true)).performClick()
        compose.onNodeWithText("Récit ou roman").performClick()
        compose.waitForIdle()
        assertEquals(DocType.NARRATIVE, graph.documents.all.value.first { it.id == Samples.ARTICLE_ID }.docType)
        suggestionTitle().assertTextEquals("Lecture normale")
        compose.onNode(hasContentDescription("Type choisi par vous", substring = true)).assertExists()
    }

    @Test
    fun `Commencer starts a session with the chosen plan, keeps the choice and reports the session`() {
        val graph = FakeGraph()
        show(graph)
        chooseGoal("Retenir")
        compose.onNodeWithTag(StartButtonTag).performClick()
        compose.waitForIdle()

        val session = graph.sessions.all.value.single()
        assertEquals(session.id, started)
        assertEquals(Goal.RETAIN, session.goal)
        assertEquals(15, session.minutes)
        assertTrue(session.plan.prequestions && session.plan.recall && session.plan.spacedReviews)
        assertEquals("retain-routine", session.ruleId)
        assertEquals(Goal.RETAIN, runBlocking { graph.settings.current().lastGoal })
    }

    @Test
    fun `modifying the plan is respected`() {
        val graph = FakeGraph()
        show(graph)
        chooseGoal("Retenir")
        compose.onNodeWithTag(ModifyButtonTag).performScrollTo().performClick()
        compose.onNodeWithTag(PlanEditorTag).assertExists()
        compose.onNodeWithTag(RecallSwitchTag).performScrollTo().performClick()
        compose.onNodeWithTag(ListenSwitchTag).performScrollTo().performClick()
        compose.onNodeWithText("Vous avez modifié le plan", substring = true).assertExists()

        compose.onNodeWithTag(StartButtonTag).performClick()
        compose.waitForIdle()
        val plan = graph.sessions.all.value.single().plan
        assertFalse(plan.recall)
        assertTrue(plan.listen)
        assertTrue(plan.prequestions)
        assertNull(graph.sessions.all.value.single().ruleId)
    }

    @Test
    fun `reviews need the pre-questions and the sheet keeps the two consistent`() {
        val graph = FakeGraph()
        show(graph)
        chooseGoal("Retenir")
        compose.onNodeWithTag(ModifyButtonTag).performScrollTo().performClick()
        compose.onNodeWithTag(PrequestionsSwitchTag).performScrollTo().performClick()
        compose.onNodeWithTag(SpacedSwitchTag).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Il faut d'abord activer les pré-questions", substring = true).assertExists()

        compose.onNodeWithTag(StartButtonTag).performClick()
        compose.waitForIdle()
        val plan = graph.sessions.all.value.single().plan
        assertFalse(plan.prequestions)
        assertFalse(plan.spacedReviews)
    }

    @Test
    fun `the reading mode is chosen in a drop-down`() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag(ModifyButtonTag).performScrollTo().performClick()
        compose.onNode(hasContentDescription("Mode de lecture", substring = true)).performScrollTo().performClick()
        compose.onNodeWithText("Lecture complète").performClick()
        compose.onNodeWithTag(StartButtonTag).performClick()
        compose.waitForIdle()
        assertEquals(ReadingMode.FULL, graph.sessions.all.value.single().plan.reading)
    }

    @Test
    fun `the note that the combination was never tested appears when the plan becomes the full routine`() {
        show(FakeGraph())
        chooseGoal("Trier")
        compose.onNodeWithTag(ModifyButtonTag).performScrollTo().performClick()
        compose.onNodeWithText("Cette combinaison n'a pas été testée telle quelle", substring = true).assertDoesNotExist()
        compose.onNodeWithTag(PrequestionsSwitchTag).performScrollTo().performClick()
        compose.onNodeWithTag(RecallSwitchTag).performScrollTo().performClick()
        compose.onNodeWithText("Cette combinaison n'a pas été testée telle quelle", substring = true).assertExists()
        compose.onNodeWithTag(RevertTag).performScrollTo().performClick()
        compose.onNodeWithText("Vous avez modifié le plan", substring = true).assertDoesNotExist()
    }

    @Test
    fun `with an unfinished session, Reprendre goes back into it and Recommencer starts anew`() {
        val graph = FakeGraph()
        val left = runBlocking { graph.leaveUnfinishedSession(Samples.ARTICLE_ID) }
        show(graph)
        compose.onNodeWithText("Une session est en cours", substring = true).assertIsDisplayed()
        compose.onNodeWithTag(StartButtonTag).assertDoesNotExist()

        compose.onNodeWithTag(ResumeButtonTag).performClick()
        compose.waitForIdle()
        assertEquals(left.id, started)
        assertEquals(1, graph.sessions.all.value.size)

        started = null
        compose.onNodeWithTag(RestartButtonTag).performClick()
        compose.waitForIdle()
        assertEquals(2, graph.sessions.all.value.size)
        assertNotNull(started)
        assertTrue(started != left.id)
        assertNotNull(graph.sessions.all.value.first { it.id == left.id }.endedAt)
    }

    @Test
    fun `a document that is gone says so and the back arrow still works`() {
        show(FakeGraph(), "inconnu")
        compose.onNodeWithText("n'existe plus", substring = true).assertIsDisplayed()
        compose.onNodeWithTag(StartButtonTag).assertDoesNotExist()
        compose.onNodeWithContentDescription("Retour").performClick()
        assertEquals(1, wentBack)
    }
}
