package io.github.benidrissa.lectio.lab

import android.content.Context
import android.net.Uri
import io.github.benidrissa.lectio.coach.LectioCoach
import io.github.benidrissa.lectio.data.LectioData
import io.github.benidrissa.lectio.importer.LectioImporter
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.parsing.LectioParsers
import io.github.benidrissa.lectio.quiz.LectioQuestionService
import kotlinx.coroutines.flow.toList
import java.io.File

/** No language model: the questions come from the rules engine, as on a phone without a downloaded model. */
internal object NoModel : LlmClient {
    override suspend fun ready(): AiEngineKind? = null

    override suspend fun complete(request: LlmRequest): LlmReply = throw LlmException(LlmFailure.NOT_READY)
}

/** What an import ended with, and the progress events seen on the way. */
internal class ImportOutcome(val info: DocumentInfo?, val error: ImportError?, val detail: String?, val stages: Map<String, Int>)

/** The real pipeline of the app, wired as the app wires it: real parsers, importer, coach, storage and question service. */
internal class LabPipeline(context: Context, dataDirectory: File) {
    val data: LectioData = LectioData.createForTest(context, dataDirectory)
    val coach = LectioCoach()
    val importer = LectioImporter(context, LectioParsers(), coach, data.documents)
    val questions = LectioQuestionService(data.documents, data.questionStore, NoModel, data.reviews)

    suspend fun import(file: File): ImportOutcome {
        var info: DocumentInfo? = null
        var error: ImportError? = null
        var detail: String? = null
        val stages = LinkedHashMap<String, Int>()
        importer.importUri(Uri.fromFile(file).toString()).toList().forEach { event ->
            when (event) {
                is ImportProgress.Working -> stages.merge(event.stage.name, 1, Int::plus)
                is ImportProgress.Done -> info = event.document
                is ImportProgress.Failed -> {
                    error = event.error
                    detail = event.detail
                }
            }
        }
        return ImportOutcome(info, error, detail, stages)
    }

    /** Writes the questions of [plan] (the whole document for a plan without a part) and returns what was stored. */
    suspend fun questionsFor(documentId: String, plan: ReadingPlan, max: Int): Pair<GenerationProgress?, List<Question>> {
        data.questionStore.deleteForDocument(documentId)
        val last = questions.generate(documentId, plan, max).toList().lastOrNull()
        return last to data.questionStore.list(documentId)
    }
}
