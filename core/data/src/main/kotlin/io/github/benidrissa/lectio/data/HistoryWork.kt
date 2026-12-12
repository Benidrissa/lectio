package io.github.benidrissa.lectio.data

import androidx.room.withTransaction
import io.github.benidrissa.lectio.data.db.LectioDatabase
import io.github.benidrissa.lectio.data.db.QuestionEntity
import io.github.benidrissa.lectio.data.db.RecallEntity
import io.github.benidrissa.lectio.data.db.ReviewCardEntity
import io.github.benidrissa.lectio.data.db.ReviewLogEntity
import io.github.benidrissa.lectio.data.db.SessionEntity
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.WorkMerge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File

/** A review card as it travels: where it is on its calendar. What it asks is its question's. */
@Serializable
internal data class TravellingCard(
    val dueAt: Long = 0,
    val step: Int = 0,
    val reviews: Int = 0,
    val lapses: Int = 0,
    val lastReviewedAt: Long? = null,
)

/**
 * A question the person did something with, and what they did: their guess before reading, the answer shown, their own judgement
 * of the guess, « Question incorrecte », and its review card. The question itself is there in full, whoever wrote it, so that a
 * device that never had it can show it as the person saw it.
 */
@Serializable
internal data class TravellingAnswer(
    val section: Int = 0,
    val kind: String = "",
    val origin: String = "",
    val text: String = "",
    val answer: String = "",
    val block: Int = 0,
    val start: Int = 0,
    val end: Int = 0,
    val quote: String = "",
    val createdAt: Long = 0,
    val flagged: Boolean = false,
    val guess: String? = null,
    val guessMode: String? = null,
    val guessedAt: Long? = null,
    val revealed: Boolean = false,
    val guessWasRight: Boolean? = null,
    val card: TravellingCard? = null,
)

/** One line of the review log: a card was reviewed at that moment, with that result. */
@Serializable
internal data class TravellingReview(val at: Long = 0, val grade: String = "")

/** A reading session that is over. The moment it started is what names it, on every device. */
@Serializable
internal data class TravellingSession(
    val startedAt: Long = 0,
    val endedAt: Long = 0,
    val docType: String = "",
    val goal: String = "",
    val minutes: Int = 0,
    /** The plan of the session, as JSON, exactly as the device that ran it keeps it. */
    val plan: String = "",
    val ruleId: String? = null,
    val activeSeconds: Int = 0,
    val rating: String? = null,
    val quizCorrect: Int? = null,
    val quizTotal: Int? = null,
    val recallFound: Int? = null,
    val recallTotal: Int? = null,
)

/** A free recall: what the person wrote, and the ideas of the text it was compared with. */
@Serializable
internal data class TravellingRecall(
    val createdAt: Long = 0,
    val text: String = "",
    val mode: String = "",
    val engine: String = "",
    val ideas: List<IdeaRow> = emptyList(),
    /** When the session it was written in started (see [TravellingSession]); null outside a session. */
    val session: Long? = null,
)

@Serializable
internal data class TravellingHistory(
    val v: Int = 1,
    val questions: List<TravellingAnswer> = emptyList(),
    val reviews: List<TravellingReview> = emptyList(),
    val sessions: List<TravellingSession> = emptyList(),
    val recalls: List<TravellingRecall> = emptyList(),
)

/**
 * What the person did with each document, as the synchronisation carries it from device to device: their answers to the
 * questions, their review cards and where each is on its calendar, the log of their reviews, their finished sessions and their
 * free recalls. With it, a card reviewed on the phone is not asked again on the tablet the same evening, and the figures of the
 * progress screen are the same everywhere.
 *
 * Nothing here has an id that means anything on another device, so everything is named by what it is: a question by its section
 * and its words, a session by the moment it started, a recall by its moment and its text, a review by its moment and its result.
 *
 * Merging only adds, and two devices always end with the same thing, whichever of them merges first:
 * - a question the other device has and this one lacks is added, with what the person did with it;
 * - of two guesses at the same question, the later one stays; an answer shown on one device is shown on both; « Question
 *   incorrecte » said on one holds on both, and takes the card away on both;
 * - of two states of the same card, the one reviewed last gives the calendar (step and due date); the counts of reviews and of
 *   misses are the larger of the two;
 * - reviews, sessions and recalls are added to those already there, never replaced.
 *
 * What cannot be kept apart from its device stays there: a session that is not finished, and a card whose question is gone.
 */
