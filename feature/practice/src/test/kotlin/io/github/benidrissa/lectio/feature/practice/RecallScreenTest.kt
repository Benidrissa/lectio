package io.github.benidrissa.lectio.feature.practice

import android.Manifest
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.RecallService
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.sentence
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class RecallScreenTest {
    @get:Rule val compose = createComposeRule()

    private var done = 0
    private var sources = 0
    private var back = 0
    private val passages = mutableListOf<Int>()

    private fun show(graph: LectioGraph, sessionId: Long? = null) {
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(ThemeMode.LIGHT) {
                    RecallScreen(
                        documentId = ArticleId,
                        sessionId = sessionId,
                        onDone = { done++ },
                        onOpenPassage = { passages.add(it) },
                        onOpenSources = { sources++ },
                        onBack = { back++ },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun recallWith(text: String = "Le survol aide à retenir l'essentiel.") {
        compose.onNodeWithTag(RecallFieldTag).performTextInput(text)
        compose.onNodeWithTag(CompareTag).performClick()
        compose.waitForIdle()
    }

    @Test
    fun `the question is asked and the text stays hidden`() {
        show(FakeGraph())

        compose.onNodeWithText(fr("Qu'avez-vous retenu ? Écrivez ou dictez les idées principales, de mémoire.")).assertIsDisplayed()
        compose.onNodeWithText(fr("Le texte est masqué : répondez de mémoire.")).assertIsDisplayed()
        // Not a word of the document is on screen: not its paragraphs, not its summary, not its figures.
        val blocks = Samples.articleContent().blocks.filter { it.kind == BlockKind.PARAGRAPH || it.kind == BlockKind.CAPTION }
        assertEquals(true, blocks.isNotEmpty())
        blocks.forEach { block ->
            compose.onNodeWithText(block.sentence(0).take(40), substring = true).assertDoesNotExist()
        }
        compose.onNodeWithText("Survoler un texte", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the reason is given with the badge of recall, which opens the sources`() {
        show(FakeGraph())

        compose.onNodeWithText(fr("Se rappeler de mémoire est l'une des techniques les plus efficaces ; relire l'est beaucoup moins.")).assertIsDisplayed()
        compose.onNodeWithContentDescription("Preuve élevée", substring = true).assertIsDisplayed().performClick()
        assertEquals(1, sources)
    }

    @Test
    fun `comparing needs something written, and an empty recall can be skipped`() {
        show(FakeGraph())

        compose.onNodeWithTag(CompareTag).assertIsNotEnabled()
        compose.onNodeWithText("Passer le rappel").assertIsDisplayed().performClick()
        assertEquals(1, done)
    }

    @Test
    fun `the comparison shows found and forgotten ideas with words, not colour alone`() {
        val graph = FakeGraph()
        show(graph)

        recallWith()

        compose.onNodeWithText("2 idées sur 4 retrouvées").assertIsDisplayed()
        compose.onAllNodesWithText("Retrouvée").assertCountEquals(2)
        compose.onAllNodesWithText("Oubliée").assertCountEquals(2)
        compose.onAllNodesWithText("Voir le passage").assertCountEquals(4)
        // The ideas are sentences of the text.
        compose.onNodeWithText("Lire coûte du temps, et les lecteurs pressés cherchent des raccourcis.", substring = true).assertExists()
    }

    @Test
    fun `the keyword comparison is said to be approximate, a model's is not`() {
        val graph = FakeGraph()
        show(graph)
        recallWith()

        compose.onNodeWithText(fr("Comparaison par mots-clés : elle est approximative.")).assertIsDisplayed()
        compose.onNodeWithText(fr("Comparaison faite par : Règles automatiques, sans IA")).assertIsDisplayed()
    }

    @Test
    fun `a comparison by a model on the phone says so and carries no warning`() {
        val graph = FakeGraph()
        graph.recall.engine = AiEngineKind.LOCAL_MODEL
        show(graph)
        recallWith()

        compose.onNodeWithText(fr("Comparaison faite par : IA sur le téléphone")).assertIsDisplayed()
        compose.onNodeWithText("Comparaison par mots-clés", substring = true).assertDoesNotExist()
    }

    @Test
    fun `a touch on the passage opens it in the reader`() {
        val graph = FakeGraph()
        show(graph)
        recallWith()

        compose.onAllNodesWithText("Voir le passage")[0].performScrollTo().performClick()

        // The first idea is the first paragraph of the sample article.
        assertEquals(listOf(2), passages)
    }

    @Test
    fun `the figures go to the session and the person continues`() {
        val graph = FakeGraph()
        val session = graph.session(ReadingPlan(recall = true))
        show(graph, session.id)

        recallWith()

        assertEquals(2, graph.sessions.all.value.first().recallFound)
        assertEquals(4, graph.sessions.all.value.first().recallTotal)
        compose.onNodeWithTag(ContinueTag).performClick()
        assertEquals(1, done)
    }

    @Test
    fun `the comparison is made over the part of the session, and the question says so`() {
        val graph = FakeGraph()
        val recall = ScriptedRecall(graph.recall)
        val session = graph.session(PartPlan)
        show(TestGraph(graph, recall = recall), session.id)

        compose.onNodeWithText(fr("Qu'avez-vous retenu de cette partie ? Écrivez ou dictez les idées principales, de mémoire.")).assertIsDisplayed()
        compose.onNodeWithText(fr("Partie travaillée : Méthode")).assertIsDisplayed()
        recallWith()

        assertEquals(PartPlan, recall.lastPlan)
        assertEquals(AnswerMode.TYPED, recall.lastMode)
    }

    @Test
    fun `dictated words are added to the recall, which stays editable`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val graph = FakeGraph()
        val recall = ScriptedRecall(graph.recall)
        show(TestGraph(graph, recall = recall))

        compose.onNodeWithTag(RecallFieldTag).performTextInput("Premier point.")
        compose.onNodeWithTag(MicButtonTag).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(RecallFieldTag).assertTextContains("Premier point. Le survol aide à retenir les idées importantes.", substring = true)
        compose.onNodeWithTag(CompareTag).assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(AnswerMode.DICTATED, recall.lastMode)
    }

    @Test
    fun `a failed comparison keeps the text and offers to try again`() {
        val graph = FakeGraph()
        val recall = ScriptedRecall(graph.recall).apply { failures = 1 }
        show(TestGraph(graph, recall = recall))

        recallWith("Mon rappel")
        compose.onNodeWithText("La comparaison n'a pas pu être faite", substring = true).assertIsDisplayed()
        compose.onNodeWithTag(RecallFieldTag).assertTextContains("Mon rappel", substring = true)

        compose.onNodeWithText("Réessayer").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2 idées sur 4 retrouvées").assertIsDisplayed()
    }

    @Test
    fun `the person is told when the cloud will compare`() {
        val graph = FakeGraph()
        graph.ai.set(AiStatus(localSupported = true, cloudKeySet = true, cloudConsent = true))
        show(graph)

        compose.onNodeWithText("seront envoyés au service cloud", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a text without any main idea says so plainly`() {
        val graph = FakeGraph()
        val empty =
            object : RecallService by graph.recall {
                override suspend fun compare(documentId: String, sessionId: Long?, text: String, mode: AnswerMode, plan: ReadingPlan) =
                    RecallResult(documentId = documentId, sessionId = sessionId, text = text, mode = mode, ideas = emptyList(), engine = AiEngineKind.RULES)
            }
        show(TestGraph(graph, recall = empty))

        recallWith()

        compose.onNodeWithText("Aucune idée principale n'a pu être repérée dans ce texte.").assertIsDisplayed()
        compose.onNodeWithTag(ContinueTag).assertIsDisplayed()
    }

    @Test
    fun `the back arrow goes back`() {
        show(FakeGraph())

        compose.onNodeWithContentDescription("Retour").performClick()

        assertEquals(1, back)
    }

    @Test
    fun `every control is a touch target of at least 48 dp`() {
        show(FakeGraph())

        listOf(CompareTag, SkipRecallTag, MicButtonTag).forEach { tag -> compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp) }
        compose.onNodeWithContentDescription("Preuve élevée", substring = true).assertHeightIsAtLeast(48.dp)
    }
}
