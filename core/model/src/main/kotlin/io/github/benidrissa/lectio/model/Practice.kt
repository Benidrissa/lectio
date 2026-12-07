package io.github.benidrissa.lectio.model

import kotlinx.coroutines.flow.Flow

enum class QuestionKind { CONCEPTUAL, FACTUAL, COMPARISON, CLOZE }

/** Who wrote a question or judged a recall. The interface always says which. */
enum class AiEngineKind {
    /** Built-in rules, no model: always there, offline. */
    RULES,

    /** An open model running on the phone. */
    LOCAL_MODEL,

    /** A cloud model, only with the person's explicit agreement. */
    CLOUD,
}

enum class AnswerMode { TYPED, DICTATED, MENTAL }

/**
 * A pre-question, always tied to the passage that answers it. A question whose passage cannot be found in the text is never stored.
 */
data class Question(
    val id: Long = 0,
    val documentId: String,
    val section: Int,
    val kind: QuestionKind,
    val origin: AiEngineKind,
    val text: String,
    val answer: String,
    /** Where the answer is in the document. */
    val passage: Passage,
    /** The words of the passage, as found in the text. */
    val quote: String,
    /** What the person guessed before reading, or null when they have not answered or thought it through in their head. */
    val guess: String? = null,
    val guessMode: AnswerMode? = null,
    val guessedAt: Long? = null,
    /** True once the answer has been shown, after the reading. */
    val revealed: Boolean = false,
    /** The person's own judgement of their guess, once the answer is shown. */
    val guessWasRight: Boolean? = null,
    /** "Question incorrecte": reported by the person, kept out of the reviews. */
    val flagged: Boolean = false,
    val createdAt: Long = 0,
)

/** Storage of questions. Implemented in `:core:data`. */
interface QuestionStore {
    fun observe(documentId: String): Flow<List<Question>>

    suspend fun list(documentId: String): List<Question>

    suspend fun get(id: Long): Question?

    /** Stores new questions and returns them with their ids. */
    suspend fun insert(questions: List<Question>): List<Question>

    suspend fun update(question: Question)

    suspend fun deleteForDocument(documentId: String)
}

sealed interface GenerationProgress {
    data class Working(val sectionsDone: Int, val sectionsTotal: Int, val engine: AiEngineKind) : GenerationProgress

    /** [rejected] counts questions thrown away because their source passage was not found. */
    data class Done(val created: Int, val rejected: Int, val engine: AiEngineKind) : GenerationProgress

    data class Failed(val reason: String) : GenerationProgress
}

/**
 * Module B: provided pre-questions. Implemented in `:core:quiz` over [QuestionStore], [DocumentRepository] and [LlmClient].
 * Falls back to the built-in rules when no model is ready, so it always works offline.
 */
interface QuestionService {
    fun observe(documentId: String): Flow<List<Question>>

    /** Which engine would write the questions now. */
    suspend fun engine(): AiEngineKind

    /**
     * Writes questions for [documentId], a few for each section (conceptual and factual, asking for comparisons), checks that each
     * passage exists, and stores them. [focus] limits them to the summing-up sections. Questions already stored are kept: calling this
     * again adds nothing for sections that already have some.
     */
    fun generate(documentId: String, focus: PlanFocus = PlanFocus.WHOLE_DOCUMENT, maxQuestions: Int = 12): Flow<GenerationProgress>

    /**
     * Like [generate], for the part of the document that [plan] covers ([ReadingPlan.firstBlock]..[ReadingPlan.lastBlock]) and its
     * [ReadingPlan.focus]. Implementations write questions only on that part; this default ignores the part.
     */
    fun generate(documentId: String, plan: ReadingPlan, maxQuestions: Int): Flow<GenerationProgress> =
        generate(documentId, plan.focus, maxQuestions)

    suspend fun saveGuess(questionId: Long, guess: String?, mode: AnswerMode)

    /** Marks the answers of the document as shown. */
    suspend fun revealAll(documentId: String)

    suspend fun judgeGuess(questionId: Long, wasRight: Boolean)

    /** "Question incorrecte". Also removes its review card. */
    suspend fun flag(questionId: Long)
}

/** One main idea of the document and whether the person's recall holds it. */
data class RecallIdea(
    val text: String,
    val passage: Passage,
    /** Green when true, orange when false. */
    val found: Boolean,
)

data class RecallResult(
    val id: Long = 0,
    val documentId: String,
    val sessionId: Long? = null,
    /** What the person wrote or dictated. */
    val text: String,
    val mode: AnswerMode,
    val ideas: List<RecallIdea>,
    /** Who compared: a model, or the keyword rules (then the interface says the comparison is approximate). */
    val engine: AiEngineKind,
    val createdAt: Long = 0,
)