internal class HistoryWork(
    private val database: LectioDatabase,
    private val clock: Clock,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : DocumentWork {
    override val name: String = "history"

    override suspend fun stamp(documentId: String): String {
        val answers = database.questions().answered(documentId)
        val cards = database.reviews().cardStamp(documentId)
        val log = database.reviews().logStamp(documentId)
        val sessions = database.sessions().stamp(documentId)
        val recalls = database.recalls().stamp(documentId)
        if (answers.count + cards.count + log.count + sessions.count + recalls.count == 0) return ""
        return listOf<Number?>(
            answers.count, answers.guessed, answers.letters, answers.revealed, answers.judged, answers.flagged,
            cards.count, cards.due, cards.steps, cards.reviews, cards.lapses, cards.reviewed,
            log.count, log.times,
            sessions.count, sessions.ended, sessions.active, sessions.ratings, sessions.quiz, sessions.recall,
            recalls.count, recalls.times, recalls.linked,
        ).joinToString(":") { (it ?: 0).toString() }
    }

    override suspend fun export(documentId: String, directory: File) {
        val held =
            database.withTransaction {
                val document = database.documents().get(documentId) ?: return@withTransaction null
                held(documentId, document.blockCount, clock() + ONE_DAY_MS)
            } ?: return
        if (held.isEmpty) return
        val history =
            TravellingHistory(
                questions = held.answers.values.toList(),
                reviews = held.reviews.sortedWith(REVIEW_ORDER),
                sessions = held.sessions.values.sortedBy { it.startedAt },
                recalls = held.recalls.values.sortedWith(RECALL_ORDER),
            )
        withContext(io) { File(directory, FILE).writeText(LectioJson.encodeToString(TravellingHistory.serializer(), history)) }
    }

    override suspend fun merge(documentId: String, directory: File): WorkMerge {
        val claimed = withContext(io) { foreign(File(directory, FILE)) }
        return database.withTransaction {
            // A document that is gone takes nothing, and nothing is kept for it.
            val document = database.documents().get(documentId) ?: return@withTransaction WorkMerge()
            val horizon = clock() + ONE_DAY_MS
            val theirs = claimed.believed(document.blockCount, horizon)
            var took = false
            if (takeAnswers(documentId, document.title, theirs.answers, horizon)) took = true
            if (takeReviews(documentId, theirs.reviews)) took = true
            if (takeSessions(documentId, theirs.sessions)) took = true
            if (takeRecalls(documentId, theirs.recalls)) took = true

            // What this device would send now, against what the folder holds: only that makes it worth sending. A row this device
            // keeps and would not send (see [held]) is never a reason, or two devices would send their archive to each other for ever.
            val mine = held(documentId, document.blockCount, horizon)
            val ahead =
                mine.answers.any { (key, answer) -> theirs.answers[key]?.let { it.marks() != answer.marks() } ?: true } ||
                    mine.reviews.any { it !in theirs.reviews } ||
                    mine.sessions.any { (start, session) -> theirs.sessions[start]?.let { it.figures() != session.figures() } ?: true } ||
                    mine.recalls.any { (key, recall) -> theirs.recalls[key].let { it == null || (recall.session != null && it.session == null) } }
            WorkMerge(took, ahead)
        }
    }

    // ---- Questions, answers and cards ----------------------------------------------------------------------------------------

    private suspend fun takeAnswers(documentId: String, title: String, theirs: Map<AnswerKey, TravellingAnswer>, horizon: Long): Boolean {
        if (theirs.isEmpty()) return false
        val questions = database.questions()
        val reviews = database.reviews()
        val rows = LinkedHashMap<AnswerKey, QuestionEntity>()
        for (row in questions.list(documentId)) rows.putIfAbsent(AnswerKey(row.section, row.text), row)
        val cards = HashMap<Long, ReviewCardEntity>()
        for (card in reviews.cardsOf(documentId)) cards.putIfAbsent(card.questionId, card)
        var took = false
        for ((key, there) in theirs) {
            val row = rows[key]
            if (row == null) {
                // A question this device never had: it arrives as the person left it on the other one.
                val marks = there.marks()
                val id = questions.insert(there.toRow(documentId, marks))
                if (marks.card != null) reviews.insert(cardOf(id, documentId, title, there.text, there.answer, there.quote, there.block, there.start, there.end, marks.card))
                took = true
                continue
            }
            val card = cards[row.id]
            // What this device holds is believed too, except a part whose date is still to come (a clock that was wrong one
            // day): that part is not weighed against the other device's. It is replaced when the other device has one, and
            // left as it is when it has none: a wrong clock is no reason to lose an answer.
            val actual = answerOf(row, card)
            val merged = join(actual.believed(horizon).marks(), there.marks())
            val guessed = merged.guess != null || merged.guessMode != null || merged.guessedAt != null || merged.guessWasRight != null
            val keep = !actual.guessBelievable(horizon) && !guessed
            val wanted =
                row.copy(
                    flagged = merged.flagged,
                    guess = if (keep) row.guess else merged.guess,
                    guessMode = if (keep) row.guessMode else merged.guessMode,
                    guessedAt = if (keep) row.guessedAt else merged.guessedAt,
                    revealed = merged.revealed,
                    guessWasRight = if (keep) row.guessWasRight else merged.guessWasRight,
                )
            if (wanted != row) {
                questions.update(wanted)
                took = true
            }
            if (merged.flagged) {
                // Reported on one device: the question keeps no card anywhere.
                if (card != null) {
                    reviews.deleteForQuestion(row.id)
                    took = true
                }
            } else if (merged.card != null) {
                if (card == null) {
                    reviews.insert(cardOf(row.id, documentId, title, row.text, row.answer, row.quote, row.passageBlock, row.passageStart, row.passageEnd, merged.card))
                    took = true
                } else {
                    val moved =
                        card.copy(
                            dueAt = merged.card.dueAt,
                            step = merged.card.step,
                            reviews = merged.card.reviews,
                            lapses = merged.card.lapses,
                            lastReviewedAt = merged.card.lastReviewedAt,
                        )
                    if (moved != card) {
                        reviews.update(moved)
                        took = true
                    }
                }
            }
        }
        return took
    }

    private fun cardOf(
        questionId: Long,
        documentId: String,
        title: String,
        question: String,
        answer: String,
        quote: String,
        block: Int,
        start: Int,
        end: Int,
        card: TravellingCard,
    ): ReviewCardEntity =
        ReviewCardEntity(
            questionId = questionId,
            documentId = documentId,
            documentTitle = title,
            question = question,
            answer = answer,
            quote = quote,
            passageBlock = block,
            passageStart = start,
            passageEnd = end,
            dueAt = card.dueAt,
            step = card.step,
            reviews = card.reviews,
            lapses = card.lapses,
            lastReviewedAt = card.lastReviewedAt,
        )

    /** The row and its card as they travel. Everything is put in one form, so that two devices that hold the same thing say the same thing. */
    private fun answerOf(row: QuestionEntity, card: ReviewCardEntity?): TravellingAnswer =
        TravellingAnswer(
            section = row.section,
            kind = row.kind,
            origin = row.origin,
            text = row.text,
            answer = row.answer,
            block = row.passageBlock,
            start = row.passageStart,
            end = row.passageEnd,
            quote = row.quote,
            createdAt = row.createdAt,
            flagged = row.flagged,
            guess = row.guess,
            guessMode = row.guessMode,
            guessedAt = row.guessedAt,
            revealed = row.revealed,
            guessWasRight = row.guessWasRight,
            card = card?.let { TravellingCard(it.dueAt, it.step, it.reviews, it.lapses, it.lastReviewedAt) },
        ).tidy()

    private fun TravellingAnswer.tidy(): TravellingAnswer =
        copy(
            guess = guess?.takeIf { it.isNotEmpty() },
            guessMode = guessMode?.takeIf { name -> AnswerMode.entries.any { it.name == name } },
            guessedAt = guessedAt?.takeIf { it > 0 },
            // A reported question has no card: one that is still there was not removed yet, and is not sent.
            card = card?.takeIf { !flagged }?.let { it.copy(lastReviewedAt = it.lastReviewedAt?.takeIf { at -> at > 0 }) },
        )

    private fun TravellingAnswer.marks(): Marks = Marks(flagged, guess, guessMode, guessedAt, revealed, guessWasRight, card)

    private fun TravellingAnswer.toRow(documentId: String, marks: Marks): QuestionEntity =
        QuestionEntity(
            documentId = documentId,
            section = section,
            kind = kind,
            origin = origin,
            text = text,
            answer = answer,
            passageBlock = block,
            passageStart = start,
            passageEnd = end,
            quote = quote,
            guess = marks.guess,
            guessMode = marks.guessMode,
            guessedAt = marks.guessedAt,
            revealed = marks.revealed,
            guessWasRight = marks.guessWasRight,
            flagged = marks.flagged,
            createdAt = createdAt,
        )

    private fun TravellingAnswer.makesSense(blockCount: Int): Boolean =
        section in 0..MAX_INDEX && block in 0 until blockCount && start >= 0 && end >= start && end - start <= MAX_TEXT &&
            text.isNotBlank() && text.length <= MAX_TEXT && answer.length <= MAX_TEXT && quote.length <= MAX_TEXT &&
            AiEngineKind.entries.any { it.name == origin } && QuestionKind.entries.any { it.name == kind } && createdAt >= 0 &&
            (guess?.length ?: 0) <= MAX_TEXT &&
            (card == null || (card.dueAt >= 0 && card.step in 0..MAX_STEP && card.reviews in 0..MAX_COUNT && card.lapses in 0..MAX_COUNT))

    /**
     * A date that is still to come was not written by a clock that was right: believed, it would win over every later one, for
     * ever. Only the part that carries it is left out: a guess dated tomorrow says nothing against the card of the same question.
     */
    private fun TravellingAnswer.guessBelievable(horizon: Long): Boolean = (guessedAt ?: 0) <= horizon

    private fun TravellingCard.believable(horizon: Long): Boolean = (lastReviewedAt ?: 0) <= horizon && dueAt <= horizon + FARTHEST_DUE_MS

    /** The answer without the parts of it that cannot be believed. */
    private fun TravellingAnswer.believed(horizon: Long): TravellingAnswer {
        val guessed = guessBelievable(horizon)
        return copy(
            guess = guess.takeIf { guessed },
            guessMode = guessMode.takeIf { guessed },
            guessedAt = guessedAt.takeIf { guessed },
            guessWasRight = guessWasRight.takeIf { guessed },
            card = card?.takeIf { it.believable(horizon) },
        )
    }

    /** Of two versions of what the person did with a question, the one both devices end with. */
    private fun join(a: Marks, b: Marks): Marks {
        val flagged = a.flagged || b.flagged
        val guess = maxOf(a, b, GUESS_ORDER)
        return Marks(
            flagged = flagged,
            guess = guess.guess,
            guessMode = guess.guessMode,
            guessedAt = guess.guessedAt,
            revealed = a.revealed || b.revealed,
            guessWasRight = guess.guessWasRight,
            card = if (flagged) null else join(a.card, b.card),
        )
    }

    private fun join(a: TravellingCard?, b: TravellingCard?): TravellingCard? {
        if (a == null) return b
        if (b == null) return a
        // The review made last is the one the calendar follows; how many reviews there were is not lost with the other.
        val last = maxOf(a, b, CALENDAR_ORDER)
        return TravellingCard(last.dueAt, last.step, maxOf(a.reviews, b.reviews), maxOf(a.lapses, b.lapses), last.lastReviewedAt)
    }

    // ---- The review log ------------------------------------------------------------------------------------------------------

    private suspend fun takeReviews(documentId: String, theirs: Set<TravellingReview>): Boolean {
        if (theirs.isEmpty()) return false
        val known = database.reviews().logOf(documentId).mapTo(HashSet()) { TravellingReview(it.reviewedAt, it.grade) }
        var took = false
        for (review in theirs.sortedWith(REVIEW_ORDER)) {
            // Two reviews at the same millisecond with the same result are one line: the person cannot do that with their hands.
            if (!known.add(review)) continue
            // Which card it was is not said: nothing reads it, and the card has another number here anyway.
            database.reviews().insertLog(ReviewLogEntity(cardId = 0, documentId = documentId, grade = review.grade, reviewedAt = review.at))
            took = true
        }
        return took
    }

    // ---- Sessions ------------------------------------------------------------------------------------------------------------

    private suspend fun takeSessions(documentId: String, theirs: Map<Long, TravellingSession>): Boolean {
        if (theirs.isEmpty()) return false
        val dao = database.sessions()
        val rows = HashMap<Long, SessionEntity>()
        for (row in dao.ofDocument(documentId)) rows.putIfAbsent(row.startedAt, row)
        var took = false
        for ((start, there) in theirs.toSortedMap()) {
            val row = rows[start]
            if (row == null) {
                dao.insert(
                    SessionEntity(
                        documentId = documentId,
                        docType = there.docType,
                        goal = there.goal,
                        minutes = there.minutes,
                        plan = there.plan,
                        ruleId = there.ruleId,
                        startedAt = there.startedAt,
                        endedAt = there.endedAt,
                        activeSeconds = there.activeSeconds,
                        rating = there.rating,
                        quizCorrect = there.quizCorrect,
                        quizTotal = there.quizTotal,
                        recallFound = there.recallFound,
                        recallTotal = there.recallTotal,
                    ),
                )
                took = true
                continue
            }
            // The same session, known on both sides: what it is does not change; its figures are the fuller of the two.
            val merged = join(sessionOf(row), there)
            val wanted =
                row.copy(
                    endedAt = merged.endedAt.takeIf { it > 0 },
                    activeSeconds = merged.activeSeconds,
                    rating = merged.rating,
                    quizCorrect = merged.quizCorrect,
                    quizTotal = merged.quizTotal,
                    recallFound = merged.recallFound,
                    recallTotal = merged.recallTotal,
                )
            if (wanted != row) {
                dao.update(wanted)
                took = true
            }
        }
        return took
    }

    private fun sessionOf(row: SessionEntity): TravellingSession =
        TravellingSession(
            startedAt = row.startedAt,
            endedAt = row.endedAt ?: 0,
            docType = row.docType,
            goal = row.goal,
            minutes = row.minutes,
            plan = row.plan,
            ruleId = row.ruleId,
            activeSeconds = row.activeSeconds,
            rating = row.rating?.takeIf { name -> SessionRating.entries.any { it.name == name } },
            quizCorrect = row.quizCorrect,
            quizTotal = row.quizTotal,
            recallFound = row.recallFound,
            recallTotal = row.recallTotal,
        )

    private fun TravellingSession.figures(): List<Any?> = listOf(endedAt, activeSeconds, rating, quizCorrect, quizTotal, recallFound, recallTotal)

    private fun join(a: TravellingSession, b: TravellingSession): TravellingSession {
        val quiz = maxOf(a.quizTotal to a.quizCorrect, b.quizTotal to b.quizCorrect, FIGURES_ORDER)
        val recall = maxOf(a.recallTotal to a.recallFound, b.recallTotal to b.recallFound, FIGURES_ORDER)
        return a.copy(
            endedAt = maxOf(a.endedAt, b.endedAt),
            activeSeconds = maxOf(a.activeSeconds, b.activeSeconds),
            // Rated on one device only: that rating. Rated differently on two, which the screens hardly allow: the same one on both.
            rating = listOfNotNull(a.rating, b.rating).maxOrNull(),
            quizTotal = quiz.first,
            quizCorrect = quiz.second,
            recallTotal = recall.first,
            recallFound = recall.second,
        )
    }

    private fun TravellingSession.makesSense(horizon: Long): Boolean =
        startedAt in 1..horizon && endedAt in startedAt..horizon && DocType.entries.any { it.name == docType } &&
            Goal.entries.any { it.name == goal } && minutes in 0..MAX_COUNT && activeSeconds in 0..MAX_SECONDS &&
            plan.length <= MAX_TEXT && readable(plan) && (ruleId?.length ?: 0) <= MAX_NAME &&
            (rating == null || SessionRating.entries.any { it.name == rating }) &&
            listOf(quizCorrect, quizTotal, recallFound, recallTotal).all { it == null || it in 0..MAX_COUNT }

    private fun readable(plan: String): Boolean =
        try {
            LectioJson.decodeFromString(ReadingPlan.serializer(), plan)
            true
        } catch (_: Exception) {
            false
        }

    // ---- Recalls -------------------------------------------------------------------------------------------------------------

    private suspend fun takeRecalls(documentId: String, theirs: Map<RecallKey, TravellingRecall>): Boolean {
        if (theirs.isEmpty()) return false
        val dao = database.recalls()
        // Read after the sessions were taken: a recall that arrives with its session is tied to it at once.
        val sessions = HashMap<Long, Long>()
        for (row in database.sessions().ofDocument(documentId)) sessions.putIfAbsent(row.startedAt, row.id)
        val rows = HashMap<RecallKey, RecallEntity>()
        for (row in dao.ofDocument(documentId)) rows.putIfAbsent(RecallKey(row.createdAt, row.text), row)
        var took = false
        for (there in theirs.values.sortedWith(RECALL_ORDER)) {
            val session = there.session?.let { sessions[it] }
            val row = rows[RecallKey(there.createdAt, there.text)]
            if (row == null) {
                dao.insert(
                    RecallEntity(
                        documentId = documentId,
                        sessionId = session,
                        text = there.text,
                        mode = there.mode,
                        ideas = LectioJson.encodeToString(IDEAS, there.ideas),
                        // Counted here, not read from the file: the figures of the progress screen are sums of these.
                        ideasFound = there.ideas.count { it.found },
                        ideasTotal = there.ideas.size,
                        engine = there.engine,
                        createdAt = there.createdAt,
                    ),
                )
                took = true
            } else if (row.sessionId == null && session != null) {
                // Its session arrived after it: counted alone until now, it is counted with its session from now on.
                dao.setSession(row.id, session)
                took = true
            }
        }
        return took
    }

    private fun TravellingRecall.makesSense(blockCount: Int, horizon: Long): Boolean =
        createdAt in 1..horizon && text.length <= MAX_RECALL_TEXT && AnswerMode.entries.any { it.name == mode } &&
            AiEngineKind.entries.any { it.name == engine } && ideas.size <= MAX_IDEAS && (session == null || session > 0) &&
            ideas.all { it.text.length <= MAX_TEXT && it.passage.block in 0 until blockCount && it.passage.start >= 0 && it.passage.end >= it.passage.start }

    // ---- What this device holds, and what a folder claims ---------------------------------------------------------------------

    /**
     * What this device sends for the document: only what another device would take (see [Claimed.believed]), which is also the
     * only thing it can be "ahead" with.
     */
    private suspend fun held(documentId: String, blockCount: Int, horizon: Long): Held {
        val cards = HashMap<Long, ReviewCardEntity>()
        for (card in database.reviews().cardsOf(documentId)) cards.putIfAbsent(card.questionId, card)
        // Of two rows that say the same words about the same section, the older is the question: the one a merge writes to.
        val rows = LinkedHashMap<AnswerKey, QuestionEntity>()
        for (row in database.questions().list(documentId)) rows.putIfAbsent(AnswerKey(row.section, row.text), row)
        val answers = rows.values.map { answerOf(it, cards[it.id]) }
        val log = database.reviews().logOf(documentId).map { TravellingReview(it.reviewedAt, it.grade) }
        val sessionRows = database.sessions().ofDocument(documentId)
        val starts = sessionRows.associate { it.id to it.startedAt }
        // The same for two sessions that say the same start, and for two recalls that say the same moment and the same words.
        val firstSessions = LinkedHashMap<Long, SessionEntity>()
        for (row in sessionRows) firstSessions.putIfAbsent(row.startedAt, row)
        val sessions = firstSessions.values.filter { it.endedAt != null }.map { sessionOf(it) }
        val firstRecalls = LinkedHashMap<RecallKey, RecallEntity>()
        for (row in database.recalls().ofDocument(documentId)) firstRecalls.putIfAbsent(RecallKey(row.createdAt, row.text), row)
        val recalls =
            firstRecalls.values.map { row ->
                TravellingRecall(row.createdAt, row.text, row.mode, row.engine, decodeIdeas(row.ideas).map { IdeaRow(it.text, it.passage, it.found) }, row.sessionId?.let { starts[it] })
            }
        return Claimed(answers, log, sessions, recalls).believed(blockCount, horizon)
    }

    /** What a file says, or what the rows of this device say, before any of it is believed. */
    private inner class Claimed(
        val answers: List<TravellingAnswer>,
        val reviews: List<TravellingReview>,
        val sessions: List<TravellingSession>,
        val recalls: List<TravellingRecall>,
    ) {
        /**
         * What of it makes sense for a text of [blockCount] blocks, in the order and within the bounds every device uses: the same
         * things are kept whoever does the sorting, which is what lets two devices agree.
         */
        fun believed(blockCount: Int, horizon: Long): Held {
            val perSection = HashMap<Int, Int>()
            val kept = LinkedHashMap<AnswerKey, TravellingAnswer>()
            answers.asSequence()
                .map { it.tidy().believed(horizon) }
                .filter { it.makesSense(blockCount) && it.marks().any }
                .sortedWith(ANSWER_ORDER)
                .filter { perSection.merge(it.section, 1, Int::plus)!! <= MAX_PER_SECTION }
                .take(MAX_QUESTIONS)
                .forEach { kept.putIfAbsent(AnswerKey(it.section, it.text), it) }
            val grades = ReviewGrade.entries.mapTo(HashSet()) { it.name }
            val log = reviews.asSequence().filter { it.at in 1..horizon && it.grade in grades }.sortedWith(REVIEW_ORDER).take(MAX_REVIEWS).toSet()
            val over = LinkedHashMap<Long, TravellingSession>()
            sessions.asSequence()
                .filter { it.makesSense(horizon) }
                .sortedWith(SESSION_ORDER)
                .take(MAX_SESSIONS)
                .forEach { over.putIfAbsent(it.startedAt, it) }
            val written = LinkedHashMap<RecallKey, TravellingRecall>()
            recalls.asSequence()
                .filter { it.makesSense(blockCount, horizon) }
                .sortedWith(RECALL_ORDER)
                .take(MAX_RECALLS)
                .forEach { written.putIfAbsent(RecallKey(it.createdAt, it.text), it) }
            return Held(kept, log, over, written)
        }
    }

    private class Held(
        val answers: Map<AnswerKey, TravellingAnswer>,
        val reviews: Set<TravellingReview>,
        val sessions: Map<Long, TravellingSession>,
        val recalls: Map<RecallKey, TravellingRecall>,
    ) {
        val isEmpty: Boolean get() = answers.isEmpty() && reviews.isEmpty() && sessions.isEmpty() && recalls.isEmpty()
    }

    /** What another device keeps, as its file says it. An entry that cannot be read is left out alone; the others stay. */
    private fun foreign(file: File): Claimed =
        try {
            if (!file.isFile || file.length() > MAX_BYTES) {
                Claimed(emptyList(), emptyList(), emptyList(), emptyList())
            } else {
                val root = LectioJson.parseToJsonElement(file.readText()).jsonObject
                Claimed(
                    entries(root, "questions", TravellingAnswer.serializer()),
                    entries(root, "reviews", TravellingReview.serializer()),
                    entries(root, "sessions", TravellingSession.serializer()),
                    entries(root, "recalls", TravellingRecall.serializer()),
                )
            }
        } catch (_: Exception) {
            Claimed(emptyList(), emptyList(), emptyList(), emptyList())
        }

    private fun <T> entries(root: JsonObject, name: String, serializer: KSerializer<T>): List<T> =
        ((root[name] as? JsonArray) ?: JsonArray(emptyList()))
            .asSequence()
            // A file of millions of entries is not read to its end.
            .take(MAX_ENTRIES)
            .mapNotNull { element ->
                try {
                    LectioJson.decodeFromJsonElement(serializer, element)
                } catch (_: Exception) {
                    null
                }
            }
            .toList()

    /** The same question on two devices: the same words about the same section (as for the questions an AI wrote, see `QuestionWork`). */
    private data class AnswerKey(val section: Int, val text: String)

    private data class RecallKey(val createdAt: Long, val text: String)

    /** What the person did with one question: the part of a [TravellingAnswer] that two devices can each have changed. */
    private data class Marks(
        val flagged: Boolean = false,
        val guess: String? = null,
        val guessMode: String? = null,
        val guessedAt: Long? = null,
        val revealed: Boolean = false,
        val guessWasRight: Boolean? = null,
        val card: TravellingCard? = null,
    ) {
        val any: Boolean get() = flagged || guess != null || guessMode != null || guessedAt != null || revealed || guessWasRight != null || card != null
    }

    private companion object {
        const val FILE = "history.json"

        val IDEAS = kotlinx.serialization.builtins.ListSerializer(IdeaRow.serializer())

        /** The orders things are written, added and counted in: the same on every device. */
        val ANSWER_ORDER: Comparator<TravellingAnswer> =
            compareBy<TravellingAnswer>({ it.section }, { it.block }, { it.start }, { it.createdAt }, { it.text })
        val REVIEW_ORDER: Comparator<TravellingReview> = compareByDescending<TravellingReview> { it.at }.thenBy { it.grade }
        val SESSION_ORDER: Comparator<TravellingSession> = compareByDescending<TravellingSession> { it.startedAt }.thenByDescending { it.endedAt }
        val RECALL_ORDER: Comparator<TravellingRecall> = compareByDescending<TravellingRecall> { it.createdAt }.thenBy { it.text }

        /** The later guess; of two that say the same moment, the one that was judged. */
        val GUESS_ORDER: Comparator<Marks> =
            compareBy<Marks>(
                { it.guessedAt ?: 0L },
                { when (it.guessWasRight) { null -> 0; false -> 1; true -> 2 } },
                { it.guess.orEmpty() },
                { it.guessMode.orEmpty() },
            )

        /** The card reviewed last; of two that say the same moment, the one that is due later. */
        val CALENDAR_ORDER: Comparator<TravellingCard> = compareBy<TravellingCard>({ it.lastReviewedAt ?: 0L }, { it.dueAt }, { it.step })

        /** Figures of a session as (out of, right): the fuller count, then the better one. */
        val FIGURES_ORDER: Comparator<Pair<Int?, Int?>> = compareBy<Pair<Int?, Int?>>({ it.first ?: -1 }, { it.second ?: -1 })

        const val ONE_DAY_MS = 24L * 60 * 60 * 1000

        /** The longest interval of the calendar is a year: a card due later than two from now was not placed by the app. */
        const val FARTHEST_DUE_MS = 2L * 366 * ONE_DAY_MS

        // The history of one document is some tens of kilobytes. A file far beyond that was not written by the app, and is not
        // read: it would be read whole into memory.
        const val MAX_BYTES = 8L * 1024 * 1024
        const val MAX_ENTRIES = 60_000
        const val MAX_QUESTIONS = 20_000
        const val MAX_PER_SECTION = 200
        const val MAX_REVIEWS = 50_000
        const val MAX_SESSIONS = 10_000
        const val MAX_RECALLS = 2_000
        const val MAX_IDEAS = 500
        const val MAX_TEXT = 4_000
        const val MAX_RECALL_TEXT = 100_000
        const val MAX_NAME = 200
        const val MAX_INDEX = 1_000_000
        const val MAX_STEP = 50
        const val MAX_COUNT = 1_000_000
        const val MAX_SECONDS = 100_000_000
    }
}
