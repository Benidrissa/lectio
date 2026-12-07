package io.github.benidrissa.lectio.data

import androidx.room.withTransaction
import io.github.benidrissa.lectio.data.db.LectioDatabase
import io.github.benidrissa.lectio.data.db.ReviewCardEntity
import io.github.benidrissa.lectio.data.db.ReviewLogEntity
import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.model.ReviewScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal class ReviewRepositoryImpl(private val database: LectioDatabase) : ReviewRepository {
    private val dao get() = database.reviews()

    override fun observeAll(): Flow<List<ReviewCard>> = dao.observeAll().map { rows -> rows.map { it.toModel() } }

    override suspend fun due(now: Long): List<ReviewCard> = dao.due(now).map { it.toModel() }

    override suspend fun dueCount(now: Long): Int = dao.dueCount(now)

    override suspend fun createForDocument(documentId: String, now: Long): Int =
        database.withTransaction {
            val title = dao.documentTitle(documentId) ?: return@withTransaction 0
            val questions = dao.questionsWithoutCard(documentId)
            if (questions.isEmpty()) return@withTransaction 0
            val firstDue = ReviewScheduler.firstDue(now)
            val cards =
                questions.map { question ->
                    ReviewCardEntity(
                        questionId = question.id,
                        documentId = documentId,
                        documentTitle = title,
                        question = question.text,
                        answer = question.answer,
                        quote = question.quote,
                        passageBlock = question.passageBlock,
                        passageStart = question.passageStart,
                        passageEnd = question.passageEnd,
                        dueAt = firstDue,
                    )
                }
            dao.insertAll(cards).size
        }

    /** Moves the card along the schedule of [ReviewScheduler] and writes the review in the log, in one step. */
    override suspend fun review(cardId: Long, grade: ReviewGrade, now: Long) {
        database.withTransaction {
            val card = dao.get(cardId) ?: return@withTransaction
            dao.update(ReviewScheduler.next(card.toModel(), grade, now).toEntity())
            dao.insertLog(ReviewLogEntity(cardId = cardId, documentId = card.documentId, grade = grade.name, reviewedAt = now))
        }
    }

    override suspend fun remove(cardId: Long) = dao.delete(cardId)

    override suspend fun nextDueAt(): Long? = dao.nextDueAt()
}
