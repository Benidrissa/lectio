package io.github.benidrissa.lectio.data

import io.github.benidrissa.lectio.data.db.DocumentEntity
import io.github.benidrissa.lectio.data.db.PronunciationEntity
import io.github.benidrissa.lectio.data.db.QuestionEntity
import io.github.benidrissa.lectio.data.db.RecallEntity
import io.github.benidrissa.lectio.data.db.ReviewCardEntity
import io.github.benidrissa.lectio.data.db.SessionEntity
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.RecallIdea
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.SessionRecord
import io.github.benidrissa.lectio.model.SourceKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * The one JSON configuration of the module. Defaults are written so that what is stored does not change meaning if a default of the
 * model changes later; nulls are left out (a document of 5 000 blocks would otherwise carry 10 000 useless `"image":null`);
 * unknown fields or unknown enum values never make a read fail.
 */
internal val LectioJson: Json =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        coerceInputValues = true
    }

/** Enums are stored by name. A name this version does not know (written by a newer one) reads as [default]. */
internal inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
    if (name == null) default else enumValues<E>().firstOrNull { it.name == name } ?: default

internal fun DocumentEntity.toInfo(files: DocumentFiles): DocumentInfo {
    val detected = enumOr(detectedType, DocType.UNKNOWN)
    return DocumentInfo(
        id = id,
        title = title,
        author = author,
        language = language,
        format = enumOr(format, DocFormat.TEXT),
        source = enumOr(source, SourceKind.FILE),
        sourceLabel = sourceLabel,
        docType = docTypeOverride?.let { enumOr(it, detected) } ?: detected,
        detectedType = detected,
        stats =
            DocStats(
                wordCount = wordCount,
                sectionCount = sectionCount,
                headingCount = headingCount,
                paragraphCount = paragraphCount,
                figureCount = figureCount,
                headingsPer1000Words = headingsPer1000Words,
                hasAbstract = hasAbstract,
                hasConclusion = hasConclusion,
                hasReferences = hasReferences,
                dialogueShare = dialogueShare,
            ),
        pageCount = pageCount,
        addedAt = addedAt,
        lastOpenedAt = lastOpenedAt,
        finishedAt = finishedAt,
        lastBlock = lastBlock,
        progress = progress,
        coverage = coverage,
        coverPath = coverFile?.let { files.fileIn(id, it).absolutePath },
        coverChosen = coverFile != null && DocumentFiles.isChosenCover(coverFile),
        originalPath = if (hasOriginal) files.originalFile(id).absolutePath else null,
        warnings = warnings.split(',').mapNotNull { name -> ImportWarning.entries.firstOrNull { it.name == name } }.toSet(),
    )
}

internal fun encodePlan(plan: ReadingPlan): String = LectioJson.encodeToString(ReadingPlan.serializer(), plan)

internal fun decodePlan(json: String): ReadingPlan =
    try {
        LectioJson.decodeFromString(ReadingPlan.serializer(), json)
    } catch (_: Exception) {
        ReadingPlan()
    }

internal fun SessionEntity.toModel(): SessionRecord =
    SessionRecord(
        id = id,
        documentId = documentId,
        docType = enumOr(docType, DocType.UNKNOWN),
        goal = enumOr(goal, Goal.UNDERSTAND),
        minutes = minutes,
        plan = decodePlan(plan),
        ruleId = ruleId,
        startedAt = startedAt,
        endedAt = endedAt,
        activeSeconds = activeSeconds,
        rating = rating?.let { name -> SessionRating.entries.firstOrNull { it.name == name } },
        quizCorrect = quizCorrect,
        quizTotal = quizTotal,
        recallFound = recallFound,
        recallTotal = recallTotal,
    )

internal fun QuestionEntity.toModel(): Question =
    Question(
        id = id,
        documentId = documentId,
        section = section,
        kind = enumOr(kind, QuestionKind.FACTUAL),
        origin = enumOr(origin, AiEngineKind.RULES),
        text = text,
        answer = answer,
        passage = Passage(passageBlock, passageStart, passageEnd),
        quote = quote,
        guess = guess,
        guessMode = guessMode?.let { name -> AnswerMode.entries.firstOrNull { it.name == name } },
        guessedAt = guessedAt,
        revealed = revealed,
        guessWasRight = guessWasRight,
        flagged = flagged,
        createdAt = createdAt,
    )

internal fun Question.toEntity(id: Long = this.id, createdAt: Long = this.createdAt): QuestionEntity =
    QuestionEntity(
        id = id,
        documentId = documentId,
        section = section,
        kind = kind.name,
        origin = origin.name,
        text = text,
        answer = answer,
        passageBlock = passage.block,
        passageStart = passage.start,
        passageEnd = passage.end,
        quote = quote,
        guess = guess,
        guessMode = guessMode?.name,
        guessedAt = guessedAt,
        revealed = revealed,
        guessWasRight = guessWasRight,
        flagged = flagged,
        createdAt = createdAt,
    )

@Serializable
internal data class IdeaRow(val text: String, val passage: Passage, val found: Boolean)

private val ideaListSerializer = ListSerializer(IdeaRow.serializer())

internal fun encodeIdeas(ideas: List<RecallIdea>): String =
    LectioJson.encodeToString(ideaListSerializer, ideas.map { IdeaRow(it.text, it.passage, it.found) })

internal fun decodeIdeas(json: String): List<RecallIdea> =
    try {
        LectioJson.decodeFromString(ideaListSerializer, json).map { RecallIdea(it.text, it.passage, it.found) }
    } catch (_: Exception) {
        emptyList()
    }

internal fun RecallEntity.toModel(): RecallResult =
    RecallResult(
        id = id,
        documentId = documentId,
        sessionId = sessionId,
        text = text,
        mode = enumOr(mode, AnswerMode.TYPED),
        ideas = decodeIdeas(ideas),
        engine = enumOr(engine, AiEngineKind.RULES),
        createdAt = createdAt,
    )

internal fun ReviewCardEntity.toModel(): ReviewCard =
    ReviewCard(
        id = id,
        questionId = questionId,
        documentId = documentId,
        documentTitle = documentTitle,
        question = question,
        answer = answer,
        quote = quote,
        passage = Passage(passageBlock, passageStart, passageEnd),
        dueAt = dueAt,
        step = step,
        reviews = reviews,
        lapses = lapses,
        lastReviewedAt = lastReviewedAt,
    )

internal fun ReviewCard.toEntity(): ReviewCardEntity =
    ReviewCardEntity(
        id = id,
        questionId = questionId,
        documentId = documentId,
        documentTitle = documentTitle,
        question = question,
        answer = answer,
        quote = quote,
        passageBlock = passage.block,
        passageStart = passage.start,
        passageEnd = passage.end,
        dueAt = dueAt,
        step = step,
        reviews = reviews,
        lapses = lapses,
        lastReviewedAt = lastReviewedAt,
    )

internal fun PronunciationEntity.toModel(): PronunciationEntry = PronunciationEntry(id = id, written = written, spoken = spoken, language = language)

internal fun PronunciationEntry.toEntity(): PronunciationEntity = PronunciationEntity(id = id, written = written, spoken = spoken, language = language)
