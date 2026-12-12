package io.github.benidrissa.lectio.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

internal data class ReadingBase(val id: String, val blockCount: Int, val lastBlock: Int)

internal data class DocumentCounts(val total: Int, val finished: Int)

internal data class SessionAggregate(
    val total: Int,
    val rated: Int,
    val useful: Int,
    val quizCorrect: Int,
    val quizTotal: Int,
    val recallFound: Int,
    val recallTotal: Int,
    val activeSeconds: Long,
)

internal data class ReviewAggregate(val done: Int, val remembered: Int)

internal data class RecallAggregate(val found: Int, val total: Int)

@Dao
internal interface DocumentDao {
    // Most recently opened or added first. The two-argument MAX is SQLite's scalar maximum.
    @Query("SELECT * FROM documents ORDER BY MAX(addedAt, COALESCE(lastOpenedAt, 0)) DESC, addedAt DESC, id")
    fun observeAll(): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE id = :id")
    fun observe(id: String): Flow<DocumentEntity?>

    @Query("SELECT * FROM documents WHERE id = :id")
    suspend fun get(id: String): DocumentEntity?

    @Query("SELECT * FROM documents ORDER BY addedAt, id")
    suspend fun all(): List<DocumentEntity>

    @Query("SELECT id FROM documents")
    suspend fun ids(): List<String>

    @Insert
    suspend fun insert(entity: DocumentEntity)

    @Query("DELETE FROM documents WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("SELECT id, blockCount, lastBlock FROM documents WHERE id = :id")
    suspend fun readingBase(id: String): ReadingBase?

    @Query("UPDATE documents SET lastBlock = :block, progress = :progress, lastOpenedAt = :openedAt WHERE id = :id")
    suspend fun updatePosition(id: String, block: Int, progress: Float, openedAt: Long)

    @Query("UPDATE documents SET coverage = :coverage WHERE id = :id")
    suspend fun updateCoverage(id: String, coverage: Float)

    @Query("UPDATE documents SET docTypeOverride = :type WHERE id = :id")
    suspend fun setTypeOverride(id: String, type: String?)

    @Query("UPDATE documents SET language = :language WHERE id = :id")
    suspend fun setLanguage(id: String, language: String)

    @Query("UPDATE documents SET finishedAt = CASE WHEN :finished THEN COALESCE(finishedAt, :now) ELSE NULL END WHERE id = :id")
    suspend fun setFinished(id: String, finished: Boolean, now: Long)

    @Query("UPDATE documents SET title = :title WHERE id = :id")
    suspend fun setTitle(id: String, title: String)

    /** Returns how many rows changed: 0 when the document is gone. */
    @Query("UPDATE documents SET coverFile = :file WHERE id = :id")
    suspend fun setCover(id: String, file: String?): Int

    // What the synchronisation brings from another device, in one write.
    @Query("UPDATE documents SET title = :title, language = :language, docTypeOverride = :docTypeOverride, finishedAt = :finishedAt WHERE id = :id")
    suspend fun setSynced(id: String, title: String, language: String, docTypeOverride: String?, finishedAt: Long?)

    @Query("SELECT bits FROM document_seen WHERE documentId = :id")
    suspend fun seenBits(id: String): ByteArray?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSeen(entity: SeenEntity)

    @Query("SELECT * FROM document_seen")
    suspend fun allSeen(): List<SeenEntity>
}

@Dao
internal interface SessionDao {
    @Insert
    suspend fun insert(entity: SessionEntity): Long

    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun get(id: Long): SessionEntity?

