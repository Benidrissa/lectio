package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionService
import io.github.benidrissa.lectio.model.QuestionStore
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.text.Words
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Module B: pre-questions, always tied to the passage that answers them.
 *
 * With a model ready, each section is sent to it and every citation it returns is looked up in the text; a question whose passage is
 * not found is thrown away and counted. Without a model, or whenever it fails or yields nothing valid for a section, rules write the
 * questions from the text itself, so the feature always works offline.
 */
class LectioQuestionService(
    private val documents: DocumentRepository,
    private val store: QuestionStore,
    private val llm: LlmClient,
    private val reviews: ReviewRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) : QuestionService {
    /** One generation at a time per document, so that two screens asking together cannot store the same questions twice. */
    private val locks = ConcurrentHashMap<String, Mutex>()

    override fun observe(documentId: String): Flow<List<Question>> = store.observe(documentId)

    override suspend fun engine(): AiEngineKind = readyModel() ?: AiEngineKind.RULES

    override fun generate(documentId: String, focus: PlanFocus, maxQuestions: Int): Flow<GenerationProgress> =
        generate(documentId, ReadingPlan(focus = focus), maxQuestions)

    /** Questions for the part of the document the plan covers (all of it without a part), with the plan's focus applied inside the part. */
    override fun generate(documentId: String, plan: ReadingPlan, maxQuestions: Int): Flow<GenerationProgress> =
        flow {
            val lock = locks.getOrPut(documentId) { Mutex() }
            lock.withLock { generateInto(documentId, plan, maxQuestions) }
        }

    override suspend fun saveGuess(questionId: Long, guess: String?, mode: AnswerMode) {
        val question = store.get(questionId) ?: return
        // "Je réfléchis dans ma tête": nothing is written, whatever the caller passed.
        val text = if (mode == AnswerMode.MENTAL) null else guess?.trim()?.ifBlank { null }
        store.update(question.copy(guess = text, guessMode = mode, guessedAt = clock()))
    }

    override suspend fun revealAll(documentId: String) {
        for (question in store.list(documentId)) {
            if (!question.revealed) store.update(question.copy(revealed = true))
        }
    }

    override suspend fun judgeGuess(questionId: Long, wasRight: Boolean) {
        val question = store.get(questionId) ?: return
        store.update(question.copy(guessWasRight = wasRight))
    }

    override suspend fun flag(questionId: Long) {
        val question = store.get(questionId) ?: return
        if (!question.flagged) store.update(question.copy(flagged = true))
        // The card goes too, and the repository does not make cards for flagged questions: it never comes back.
        try {
            for (card in reviews.observeAll().first().filter { it.questionId == questionId }) reviews.remove(card.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The question is flagged and stays flagged; the card is left for the next flag, and nothing crashes on a failing store.
        }
    }

    private suspend fun readyModel(): AiEngineKind? =
        try {
            llm.ready()?.takeIf { it != AiEngineKind.RULES }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } catch (e: LinkageError) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }

    /** What a run needs to know before it starts. */
    private class Plan(
        val index: DocIndex,
        val work: List<Pair<SectionText, Int>>,
        val known: MutableSet<String>,
    )

    private sealed interface Prepared {
        class Ready(val plan: Plan) : Prepared

        class Stop(val progress: GenerationProgress) : Prepared
    }

    private suspend fun prepare(documentId: String, plan: ReadingPlan, maxQuestions: Int): Prepared {
        val info: DocumentInfo = documents.get(documentId) ?: return Prepared.Stop(GenerationProgress.Failed(MISSING_DOCUMENT))
        val content: DocumentContent =
            try {
                documents.content(documentId)
            } catch (e: NoSuchElementException) {
                return Prepared.Stop(GenerationProgress.Failed(MISSING_DOCUMENT))
            }
        val existing = store.list(documentId)
        // Only the part is read and weighed: a chapter of a 50 000-block book costs the chapter, not the book.
        val first = plan.firstBlock.takeIf { plan.hasPart } ?: 0
        val last = plan.lastBlock.takeIf { plan.hasPart } ?: Int.MAX_VALUE
        val index = withContext(Dispatchers.Default) { DocIndex(content, resolveLanguage(info, content), first, last) }
        val scope = Scope.sections(index, plan.focus)
        if (scope.isEmpty()) return Prepared.Stop(GenerationProgress.Failed(NO_TEXT))
        val inScope = scope.map { it.index }.toSet()
        val covered = existing.map { it.section }.toSet()
        val pending = scope.filter { it.index !in covered }
        // maxQuestions is a ceiling for the whole scope: what is already stored counts against it.
        val remaining = (maxQuestions - existing.count { it.section in inScope }).coerceAtLeast(0)
        val shares = distribute(remaining, pending.map { it.words })
        val work = pending.zip(shares.toList()).filter { it.second > 0 }
        return Prepared.Ready(Plan(index, work, existing.mapTo(HashSet()) { Words.fold(it.text) }))
    }

    private suspend fun FlowCollector<GenerationProgress>.generateInto(documentId: String, plan: ReadingPlan, maxQuestions: Int) {
        val prepared =
            try {
                prepare(documentId, plan, maxQuestions)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Prepared.Stop(GenerationProgress.Failed(GENERATION_FAILED))
            } catch (e: OutOfMemoryError) {
                Prepared.Stop(GenerationProgress.Failed(GENERATION_FAILED))
            } catch (e: StackOverflowError) {
                Prepared.Stop(GenerationProgress.Failed(GENERATION_FAILED))
            }
        val run =
            when (prepared) {
                is Prepared.Stop -> {
                    emit(prepared.progress)
                    return
                }
                is Prepared.Ready -> prepared.plan
            }

        val gate = ModelGate(readyModel())
        val initial = gate.kind ?: AiEngineKind.RULES
        if (run.work.isEmpty()) {
            emit(GenerationProgress.Done(created = 0, rejected = 0, engine = initial))
            return
        }
        val rules = RuleQuestionWriter(run.index)
        val model = LlmQuestionWriter(llm, run.index)
        val variety = Variety()
        var created = 0
        var rejected = 0
        var modelKind: AiEngineKind? = null
        var carry = 0
        emit(GenerationProgress.Working(0, run.work.size, gate.kind ?: AiEngineKind.RULES))
        for ((position, entry) in run.work.withIndex()) {
            val (section, share) = entry
            val quota = minOf(MAX_PER_SECTION, share + carry)
            var drafts = emptyList<Draft>()
            var origin = AiEngineKind.RULES
            val engineNow = gate.kind
            if (engineNow != null) {
                val written =
                    try {
                        model.write(section, quota, engineNow, run.known)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ModelWritten(emptyList(), 0, ModelTrouble.SOFT, null)
                    } catch (e: StackOverflowError) {
                        ModelWritten(emptyList(), 0, ModelTrouble.SOFT, null)
                    } catch (e: OutOfMemoryError) {
                        ModelWritten(emptyList(), 0, ModelTrouble.FATAL, null)
                    }
                rejected += written.rejected
                if (written.drafts.isNotEmpty()) {
                    gate.succeeded()
                    drafts = written.drafts
                    origin = written.engine ?: engineNow
                    modelKind = origin
                } else {
                    gate.failed(written.trouble ?: ModelTrouble.SOFT)
                }
            }
            if (drafts.isEmpty()) {
                // A rule that trips on odd text costs this section its questions, not the whole run.
                drafts =
                    try {
                        withContext(Dispatchers.Default) { rules.write(section, quota, variety, run.known) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        emptyList()
                    } catch (e: StackOverflowError) {
                        emptyList()
                    } catch (e: OutOfMemoryError) {
                        emptyList()
                    }
                origin = AiEngineKind.RULES
            }
            val now = clock()
            val stored =
                if (drafts.isEmpty()) {
                    emptyList()
                } else {
                    try {
                        store.insert(
                            drafts.sortedWith(compareBy({ it.passage.block }, { it.passage.start })).map { draft ->
                                Question(
                                    documentId = documentId,
                                    section = section.index,
                                    kind = draft.kind,
                                    origin = origin,
                                    text = draft.text,
                                    answer = draft.answer,
                                    passage = draft.passage,
                                    quote = draft.quote,
                                    createdAt = now,
                                )
                            },
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        emit(GenerationProgress.Failed(NOT_SAVED))
                        return
                    }
                }
            created += stored.size
            carry = (quota - stored.size).coerceAtLeast(0)
            emit(GenerationProgress.Working(position + 1, run.work.size, gate.kind ?: AiEngineKind.RULES))
        }
        emit(GenerationProgress.Done(created, rejected, modelKind ?: if (created == 0) initial else AiEngineKind.RULES))
    }

    /** Stops asking a model that cannot answer, so that a failing model costs one request, not one per section. */
    private class ModelGate(var kind: AiEngineKind?) {
        private var failures = 0

        fun succeeded() {
            failures = 0
        }

        fun failed(trouble: ModelTrouble) {
            failures++
            if (trouble == ModelTrouble.FATAL || failures >= 2) kind = null
        }
    }

    private companion object {
        const val MAX_PER_SECTION = 5
        const val MISSING_DOCUMENT = "Ce document est introuvable dans la bibliothèque."
        const val NO_TEXT = "Ce document ne contient pas assez de texte courant pour préparer des questions."
        const val NOT_SAVED = "Les questions n'ont pas pu être enregistrées."
        const val GENERATION_FAILED = "Les questions n'ont pas pu être préparées."
    }
}
