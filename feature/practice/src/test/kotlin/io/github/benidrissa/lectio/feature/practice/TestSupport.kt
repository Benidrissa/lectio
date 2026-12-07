package io.github.benidrissa.lectio.feature.practice

import android.graphics.Bitmap
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionService
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.RecallService
import io.github.benidrissa.lectio.model.SessionRecord
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.FakeQuestions
import io.github.benidrissa.lectio.testing.FakeRecall
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.runBlocking
import java.io.File

internal fun SemanticsNodeInteraction.saveScreenshot(name: String) {
    val directory = File(System.getProperty("user.dir"), "build/screenshots").apply { mkdirs() }
    File(directory, "$name.png").outputStream().use { captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** French typography puts a no-break space before : ; ? ! and inside « »: tests write plain spaces and this turns them into the real ones. */
internal fun fr(text: String): String =
    text
        .replace(" :", " :")
        .replace(" ;", " ;")
        .replace(" ?", " ?")
        .replace(" !", " !")
        .replace("« ", "« ")
        .replace(" »", " »")

/** The id of the sample article, which has a table of contents, a figure and a bibliography. */
internal val ArticleId: String = Samples.ARTICLE_ID

/** A session of the sample article with [plan], started in the fake repository. */
internal fun FakeGraph.session(plan: ReadingPlan, documentId: String = ArticleId): SessionRecord =
    runBlocking { sessions.start(documentId, DocType.SCIENTIFIC_ARTICLE, Goal.UNDERSTAND, 15, plan, "test") }

/** The sample questions already stored, as if generated earlier. */
internal fun FakeGraph.storeQuestions(documentId: String = ArticleId, change: (Question) -> Question = { it }) {
    questions.all.value = Samples.questions(documentId).map(change)
}

internal fun FakeGraph.question(id: Long): Question = questions.all.value.first { it.id == id }

/** The plan of a session that works on one part of the article: the method and the results (blocks 6 to 12). */
internal val PartPlan = ReadingPlan(prequestions = true, recall = true, firstBlock = 6, lastBlock = 12)

/**
 * A graph like [base] with some services replaced. Everything else is the fake graph's own, so tests can read and change its state.
 */
internal class TestGraph(
    val base: FakeGraph = FakeGraph(),
    override val questions: QuestionService = base.questions,
    override val recall: RecallService = base.recall,
    override val dictation: Dictation = base.dictation,
    override val ai: AiManager = base.ai,
) : LectioGraph by base

/** The fake question service, with generation put in the test's hands. */
internal class ScriptedQuestions(
    val inner: FakeQuestions,
    var script: (documentId: String, plan: ReadingPlan, maxQuestions: Int) -> Flow<GenerationProgress> = { id, plan, max ->
        inner.generate(id, plan.focus, max)
    },
) : QuestionService by inner {
    var calls: Int = 0
    var lastPlan: ReadingPlan? = null
    var lastMax: Int = 0

    override fun generate(documentId: String, plan: ReadingPlan, maxQuestions: Int): Flow<GenerationProgress> {
        calls++
        lastPlan = plan
        lastMax = maxQuestions
        return script(documentId, plan, maxQuestions)
    }

    override fun generate(documentId: String, focus: PlanFocus, maxQuestions: Int): Flow<GenerationProgress> =
        generate(documentId, ReadingPlan(focus = focus), maxQuestions)
}

/** The fake recall service that remembers what it was asked and can fail. */
internal class ScriptedRecall(val inner: FakeRecall) : RecallService by inner {
    var lastPlan: ReadingPlan? = null
    var lastText: String? = null
    var lastMode: AnswerMode? = null
    var failures: Int = 0
    var calls: Int = 0

    override suspend fun compare(documentId: String, sessionId: Long?, text: String, mode: AnswerMode, plan: ReadingPlan): RecallResult {
        calls++
        lastPlan = plan
        lastText = text
        lastMode = mode
        if (failures > 0) {
            failures--
            throw IllegalStateException("model unavailable")
        }
        return inner.compare(documentId, sessionId, text, mode, plan.focus)
    }
}

/** A speech recogniser driven by the test: it says what it hears, when the test says so. */
internal class ControlledDictation : Dictation {
    override var available: Boolean = true
    val events = MutableSharedFlow<DictationEvent>(extraBufferCapacity = 16)
    var languages = mutableListOf<String>()

    override fun listen(language: String): Flow<DictationEvent> {
        languages.add(language)
        // Partial words keep coming; the first final or failed event ends the dictation, as the contract says.
        return events.transformWhile { event ->
            emit(event)
            event is DictationEvent.Partial
        }
    }
}

/**
 * A registry that answers every permission request at once, so that a test can follow the « allowed » and « refused » paths without
 * a system dialog.
 */
internal fun registryAnswering(granted: Boolean): ActivityResultRegistryOwner =
    object : ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry =
            object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    dispatchResult(requestCode, granted)
                }
            }
    }