    @Query("SELECT * FROM sessions ORDER BY startedAt DESC, id DESC")
    fun observeAll(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions ORDER BY startedAt DESC, id DESC")
    suspend fun all(): List<SessionEntity>

    @Query("SELECT * FROM sessions WHERE documentId = :documentId AND endedAt IS NULL ORDER BY startedAt DESC, id DESC LIMIT 1")
    suspend fun unfinished(documentId: String): SessionEntity?

    // An abandoned session ended when its last activity did, not when the next one started.
    @Query(
        "UPDATE sessions SET endedAt = MAX(startedAt, MIN(:now, startedAt + activeSeconds * 1000)) " +
            "WHERE documentId = :documentId AND endedAt IS NULL",
    )
    suspend fun closeUnfinished(documentId: String, now: Long)

    @Query("UPDATE sessions SET activeSeconds = activeSeconds + :seconds WHERE id = :id")
    suspend fun addActiveSeconds(id: Long, seconds: Int)

    @Query("UPDATE sessions SET endedAt = :now WHERE id = :id AND endedAt IS NULL")
    suspend fun finish(id: Long, now: Long)

    @Query("UPDATE sessions SET rating = :rating WHERE id = :id")
    suspend fun rate(id: Long, rating: String)

    @Query("UPDATE sessions SET quizCorrect = :correct, quizTotal = :total WHERE id = :id")
    suspend fun setQuiz(id: Long, correct: Int, total: Int)

    @Query("UPDATE sessions SET recallFound = :found, recallTotal = :total WHERE id = :id")
    suspend fun setRecall(id: Long, found: Int, total: Int)

    @Query("SELECT * FROM sessions WHERE documentId = :documentId ORDER BY id")
    suspend fun ofDocument(documentId: String): List<SessionEntity>

    @Update
    suspend fun update(entity: SessionEntity)

    /** The finished sessions of a document, in a few figures that change whenever one of them does: see `HistoryWork`. */
    @Query(
        "SELECT COUNT(*) AS count, SUM(endedAt) AS ended, SUM(activeSeconds) AS active, " +
            "SUM(CASE rating WHEN 'USEFUL' THEN 2 WHEN 'NOT_USEFUL' THEN 1 ELSE 0 END) AS ratings, " +
            "SUM(COALESCE(quizCorrect, -1) + 1000 * COALESCE(quizTotal, -1)) AS quiz, " +
            "SUM(COALESCE(recallFound, -1) + 1000 * COALESCE(recallTotal, -1)) AS recall " +
            "FROM sessions WHERE documentId = :documentId AND endedAt IS NOT NULL",
    )
    suspend fun stamp(documentId: String): SessionStamp
}

/** What the person did with a document, table by table, as counts and sums: asked at every synchronisation, never the rows. */
internal data class SessionStamp(val count: Int, val ended: Long?, val active: Long?, val ratings: Long?, val quiz: Long?, val recall: Long?)

internal data class AnswerStamp(val count: Int, val guessed: Long?, val letters: Long?, val revealed: Long?, val judged: Long?, val flagged: Long?)

internal data class CardStamp(val count: Int, val due: Long?, val steps: Long?, val reviews: Long?, val lapses: Long?, val reviewed: Long?)

internal data class LogStamp(val count: Int, val times: Long?)

internal data class RecallStamp(val count: Int, val times: Long?, val linked: Long?)

/** What tells how much of a document's questions travels between devices, without reading them: asked at every synchronisation. */
internal data class QuestionStamp(val count: Int, val newest: Long?, val flagged: Int?)

@Dao
internal interface QuestionDao {
    @Query("SELECT * FROM questions WHERE documentId = :documentId ORDER BY id")
    fun observe(documentId: String): Flow<List<QuestionEntity>>

    @Query("SELECT * FROM questions WHERE documentId = :documentId ORDER BY id")
    suspend fun list(documentId: String): List<QuestionEntity>

    @Query("SELECT * FROM questions WHERE id = :id")
    suspend fun get(id: Long): QuestionEntity?

    @Insert
    suspend fun insertAll(entities: List<QuestionEntity>): List<Long>

    @Insert
    suspend fun insert(entity: QuestionEntity): Long

    @Update
    suspend fun update(entity: QuestionEntity)

    @Query("DELETE FROM questions WHERE documentId = :documentId")
    suspend fun deleteForDocument(documentId: String)

    /** How many questions of a model the document has, the date of the newest and how many are reported: see `QuestionWork`. */
    @Query(
        "SELECT COUNT(*) AS count, MAX(createdAt) AS newest, SUM(flagged) AS flagged FROM questions " +
            "WHERE documentId = :documentId AND origin IN ('CLOUD', 'LOCAL_MODEL')",
    )
    suspend fun travelling(documentId: String): QuestionStamp

