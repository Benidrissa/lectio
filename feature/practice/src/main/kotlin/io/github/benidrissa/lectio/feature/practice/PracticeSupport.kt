package io.github.benidrissa.lectio.feature.practice

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateMapOf
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.sectionOfBlock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformWhile

/**
 * Runs [block] and turns what can fail (storage, a model, the network) into a [Result], so that a screen never crashes on it.
 * Cancellation is not a failure: it goes through.
 */
internal inline fun <T> attempt(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

/** The progress of a generation up to its first verdict ([GenerationProgress.Done] or [GenerationProgress.Failed]), which it includes. */
internal fun Flow<GenerationProgress>.untilVerdict(): Flow<GenerationProgress> =
    transformWhile { event ->
        emit(event)
        event is GenerationProgress.Working
    }

/**
 * The questions a screen shows: those the person has not reported, and, when the session works on one part of a long document,
 * only those whose passage lies in that part. In reading order, so that the questions follow the text.
 */
internal fun visibleQuestions(all: List<Question>, plan: ReadingPlan): List<Question> =
    all
        .filter { !it.flagged && plan.covers(it.passage.block) }
        .sortedWith(compareBy({ it.passage.block }, { it.passage.start }, { it.id }))

/** True once the person has tried to answer: typed, dictated, or thought it through in their head. */
internal val Question.answered: Boolean get() = guessMode != null

/** What the person judged of their own guesses: how many were right, out of how many were judged. */
internal data class QuizTally(val correct: Int, val total: Int)

internal fun quizTally(questions: List<Question>): QuizTally {
    val judged = questions.filter { it.answered && it.guessWasRight != null }
    return QuizTally(correct = judged.count { it.guessWasRight == true }, total = judged.size)
}

/** The language handed to the speech recogniser: the document's own, or French when it is not known. */
internal fun dictationLanguage(language: String?): String =
    language?.substringBefore('-')?.trim()?.lowercase()?.takeIf { it.length in 2..3 && it != "und" } ?: "fr"

/** The title of the section where the part of the plan starts, or null for the whole document or an untitled opening. */
internal fun partTitleOf(content: DocumentContent, plan: ReadingPlan): String? {
    val first = plan.firstBlock ?: return null
    if (!plan.hasPart || content.blocks.isEmpty()) return null
    val section = content.sections.getOrNull(content.sectionOfBlock(first)) ?: return null
    return section.title.trim().ifBlank { null }
}

/** Adds what was dictated to what is already written, with one space between, never a doubled one. */
internal fun joinSpoken(current: String, spoken: String): String {
    val added = spoken.trim()
    if (added.isEmpty()) return current
    if (current.isBlank()) return added
    return if (current.last().isWhitespace()) current + added else "$current $added"
}

/** What the person is writing for one question (or for the recall), and whether part of it was dictated. */
@Immutable
internal data class AnswerDraft(val text: String = "", val dictated: Boolean = false) {
    /** Dictated text stays "dictated" even once corrected by hand: the app records how the answer was given. */
    val mode: AnswerMode get() = if (dictated) AnswerMode.DICTATED else AnswerMode.TYPED
}

/**
 * The drafts of the answers being written, kept by a view model so that they survive a rotation. They are snapshot state read
 * straight by the text fields: a letter typed is on screen in the same frame, with no asynchronous hop that would move the cursor.
 */
internal class AnswerDrafts {
    private val drafts = mutableStateMapOf<Long, AnswerDraft>()

    operator fun get(key: Long): AnswerDraft = drafts[key] ?: AnswerDraft()

    fun type(key: Long, text: String) {
        val previous = drafts[key]
        drafts[key] = AnswerDraft(text, dictated = previous?.dictated == true && text.isNotBlank())
    }

    fun appendDictated(key: Long, spoken: String) {
        drafts[key] = AnswerDraft(joinSpoken(this[key].text, spoken), dictated = true)
    }

    /** Starts a draft from an answer already saved, unless one is being written. */
    fun seed(key: Long, text: String, dictated: Boolean) {
        if (key !in drafts) drafts[key] = AnswerDraft(text, dictated)
    }

    fun clear(key: Long) {
        drafts.remove(key)
    }
}
