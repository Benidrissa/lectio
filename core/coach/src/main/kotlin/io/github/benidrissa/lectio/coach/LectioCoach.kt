package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.Coach
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentPart
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.Reference
import io.github.benidrissa.lectio.model.SessionRecord
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.Suggestion
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.model.TimeBudget

/**
 * The reasoning of Lectio: it analyses a document, suggests a way of reading it and explains why, prepares the skim and what the voice
 * says, and holds the honest science texts. Pure Kotlin, stateless, deterministic: the same inputs always give the same answers, and
 * nothing here touches Android, storage or the network.
 */
class LectioCoach : Coach {
    override fun stats(content: DocumentContent): DocStats = DocumentAnalysis.stats(content)

    override fun detectType(content: DocumentContent, stats: DocStats, format: DocFormat): DocType = analyzeType(content, stats, format).type

    /** Like [detectType], with every score and the clues behind them (in French), to explain the choice. */
    fun analyzeType(content: DocumentContent, stats: DocStats, format: DocFormat): TypeAnalysis = TypeDetector.analyze(content, stats, format)

    override fun suggest(document: DocumentInfo, goal: Goal, minutes: Int, history: List<SessionRecord>, wordsPerMinute: Int): Suggestion =
        SuggestionEngine.suggest(document, null, goal, minutes, history, wordsPerMinute)

    /**
     * The suggestion for one [part] of a long document, or for the whole document when [part] is null. With a part, the reasoning and the
     * explanation are about that part ("Le chapitre « 3. Cell Structure » fait 6 200 mots…"), the document's type still decides the rules,
     * and the plan returned covers the part (`firstBlock`, `lastBlock`).
     */
    override fun suggest(
        document: DocumentInfo,
        part: DocumentPart?,
        goal: Goal,
        minutes: Int,
        history: List<SessionRecord>,
        wordsPerMinute: Int,
    ): Suggestion = SuggestionEngine.suggest(document, part, goal, minutes, history, wordsPerMinute)

    /**
     * Indicative minutes for [plan]. The word count of `document.stats` is taken as the size of what the plan covers: for a session on one
     * part of a long document, pass the document with `wordCount = part.wordCount` (as the model's default `suggest` does), or use the
     * overload with a [DocumentPart]. The block numbers of the plan are not used to shrink the count a second time.
     */
    override fun estimateMinutes(document: DocumentInfo, plan: ReadingPlan, wordsPerMinute: Int): Int =
        Estimator.minutes(document.stats, plan, wordsPerMinute)

    /** Indicative minutes for [plan] on [part], from the part's own word count. */
    fun estimateMinutes(document: DocumentInfo, part: DocumentPart, plan: ReadingPlan, wordsPerMinute: Int): Int =
        Estimator.minutes(document.stats.copy(wordCount = part.wordCount), plan.copy(firstBlock = null, lastBlock = null), wordsPerMinute)

    override fun skeleton(content: DocumentContent): Skeleton = SkimPlanner.skeleton(content)

    override fun timeBudget(content: DocumentContent, skeleton: Skeleton?, minutes: Int): TimeBudget =
        SkimPlanner.timeBudget(content, skeleton, minutes, null, null)

    /** Spreads [minutes] over the part that [plan] covers only: the sections outside it get nothing. */
    override fun timeBudget(content: DocumentContent, skeleton: Skeleton?, minutes: Int, plan: ReadingPlan): TimeBudget =
        SkimPlanner.timeBudget(content, skeleton, minutes, plan.firstBlock, plan.lastBlock)

    override fun speech(
        content: DocumentContent,
        language: String,
        skimOnly: Boolean,
        dictionary: List<PronunciationEntry>,
        fromBlock: Int,
    ): List<SpeechItem> = SpeechPlanner.speech(content, language, skimOnly, dictionary, fromBlock, if (skimOnly) skeleton(content) else null)

    /**
     * Like [speech], for the blocks `fromBlock..toBlock` only (both inclusive): a session on one chapter of a long book speaks that chapter,
     * not the whole rest of the book, which costs seconds of work on a phone. Pass `plan.firstBlock` and `plan.lastBlock`.
     */
    fun speech(
        content: DocumentContent,
        language: String,
        skimOnly: Boolean,
        dictionary: List<PronunciationEntry>,
        fromBlock: Int,
        toBlock: Int,
    ): List<SpeechItem> = SpeechPlanner.speech(content, language, skimOnly, dictionary, fromBlock, if (skimOnly) skeleton(content) else null, toBlock)

    override fun evidence(technique: Technique): Evidence = EvidenceLibrary.evidence(technique)

    override fun references(): List<Reference> = EvidenceLibrary.references

    override fun studyLimits(): List<String> = EvidenceLibrary.studyLimits
}