    /** The questions of a document the person answered, saw the answer of, judged or reported, in a few figures: see `HistoryWork`. */
    @Query(
        "SELECT COUNT(*) AS count, SUM(guessedAt) AS guessed, SUM(LENGTH(COALESCE(guess, ''))) AS letters, SUM(revealed) AS revealed, " +
            "SUM(CASE guessWasRight WHEN 1 THEN 2 WHEN 0 THEN 1 ELSE 0 END) AS judged, SUM(flagged) AS flagged FROM questions " +
            "WHERE documentId = :documentId AND (guessedAt IS NOT NULL OR guess IS NOT NULL OR guessMode IS NOT NULL OR revealed = 1 " +
            "OR guessWasRight IS NOT NULL OR flagged = 1)",
    )
    suspend fun answered(documentId: String): AnswerStamp

    @Query("SELECT * FROM questions ORDER BY id")
    suspend fun all(): List<QuestionEntity>
}

@Dao
internal interface RecallDao {
    @Insert
    suspend fun insert(entity: RecallEntity): Long

    @Query("SELECT * FROM recalls WHERE documentId = :documentId ORDER BY createdAt DESC, id DESC")
    fun observe(documentId: String): Flow<List<RecallEntity>>

    @Query("SELECT * FROM recalls WHERE documentId = :documentId ORDER BY createdAt DESC, id DESC LIMIT 1")
    suspend fun latest(documentId: String): RecallEntity?

    @Query("SELECT * FROM recalls WHERE documentId = :documentId ORDER BY id")
    suspend fun ofDocument(documentId: String): List<RecallEntity>

    @Query("UPDATE recalls SET sessionId = :sessionId WHERE id = :id")
    suspend fun setSession(id: Long, sessionId: Long)

    @Query("SELECT COUNT(*) AS count, SUM(createdAt) AS times, COUNT(sessionId) AS linked FROM recalls WHERE documentId = :documentId")
    suspend fun stamp(documentId: String): RecallStamp

    @Query("SELECT * FROM recalls ORDER BY id")
    suspend fun all(): List<RecallEntity>
}

@Dao
internal interface ReviewDao {
    // Cards of flagged questions are never shown, even if the flag was set without going through the question store.
    @Query(
        "SELECT c.* FROM review_cards c LEFT JOIN questions q ON q.id = c.questionId " +
            "WHERE COALESCE(q.flagged, 0) = 0 ORDER BY c.dueAt, c.id",
    )
    fun observeAll(): Flow<List<ReviewCardEntity>>

    @Query(
        "SELECT c.* FROM review_cards c LEFT JOIN questions q ON q.id = c.questionId " +
            "WHERE COALESCE(q.flagged, 0) = 0 AND c.dueAt <= :now ORDER BY c.dueAt, c.id",
    )
    suspend fun due(now: Long): List<ReviewCardEntity>

    @Query(
        "SELECT COUNT(*) FROM review_cards c LEFT JOIN questions q ON q.id = c.questionId " +
            "WHERE COALESCE(q.flagged, 0) = 0 AND c.dueAt <= :now",
    )
    suspend fun dueCount(now: Long): Int

    @Query(
        "SELECT MIN(c.dueAt) FROM review_cards c LEFT JOIN questions q ON q.id = c.questionId WHERE COALESCE(q.flagged, 0) = 0",
    )
    suspend fun nextDueAt(): Long?

    @Query("SELECT * FROM review_cards WHERE id = :id")
    suspend fun get(id: Long): ReviewCardEntity?

    @Query(
        "SELECT * FROM questions q WHERE q.documentId = :documentId AND q.flagged = 0 " +
            "AND NOT EXISTS (SELECT 1 FROM review_cards c WHERE c.questionId = q.id) ORDER BY q.id",
    )
    suspend fun questionsWithoutCard(documentId: String): List<QuestionEntity>

    @Query("SELECT title FROM documents WHERE id = :documentId")
    suspend fun documentTitle(documentId: String): String?

    @Insert
    suspend fun insertAll(entities: List<ReviewCardEntity>): List<Long>

    @Insert
    suspend fun insert(entity: ReviewCardEntity): Long

    @Update
    suspend fun update(entity: ReviewCardEntity)

    @Query("DELETE FROM review_cards WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM review_cards WHERE questionId = :questionId")
    suspend fun deleteForQuestion(questionId: Long)

    @Query("UPDATE review_cards SET documentTitle = :title WHERE documentId = :documentId")
    suspend fun setDocumentTitle(documentId: String, title: String)

