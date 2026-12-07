package io.github.benidrissa.lectio.data

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import io.github.benidrissa.lectio.data.db.LectioDatabase
import io.github.benidrissa.lectio.data.db.RecallEntity
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionStore
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.RecallStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal class QuestionStoreImpl(
    private val database: LectioDatabase,
    private val clock: Clock,
) : QuestionStore {
    private val dao get() = database.questions()

    override fun observe(documentId: String): Flow<List<Question>> = dao.observe(documentId).map { rows -> rows.map { it.toModel() } }

    override suspend fun list(documentId: String): List<Question> = dao.list(documentId).map { it.toModel() }

    override suspend fun get(id: Long): Question? = dao.get(id)?.toModel()

    /**
     * Stores the questions in one step, whatever ids they carry, and returns them with the ids they got. Nothing is stored (and the
     * list is empty) when the document has been deleted meanwhile, for example while an engine was still writing questions.
     */
    override suspend fun insert(questions: List<Question>): List<Question> {
        if (questions.isEmpty()) return emptyList()
        val now = clock()
        val dated = questions.map { if (it.createdAt == 0L) it.copy(createdAt = now) else it }
        val ids =
            try {
                dao.insertAll(dated.map { it.toEntity(id = 0) })
            } catch (_: SQLiteConstraintException) {
                return emptyList()
            }
        return dated.mapIndexed { index, question -> question.copy(id = ids[index]) }
    }

    /** Saves the question. A question that is flagged loses its review card in the same step. */
    override suspend fun update(question: Question) {
        database.withTransaction {
            dao.update(question.toEntity())
            if (question.flagged) database.reviews().deleteForQuestion(question.id)
        }
    }

    override suspend fun deleteForDocument(documentId: String) = dao.deleteForDocument(documentId)
}

internal class RecallStoreImpl(
    private val database: LectioDatabase,
    private val clock: Clock,
) : RecallStore {
    private val dao get() = database.recalls()

    /** Newest first. */
    override fun observe(documentId: String): Flow<List<RecallResult>> = dao.observe(documentId).map { rows -> rows.map { it.toModel() } }

    /** Throws [NoSuchElementException] when the document does not exist. */
    override suspend fun insert(result: RecallResult): RecallResult {
        val createdAt = if (result.createdAt == 0L) clock() else result.createdAt
        val entity =
            RecallEntity(
                documentId = result.documentId,
                sessionId = result.sessionId,
                text = result.text,
                mode = result.mode.name,
                ideas = encodeIdeas(result.ideas),
                ideasFound = result.ideas.count { it.found },
                ideasTotal = result.ideas.size,
                engine = result.engine.name,
                createdAt = createdAt,
            )
        val id =
            try {
                dao.insert(entity)
            } catch (e: SQLiteConstraintException) {
                throw NoSuchElementException("No document ${result.documentId}").apply { initCause(e) }
            }
        return result.copy(id = id, createdAt = createdAt)
    }

    override suspend fun latest(documentId: String): RecallResult? = dao.latest(documentId)?.toModel()
}
