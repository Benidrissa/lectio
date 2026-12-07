package io.github.benidrissa.lectio.feature.practice

import android.Manifest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every screen of the module, in both themes, on a phone: written to `build/screenshots` to be looked at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class PracticeScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(name: String, graph: LectioGraph, before: () -> Unit = {}, content: @Composable () -> Unit) {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) { LectioTheme(mode) { content() } }
        }
        compose.waitForIdle()
        before()
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("${name}_light")
        mode = ThemeMode.DARK
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("${name}_dark")
    }

    private fun pre(name: String, graph: LectioGraph, sessionId: Long? = null, before: () -> Unit = {}) =
        shoot(name, graph, before) {
            PreQuestionsScreen(documentId = ArticleId, sessionId = sessionId, onDone = {}, onOpenSources = {}, onBack = {})
        }

    private fun recall(name: String, graph: LectioGraph, sessionId: Long? = null, before: () -> Unit = {}) =
        shoot(name, graph, before) {
            RecallScreen(documentId = ArticleId, sessionId = sessionId, onDone = {}, onOpenPassage = {}, onOpenSources = {}, onBack = {})
        }

    private fun grantMicrophone() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    @Test
    fun preQuestionsGenerating() {
        val graph = FakeGraph()
        val scripted =
            ScriptedQuestions(graph.questions) { _, _, _ ->
                flow {
                    emit(GenerationProgress.Working(1, 3, AiEngineKind.LOCAL_MODEL))
                    awaitCancellation()
                }
            }
        pre("pre_generating", TestGraph(graph, questions = scripted))
    }

    @Test
    fun preQuestionFirst() {
        val graph = FakeGraph()
        graph.questions.currentEngine = AiEngineKind.LOCAL_MODEL
        pre("pre_question", graph)
    }

    @Test
    fun preQuestionTyped() {
        val graph = FakeGraph()
        pre("pre_question_typed", graph, before = {
            compose.onNodeWithTag(SkipTag).performScrollTo().performClick()
            compose.onNodeWithTag(AnswerFieldTag).performTextInput("Peut-être trente étudiants, je ne sais plus.")
        })
    }

    @Test
    fun preQuestionListening() {
        grantMicrophone()
        val dictation = ControlledDictation()
        pre("pre_question_listening", TestGraph(FakeGraph(), dictation = dictation), before = {
            compose.onNodeWithTag(MicButtonTag).performScrollTo().performClick()
            compose.waitForIdle()
            runBlocking { dictation.events.emit(DictationEvent.Partial("le survol aide à retenir")) }
        })
    }

    @Test
    fun recallInput() {
        recall("recall_input", FakeGraph())
    }

    private fun wrap(name: String, graph: LectioGraph, sessionId: Long?, before: () -> Unit = {}) =
        shoot(name, graph, before) {
            WrapUpScreen(documentId = ArticleId, sessionId = sessionId, onFinished = {}, onOpenPassage = {}, onOpenSources = {})
        }

    @Test
    fun wrapUpAnswersBesideGuesses() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        wrap("wrap_top", graph, graph.session(PreQuestionsPlan.copy(spacedReviews = true)).id)
    }

    @Test
    fun wrapUpMiniQuiz() {
        val graph = FakeGraph()
        wrap("wrap_mini_quiz", graph, graph.session(SkimPlan).id, before = {
            compose.onNodeWithTag(MiniQuizTag).performScrollTo().performClick()
        })
    }

    @Test
    fun wrapUpRatedAndJudged() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        wrap("wrap_bottom", graph, graph.session(PreQuestionsPlan).id, before = {
            compose.onNodeWithTag(rightTag(1)).performScrollTo().performClick()
            compose.onNodeWithTag(wrongTag(3)).performScrollTo().performClick()
            compose.onNodeWithTag(UsefulTag).performScrollTo().performClick()
        })
    }

}

/** The longer screens in one tall image, to see everything at once. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h2400dp-xhdpi")
class PracticeTallScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(name: String, graph: LectioGraph, before: () -> Unit = {}, content: @Composable () -> Unit) {
        var mode by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) { LectioTheme(mode) { content() } }
        }
        compose.waitForIdle()
        before()
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("${name}_light")
        mode = ThemeMode.DARK
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("${name}_dark")
    }

    @Test
    fun recallResultWhole() {
        shoot("tall_recall_result", FakeGraph(), before = {
            compose.onNodeWithTag(RecallFieldTag).performTextInput("Le survol aide à retenir l'essentiel, pas les détails.")
            compose.onNodeWithTag(CompareTag).performClick()
        }) {
            RecallScreen(documentId = ArticleId, sessionId = null, onDone = {}, onOpenPassage = {}, onOpenSources = {}, onBack = {})
        }
    }

    @Test
    fun wrapUpWhole() {
        val graph = FakeGraph()
        graph.answeredBeforeReading()
        val session = graph.session(PreQuestionsPlan.copy(spacedReviews = true))
        shoot("tall_wrap_up", graph, before = {
            compose.onNodeWithTag(rightTag(1)).performClick()
            compose.onNodeWithTag(wrongTag(3)).performClick()
            compose.onNodeWithTag(UsefulTag).performClick()
        }) {
            WrapUpScreen(documentId = ArticleId, sessionId = session.id, onFinished = {}, onOpenPassage = {}, onOpenSources = {})
        }
    }

    @Test
    fun wrapUpMiniQuizDone() {
        val graph = FakeGraph()
        val session = graph.session(SkimPlan)
        shoot("tall_wrap_mini_done", graph, before = {
            compose.onNodeWithTag(MiniQuizTag).performScrollTo().performClick()
            compose.onNodeWithTag(AnswerFieldTag).performTextInput("Les idées importantes")
            compose.onNodeWithTag(SaveAnswerTag).performScrollTo().performClick()
            compose.onNodeWithTag(ThinkTag).performScrollTo().performClick()
            compose.onNodeWithTag(SkipTag).performScrollTo().performClick()
            compose.onNodeWithTag(rightTag(1)).performClick()
        }) {
            WrapUpScreen(documentId = ArticleId, sessionId = session.id, onFinished = {}, onOpenPassage = {}, onOpenSources = {})
        }
    }

    @Test
    fun overviewWhole() {
        val graph = FakeGraph()
        graph.storeQuestions { question ->
            when (question.id) {
                1L -> question.copy(guess = "Les idées importantes, je crois.", guessMode = AnswerMode.TYPED)
                3L -> question.copy(guessMode = AnswerMode.MENTAL)
                else -> question
            }
        }
        shoot("tall_pre_overview", graph) {
            PreQuestionsScreen(documentId = ArticleId, sessionId = null, onDone = {}, onOpenSources = {}, onBack = {})
        }
    }
}