    @Insert
    suspend fun insertLog(entity: ReviewLogEntity): Long

    @Query("SELECT * FROM review_cards WHERE documentId = :documentId ORDER BY id")
    suspend fun cardsOf(documentId: String): List<ReviewCardEntity>

    @Query("SELECT * FROM review_log WHERE documentId = :documentId ORDER BY id")
    suspend fun logOf(documentId: String): List<ReviewLogEntity>

    @Query(
        "SELECT COUNT(*) AS count, SUM(dueAt) AS due, SUM(step) AS steps, SUM(reviews) AS reviews, SUM(lapses) AS lapses, " +
            "SUM(lastReviewedAt) AS reviewed FROM review_cards WHERE documentId = :documentId",
    )
    suspend fun cardStamp(documentId: String): CardStamp

    @Query("SELECT COUNT(*) AS count, SUM(reviewedAt) AS times FROM review_log WHERE documentId = :documentId")
    suspend fun logStamp(documentId: String): LogStamp

    @Query("SELECT * FROM review_cards ORDER BY id")
    suspend fun all(): List<ReviewCardEntity>

    @Query("SELECT * FROM review_log ORDER BY id")
    suspend fun allLog(): List<ReviewLogEntity>
}

@Dao
internal interface PronunciationDao {
    @Query("SELECT * FROM pronunciations ORDER BY written COLLATE NOCASE, id")
    fun observe(): Flow<List<PronunciationEntity>>

    @Query("SELECT * FROM pronunciations ORDER BY written COLLATE NOCASE, id")
    suspend fun all(): List<PronunciationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(entity: PronunciationEntity): Long

    @Query("DELETE FROM pronunciations WHERE id = :id")
    suspend fun delete(id: Long)
}

/** Aggregates for the progress screen. Each is a flow so that the figures follow the data. */
@Dao
internal interface ProgressDao {
    @Query(
        "SELECT COUNT(*) AS total, COALESCE(SUM(CASE WHEN finishedAt IS NOT NULL THEN 1 ELSE 0 END), 0) AS finished FROM documents",
    )
    fun observeDocumentCounts(): Flow<DocumentCounts>

    @Query(
        "SELECT COUNT(*) AS total, " +
            "COALESCE(SUM(CASE WHEN rating IS NOT NULL THEN 1 ELSE 0 END), 0) AS rated, " +
            "COALESCE(SUM(CASE WHEN rating = 'USEFUL' THEN 1 ELSE 0 END), 0) AS useful, " +
            "COALESCE(SUM(quizCorrect), 0) AS quizCorrect, COALESCE(SUM(quizTotal), 0) AS quizTotal, " +
            "COALESCE(SUM(recallFound), 0) AS recallFound, COALESCE(SUM(recallTotal), 0) AS recallTotal, " +
            "COALESCE(SUM(activeSeconds), 0) AS activeSeconds FROM sessions",
    )
    fun observeSessionAggregate(): Flow<SessionAggregate>

    // Recalls already counted through their session's own figures are left out, so that nothing is counted twice.
    @Query(
        "SELECT COALESCE(SUM(r.ideasFound), 0) AS found, COALESCE(SUM(r.ideasTotal), 0) AS total FROM recalls r " +
            "LEFT JOIN sessions s ON s.id = r.sessionId WHERE s.id IS NULL OR s.recallTotal IS NULL",
    )
    fun observeLooseRecalls(): Flow<RecallAggregate>

    @Query(
        "SELECT COUNT(*) AS done, COALESCE(SUM(CASE WHEN grade != 'FORGOT' THEN 1 ELSE 0 END), 0) AS remembered FROM review_log",
    )
    fun observeReviewAggregate(): Flow<ReviewAggregate>

    @Query(
        "SELECT c.dueAt FROM review_cards c LEFT JOIN questions q ON q.id = c.questionId WHERE COALESCE(q.flagged, 0) = 0 ORDER BY c.dueAt",
    )
    fun observeCardDueDates(): Flow<List<Long>>

    @Query("SELECT startedAt FROM sessions")
    fun observeSessionStarts(): Flow<List<Long>>

    @Query("SELECT reviewedAt FROM review_log")
    fun observeReviewTimes(): Flow<List<Long>>
}
