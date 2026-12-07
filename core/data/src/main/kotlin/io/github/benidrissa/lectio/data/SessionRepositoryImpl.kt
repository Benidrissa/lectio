package io.github.benidrissa.lectio.data

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import io.github.benidrissa.lectio.data.db.LectioDatabase
import io.github.benidrissa.lectio.data.db.SessionEntity
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.SessionRecord
import io.github.benidrissa.lectio.model.SessionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal class SessionRepositoryImpl(
    private val database: LectioDatabase,
    private val clock: Clock,
) : SessionRepository {
    private val dao get() = database.sessions()

    /** Newest first. */
    override fun observeAll(): Flow<List<SessionRecord>> = dao.observeAll().map { rows -> rows.map { it.toModel() } }

    /** Newest first. */
    override suspend fun history(): List<SessionRecord> = dao.all().map { it.toModel() }

    override suspend fun get(id: Long): SessionRecord? = dao.get(id)?.toModel()

    override suspend fun unfinished(documentId: String): SessionRecord? = dao.unfinished(documentId)?.toModel()

    /**
     * Starts a session. An earlier session of the same document that was never finished (the app was closed, the person left) is
     * closed first, at the moment its last activity ended. Throws [NoSuchElementException] when the document does not exist.
     */
    override suspend fun start(documentId: String, docType: DocType, goal: Goal, minutes: Int, plan: ReadingPlan, ruleId: String?): SessionRecord =
        database.withTransaction {
            val now = clock()
            dao.closeUnfinished(documentId, now)
            val entity =
                SessionEntity(
                    documentId = documentId,
                    docType = docType.name,
                    goal = goal.name,
                    minutes = minutes,
                    plan = encodePlan(plan),
                    ruleId = ruleId,
                    startedAt = now,
                )
            val id =
                try {
                    dao.insert(entity)
                } catch (e: SQLiteConstraintException) {
                    throw NoSuchElementException("No document $documentId").apply { initCause(e) }
                }
            entity.copy(id = id).toModel()
        }

    override suspend fun addActiveSeconds(id: Long, seconds: Int) {
        if (seconds > 0) dao.addActiveSeconds(id, seconds)
    }

    override suspend fun finish(id: Long) = dao.finish(id, clock())

    override suspend fun rate(id: Long, rating: SessionRating) = dao.rate(id, rating.name)

    override suspend fun setQuiz(id: Long, correct: Int, total: Int) = dao.setQuiz(id, correct.coerceAtLeast(0), total.coerceAtLeast(0))

    override suspend fun setRecall(id: Long, found: Int, total: Int) = dao.setRecall(id, found.coerceAtLeast(0), total.coerceAtLeast(0))
}
