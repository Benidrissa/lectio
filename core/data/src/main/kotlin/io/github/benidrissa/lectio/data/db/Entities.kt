package io.github.benidrissa.lectio.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

// The rows are also the payload of the backup (see BackupFormat). Rule for later versions: a new column always gets a default
// value here, so that a backup written by an older version still decodes.

/** One document of the library. The text and pictures live in files; seen blocks live in [SeenEntity]. */
@Serializable
@Entity(tableName = "documents", indices = [Index("addedAt"), Index("lastOpenedAt")])
internal data class DocumentEntity(
    @PrimaryKey val id: String,
    val title: String,
    val author: String? = null,
    val language: String = "fr",
    val format: String,
    val source: String,
    val sourceLabel: String? = null,
    /** The person's correction of the detected type, or null. */
    val docTypeOverride: String? = null,
    val detectedType: String,
    val wordCount: Int = 0,
    val sectionCount: Int = 0,
    val headingCount: Int = 0,
    val paragraphCount: Int = 0,
    val figureCount: Int = 0,
    val headingsPer1000Words: Float = 0f,
    val hasAbstract: Boolean = false,
    val hasConclusion: Boolean = false,
    val hasReferences: Boolean = false,
    val dialogueShare: Float = 0f,
    val pageCount: Int? = null,
    /** Needed to turn a block number into a progress share and a seen-set into a coverage share. */
    val blockCount: Int = 0,
    val addedAt: Long,
    val lastOpenedAt: Long? = null,
    val finishedAt: Long? = null,
    val lastBlock: Int = 0,
    val progress: Float = 0f,
    val coverage: Float = 0f,
    /** File name of the cover inside the document's directory (`cover.jpg`), or null. */
    val coverFile: String? = null,
    val hasOriginal: Boolean = false,
    /** [io.github.benidrissa.lectio.model.ImportWarning] names, comma separated. */
    val warnings: String = "",
)

/** The set of block numbers that have been on screen, as a bit set, kept apart so that the library list never loads it. */
@Entity(
    tableName = "document_seen",
    foreignKeys = [ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["documentId"], onDelete = ForeignKey.CASCADE)],
)
internal class SeenEntity(
    @PrimaryKey val documentId: String,
    val bits: ByteArray,
)

@Serializable
@Entity(
    tableName = "sessions",
    foreignKeys = [ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["documentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("documentId"), Index("startedAt")],
)
internal data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val documentId: String,
    val docType: String,
    val goal: String,
    val minutes: Int,
    /** [io.github.benidrissa.lectio.model.ReadingPlan] as JSON. */
    val plan: String,
    val ruleId: String? = null,
    val startedAt: Long,
    val endedAt: Long? = null,
    val activeSeconds: Int = 0,
    val rating: String? = null,
    val quizCorrect: Int? = null,
    val quizTotal: Int? = null,
    val recallFound: Int? = null,
    val recallTotal: Int? = null,
)

@Serializable
@Entity(
    tableName = "questions",
    foreignKeys = [ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["documentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("documentId")],
)
internal data class QuestionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val documentId: String,
    val section: Int,
    val kind: String,
    val origin: String,
    val text: String,
    val answer: String,
    val passageBlock: Int,
    val passageStart: Int,
    val passageEnd: Int,
    val quote: String,
    val guess: String? = null,
    val guessMode: String? = null,
    val guessedAt: Long? = null,
    val revealed: Boolean = false,
    val guessWasRight: Boolean? = null,
    val flagged: Boolean = false,
    val createdAt: Long = 0,
)

@Serializable
@Entity(
    tableName = "recalls",
    foreignKeys = [ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["documentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("documentId"), Index("sessionId")],
)
internal data class RecallEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val documentId: String,
    val sessionId: Long? = null,
    val text: String,
    val mode: String,
    /** The list of [io.github.benidrissa.lectio.model.RecallIdea] as JSON. */
    val ideas: String,
    val ideasFound: Int = 0,
    val ideasTotal: Int = 0,
    val engine: String,
    val createdAt: Long = 0,
)

/**
 * A review card. It carries a copy of the question text, so that it outlives the question rows; [questionId] is deliberately not a
 * foreign key. The cards of a document go with the document.
 */
@Serializable
@Entity(
    tableName = "review_cards",
    foreignKeys = [ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["documentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("documentId"), Index("dueAt"), Index("questionId")],
)
internal data class ReviewCardEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val questionId: Long,
    val documentId: String,
    val documentTitle: String,
    val question: String,
    val answer: String,
    val quote: String,
    val passageBlock: Int,
    val passageStart: Int,
    val passageEnd: Int,
    val dueAt: Long,
    val step: Int = 0,
    val reviews: Int = 0,
    val lapses: Int = 0,
    val lastReviewedAt: Long? = null,
)

/** One line per review, for the progress figures. It stays when its card is removed, and goes with the document. */
@Serializable
@Entity(
    tableName = "review_log",
    foreignKeys = [ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["documentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("documentId"), Index("reviewedAt")],
)
internal data class ReviewLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val cardId: Long,
    val documentId: String,
    val grade: String,
    val reviewedAt: Long,
)

@Serializable
@Entity(tableName = "pronunciations")
internal data class PronunciationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val written: String,
    val spoken: String,
    val language: String? = null,
)