/** Storage of recalls. Implemented in `:core:data`. */
interface RecallStore {
    fun observe(documentId: String): Flow<List<RecallResult>>

    suspend fun insert(result: RecallResult): RecallResult

    suspend fun latest(documentId: String): RecallResult?
}

/** Module C: free recall, then comparison with the main ideas of the text. Implemented in `:core:quiz`. */
interface RecallService {
    fun observe(documentId: String): Flow<List<RecallResult>>

    /** Compares [text] with the main ideas of the document (limited by [focus]), stores the result and returns it. */
    suspend fun compare(
        documentId: String,
        sessionId: Long?,
        text: String,
        mode: AnswerMode,
        focus: PlanFocus = PlanFocus.WHOLE_DOCUMENT,
    ): RecallResult

    /**
     * Like [compare], against the main ideas of the part of the document that [plan] covers only. Implementations limit the ideas
     * to that part; this default ignores the part.
     */
    suspend fun compare(documentId: String, sessionId: Long?, text: String, mode: AnswerMode, plan: ReadingPlan): RecallResult =
        compare(documentId, sessionId, text, mode, plan.focus)
}

enum class ReviewGrade { FORGOT, GOOD, EASY }

/** A review card. Cards come from verified pre-questions, never from questions the person made up. */
data class ReviewCard(
    val id: Long = 0,
    val questionId: Long,
    val documentId: String,
    val documentTitle: String,
    val question: String,
    val answer: String,
    val quote: String,
    val passage: Passage,
    val dueAt: Long,
    /** Position in the ladder of intervals: 0 is D+1, 1 is D+7, 2 is D+30, then longer. */
    val step: Int = 0,
    val reviews: Int = 0,
    val lapses: Int = 0,
    val lastReviewedAt: Long? = null,
)

/**
 * Spaced reviews at D+1, D+7 and D+30, adjusted by successes: a success climbs the ladder, a miss goes back to D+1.
 * The intervals are common practice, not figures from a study: the interface marks them as indicative.
 */
object ReviewScheduler {
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private val ladderDays = intArrayOf(1, 7, 30, 75, 180, 365)

    fun intervalDays(step: Int): Int = ladderDays[step.coerceIn(0, ladderDays.lastIndex)]

    /** When a new card is first due: the day after. */
    fun firstDue(now: Long): Long = now + DAY_MS * intervalDays(0)

    /** The card after a review graded [grade] at [now]. */
    fun next(card: ReviewCard, grade: ReviewGrade, now: Long): ReviewCard {
        val step =
            when (grade) {
                ReviewGrade.FORGOT -> 0
                ReviewGrade.GOOD -> card.step + 1
                ReviewGrade.EASY -> card.step + 2
            }.coerceIn(0, ladderDays.lastIndex)
        return card.copy(
            step = step,
            dueAt = now + DAY_MS * intervalDays(step),
            reviews = card.reviews + 1,
            lapses = card.lapses + if (grade == ReviewGrade.FORGOT) 1 else 0,
            lastReviewedAt = now,
        )
    }
}

/** Review cards and their schedule. Implemented in `:core:data` with [ReviewScheduler]. */
interface ReviewRepository {
    fun observeAll(): Flow<List<ReviewCard>>

    /** Cards due at [now] or before, oldest first. */
    suspend fun due(now: Long): List<ReviewCard>

    suspend fun dueCount(now: Long): Int

    /** Makes cards for the verified, unflagged questions of the document that have none yet. Returns how many were made. */
    suspend fun createForDocument(documentId: String, now: Long): Int

    suspend fun review(cardId: Long, grade: ReviewGrade, now: Long)

    suspend fun remove(cardId: Long)

    /** When the next card falls due, or null without cards. */
    suspend fun nextDueAt(): Long?
}

/** Reading sessions. Implemented in `:core:data`. */
interface SessionRepository {
    fun observeAll(): Flow<List<SessionRecord>>

    suspend fun history(): List<SessionRecord>

    suspend fun get(id: Long): SessionRecord?

    /** The session of the document that is not finished yet, if any. */
    suspend fun unfinished(documentId: String): SessionRecord?

    suspend fun start(documentId: String, docType: DocType, goal: Goal, minutes: Int, plan: ReadingPlan, ruleId: String?): SessionRecord

    suspend fun addActiveSeconds(id: Long, seconds: Int)

    suspend fun finish(id: Long)

    suspend fun rate(id: Long, rating: SessionRating)

    suspend fun setQuiz(id: Long, correct: Int, total: Int)

    suspend fun setRecall(id: Long, found: Int, total: Int)
}
