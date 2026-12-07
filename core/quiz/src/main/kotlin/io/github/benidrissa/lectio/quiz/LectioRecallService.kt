package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.RecallIdea
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.RecallService
import io.github.benidrissa.lectio.model.RecallStore
import io.github.benidrissa.lectio.model.ReadingPlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * Module C: the person writes or dictates what they remember, and the app shows which main ideas of the text it holds.
 *
 * The main ideas are real sentences of the document, each with its passage. With a model ready it chooses them (its citations are
 * verified, and the rules complete what does not survive) and tells which ones the recall holds; otherwise, or whenever its answer
 * cannot be read with confidence, keyword rules do both, and the result says so through [RecallResult.engine].
 */
class LectioRecallService(
    private val documents: DocumentRepository,
    private val store: RecallStore,
    private val llm: LlmClient,
    private val clock: () -> Long = System::currentTimeMillis,
) : RecallService {
    override fun observe(documentId: String): Flow<List<RecallResult>> = store.observe(documentId)

    override suspend fun compare(documentId: String, sessionId: Long?, text: String, mode: AnswerMode, focus: PlanFocus): RecallResult =
        compare(documentId, sessionId, text, mode, ReadingPlan(focus = focus))

    /** Compares with the main ideas of the part of the document the plan covers only (all of it without a part). */
    override suspend fun compare(documentId: String, sessionId: Long?, text: String, mode: AnswerMode, plan: ReadingPlan): RecallResult {
        val now = clock()
        return try {
            compareInner(documentId, sessionId, text, mode, plan, now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A repository or a rule that fails must not take the recall screen down: the person gets an empty comparison, not a crash.
            RecallResult(documentId = documentId, sessionId = sessionId, text = text, mode = mode, ideas = emptyList(), engine = AiEngineKind.RULES, createdAt = now)
        } catch (e: OutOfMemoryError) {
            RecallResult(documentId = documentId, sessionId = sessionId, text = text, mode = mode, ideas = emptyList(), engine = AiEngineKind.RULES, createdAt = now)
        } catch (e: StackOverflowError) {
            RecallResult(documentId = documentId, sessionId = sessionId, text = text, mode = mode, ideas = emptyList(), engine = AiEngineKind.RULES, createdAt = now)
        }
    }

    private suspend fun compareInner(documentId: String, sessionId: Long?, text: String, mode: AnswerMode, plan: ReadingPlan, now: Long): RecallResult {
        val empty = RecallResult(documentId = documentId, sessionId = sessionId, text = text, mode = mode, ideas = emptyList(), engine = AiEngineKind.RULES, createdAt = now)
        val info: DocumentInfo? = documents.get(documentId)
        val content: DocumentContent? =
            if (info == null) {
                null
            } else {
                try {
                    documents.content(documentId)
                } catch (e: NoSuchElementException) {
                    null
                }
            }
        if (info == null || content == null) {
            // The document is gone: there is nothing to compare with, and nothing worth storing.
            return empty
        }
        val first = plan.firstBlock.takeIf { plan.hasPart } ?: 0
        val last = plan.lastBlock.takeIf { plan.hasPart } ?: Int.MAX_VALUE
        val index =
            try {
                withContext(Dispatchers.Default) { DocIndex(content, resolveLanguage(info, content), first, last) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return empty
            } catch (e: OutOfMemoryError) {
                return empty
            } catch (e: StackOverflowError) {
                return empty
            }
        val scope = Scope.sections(index, plan.focus)
        val blank = text.isBlank()
        // A blank recall holds nothing whoever reads it: no reason to send the document to a model for that.
        val modelKind = if (blank) null else readyModel()
        val picker = IdeaPicker(index)
        val helper = LlmRecallHelper(llm, index, picker)

        val selection = selectIdeas(scope, picker, helper, modelKind)
        val ideas = selection.ideas
        // A model that cannot answer at all (no network, no key, out of memory) is not asked a second time for the judgement.
        val judged = if (ideas.isEmpty() || blank || modelKind == null || selection.modelFailed) null else helper.judge(ideas, text, modelKind)
        val found: List<Boolean>
        val engine: AiEngineKind
        if (judged != null) {
            found = judged.found
            engine = judged.engine
        } else {
            found = if (blank) ideas.map { false } else withContext(Dispatchers.Default) { RecallMatcher(index).judge(ideas, text) }
            engine = AiEngineKind.RULES
        }
        val result =
            RecallResult(
                documentId = documentId,
                sessionId = sessionId,
                text = text,
                mode = mode,
                ideas = ideas.mapIndexed { i, idea -> RecallIdea(idea.text, idea.passage, found[i]) },
                engine = engine,
                createdAt = now,
            )
        return try {
            store.insert(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The comparison was made: the person still sees it, even if it could not be kept.
            result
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

    private class Selection(val ideas: List<Idea>, val modelFailed: Boolean)

    /** The main ideas in reading order: the model's verified ones first, completed by the rules where too few survive. */
    private suspend fun selectIdeas(scope: List<SectionText>, picker: IdeaPicker, helper: LlmRecallHelper, modelKind: AiEngineKind?): Selection {
        if (scope.isEmpty()) return Selection(emptyList(), false)
        val target = picker.target(scope)
        if (target <= 0) return Selection(emptyList(), false)
        val shares = picker.allocate(scope, target)
        val chosen = scope.map { ArrayList<Idea>() }
        var modelUsable = modelKind != null
        var modelFailed = false
        var failures = 0
        if (modelUsable) {
            for ((i, section) in scope.withIndex()) {
                if (!modelUsable) break
                if (shares[i] == 0) continue
                val written =
                    try {
                        helper.ideasFor(section, shares[i])
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ModelIdeas(emptyList(), ModelTrouble.SOFT)
                    }
                if (written.ideas.isNotEmpty()) {
                    failures = 0
                    chosen[i].addAll(written.ideas)
                } else {
                    failures++
                    if (written.trouble == ModelTrouble.FATAL) modelFailed = true
                    if (written.trouble == ModelTrouble.FATAL || failures >= 2) modelUsable = false
                }
            }
        }
        withContext(Dispatchers.Default) {
            for ((i, section) in scope.withIndex()) {
                val missing = shares[i] - chosen[i].size
                if (missing > 0) chosen[i].addAll(picker.fromRules(section, missing, chosen.flatten()))
            }
            // A section with too little to offer leaves a gap: the longest sections make it up, two more each at most.
            var gap = target - chosen.sumOf { it.size }
            for (i in scope.indices.sortedByDescending { scope[it].words }) {
                if (gap <= 0) break
                val more = picker.fromRules(scope[i], minOf(gap, 2), chosen.flatten())
                chosen[i].addAll(more)
                gap -= more.size
            }
        }
        val ideas = chosen.flatten().sortedWith(compareBy({ it.passage.block }, { it.passage.start })).take(IdeaPicker.MAX_IDEAS)
        return Selection(ideas, modelFailed)
    }
}
