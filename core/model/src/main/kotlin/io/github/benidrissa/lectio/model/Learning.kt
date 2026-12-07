package io.github.benidrissa.lectio.model

import kotlinx.serialization.Serializable

/** The reading techniques of the design, plus listening, which has its own evidence note ("Lire ou écouter ?"). */
enum class Technique { SKIM, PREQUESTIONS, RECALL, SPACED_REVIEW, FULL_ROUTINE, LISTENING }

/** The badge shown beside each technique. [UNTESTED] is for the combined routine, which no study measured as such. */
enum class EvidenceLevel { HIGH, MODERATE, LIMITED, UNTESTED }

/** What research says of a technique, in honest words, with its sources. All text is in French. */
data class Evidence(
    val technique: Technique,
    val level: EvidenceLevel,
    /** A few words that qualify the level, e.g. "pour les idées principales". */
    val scope: String,
    /** Two or three sentences: what the studies show. */
    val summary: String,
    /** The honest warning shown when the technique is used, e.g. "Ce mode retient l'essentiel, pas les détails." */
    val caveat: String,
    /** Ids of [Reference]s. */
    val references: List<String>,
)

/** A source of the design's reference list. */
data class Reference(val id: String, val citation: String, val url: String? = null)

/** The three quick answers of the user journey: sort, understand, remember. */
@Serializable
enum class Goal { TRIAGE, UNDERSTAND, RETAIN }

@Serializable
enum class ReadingMode {
    /** Skeleton only: headings, abstract, conclusion, captions and the first sentence of each paragraph. */
    SKIM,

    /** Skim first, then open the paragraphs that matter. */
    SKIM_THEN_TARGETED,

    /** Read everything. */
    FULL,
}

@Serializable
enum class PlanFocus {
    WHOLE_DOCUMENT,

    /** Only the parts that sum the document up: abstract, summary, conclusion, recommendations. */
    KEY_SECTIONS,
}

/** The techniques chosen for one session. The person can always change what the app suggests. */
@Serializable
data class ReadingPlan(
    val prequestions: Boolean = false,
    val reading: ReadingMode = ReadingMode.FULL,
    val recall: Boolean = false,
    val spacedReviews: Boolean = false,
    /** Start with the voice rather than the eyes. */
    val listen: Boolean = false,
    val focus: PlanFocus = PlanFocus.WHOLE_DOCUMENT,
    /**
     * The part of the document this session works on (a chapter of a long book), as first and last block, both inclusive.
     * Null for the whole document. See [DocumentPart].
     */
    val firstBlock: Int? = null,
    val lastBlock: Int? = null,
) {
    /** True when the session covers only a part of the document. */
    val hasPart: Boolean
        get() = firstBlock != null && lastBlock != null

    /** True when [block] belongs to what this session covers. */
    fun covers(block: Int): Boolean {
        val first = firstBlock ?: return true
        val last = lastBlock ?: return true
        return block in first..last
    }

    /** True when the plan uses no technique at all: plain reading or listening, as for a novel. */
    val isPlainReading: Boolean
        get() = !prequestions && reading == ReadingMode.FULL && !recall && !spacedReviews

    /** True for the combined routine (module D), which was never tested as such. */
    val isFullRoutine: Boolean
        get() = prequestions && recall

    fun techniques(): List<Technique> =
        buildList {
            if (prequestions) add(Technique.PREQUESTIONS)
            if (reading != ReadingMode.FULL) add(Technique.SKIM)
            if (recall) add(Technique.RECALL)
            if (spacedReviews) add(Technique.SPACED_REVIEW)
            if (listen) add(Technique.LISTENING)
        }
}

enum class SessionStep { PREQUESTIONS, READING, RECALL, WRAP_UP }

/** The steps of a session, in order. Every session ends with [SessionStep.WRAP_UP]: answers shown, rating, reviews planned. */
fun ReadingPlan.steps(): List<SessionStep> =
    buildList {
        if (prequestions) add(SessionStep.PREQUESTIONS)
        add(SessionStep.READING)
        if (recall) add(SessionStep.RECALL)
        add(SessionStep.WRAP_UP)
    }

/** What the app proposes for a document, a goal and a time, with the sentence that explains why. All text is in French. */
data class Suggestion(
    val plan: ReadingPlan,
    /** Which rule of the table produced it, for the statistics that adapt the suggestions. */
    val ruleId: String,
    /** A short name, e.g. "Survol" or "Routine complète". */
    val title: String,
    /** The explanation shown with the suggestion: what, why, and what the studies do and do not show. */
    val explanation: String,
    /** Honest notes to show below, e.g. that the combination was never tested as such. */
    val notes: List<String> = emptyList(),
    /** Indicative length of the session in minutes. */
    val estimatedMinutes: Int,
    /** True when the document is too long for the time: the app offers to plan the rest. */
    val planTheRest: Boolean = false,
    /** True when earlier sessions of this person changed the suggestion. */
    val personalized: Boolean = false,
)

/** How one block is shown in skim mode. */
enum class SkimLevel {
    /** Shown in full: headings, abstract, conclusion, captions. */
    FULL,

    /** First sentence bright, the rest dimmed until touched. */
    FIRST_SENTENCE,

    /** Dimmed as a whole: footnotes, references. */
    DIMMED,
}

/** The skim mode's view of a document: one level per block, by block index. */
class Skeleton(val levels: List<SkimLevel>) {
    fun level(block: Int): SkimLevel = levels.getOrElse(block) { SkimLevel.FIRST_SENTENCE }
}

/** Seconds given to each section when a time budget is spread over the whole document. Indexed like the sections. */
data class TimeBudget(val totalSeconds: Int, val secondsBySection: List<Int>) {
    /** Seconds that should have passed when the reader reaches the start of [section]. */
    fun secondsBefore(section: Int): Int = secondsBySection.take(section.coerceIn(0, secondsBySection.size)).sum()
}

/**
 * The pure reasoning of the app: suggestions, skim skeleton, time budget, what the voice says, and the evidence texts.
 * Implemented in `:core:coach`. Nothing here touches Android, storage or the network.
 */
interface Coach : DocumentAnalyzer {
    /**
     * The suggestion for [document] with [goal] and [minutes] available (5, 15, 30, 60 or more).
     * [history] lets the app adapt to what this person found useful; pass an empty list for the plain rules.
     */
    fun suggest(document: DocumentInfo, goal: Goal, minutes: Int, history: List<SessionRecord>, wordsPerMinute: Int): Suggestion

    /**
     * The suggestion for one [part] of a long document (a chapter), or for the whole document when [part] is null. The plan
     * returned covers the part ([ReadingPlan.firstBlock], [ReadingPlan.lastBlock]). Implementations word the explanation for a
     * part ("Ce chapitre fait…"); this default reasons on the part's length with the whole-document wording.
     */
    fun suggest(
        document: DocumentInfo,
        part: DocumentPart?,
        goal: Goal,
        minutes: Int,
        history: List<SessionRecord>,
        wordsPerMinute: Int,
    ): Suggestion {
        if (part == null) return suggest(document, goal, minutes, history, wordsPerMinute)
        val scaled = document.copy(stats = document.stats.copy(wordCount = part.wordCount))
        val suggestion = suggest(scaled, goal, minutes, history, wordsPerMinute)
        return suggestion.copy(plan = suggestion.plan.copy(firstBlock = part.firstBlock, lastBlock = part.lastBlock))
    }

    /** Indicative minutes for [plan] on [document]. */
    fun estimateMinutes(document: DocumentInfo, plan: ReadingPlan, wordsPerMinute: Int): Int

    fun skeleton(content: DocumentContent): Skeleton

    /** Spreads [minutes] over the sections in proportion to what [skeleton] leaves to read (or the full text when it is null). */
    fun timeBudget(content: DocumentContent, skeleton: Skeleton?, minutes: Int): TimeBudget

    /** Like [timeBudget], spreading the time over the part that [plan] covers only: sections outside it get nothing. */
    fun timeBudget(content: DocumentContent, skeleton: Skeleton?, minutes: Int, plan: ReadingPlan): TimeBudget {
        val base = timeBudget(content, skeleton, minutes)
        val first = plan.firstBlock ?: return base
        val last = plan.lastBlock ?: return base
        val inside = content.sections.map { it.lastBlock >= first && it.firstBlock <= last }
        var sum = 0L
        base.secondsBySection.forEachIndexed { i, seconds -> if (inside.getOrElse(i) { false }) sum += seconds }
        if (sum <= 0L) return base
        val total = minutes * 60
        return TimeBudget(
            total,
            base.secondsBySection.mapIndexed { i, seconds -> if (inside.getOrElse(i) { false }) (seconds.toLong() * total / sum).toInt() else 0 },
        )
    }

    /**
     * What the voice says, in order, starting at [fromBlock]: cleaned text (no page numbers, footnotes or bracketed references,
     * abbreviations spelled out, pronunciations from [dictionary] applied), captions read, formulas announced.
     * With [skimOnly], only the skeleton is spoken, with a cue between sections.
     */
    fun speech(
        content: DocumentContent,
        language: String,
        skimOnly: Boolean,
        dictionary: List<PronunciationEntry>,
        fromBlock: Int = 0,
    ): List<SpeechItem>

    fun evidence(technique: Technique): Evidence

    fun references(): List<Reference>

    /** The limits of the studies, for the "Limites des études" box. */
    fun studyLimits(): List<String>
}

@Serializable
enum class SessionRating { USEFUL, NOT_USEFUL }

/** One reading session, kept on the phone. It feeds the progress screen and the personal tuning of suggestions. */
data class SessionRecord(
    val id: Long,
    val documentId: String,
    val docType: DocType,
    val goal: Goal,
    val minutes: Int,
    val plan: ReadingPlan,
    val ruleId: String?,
    val startedAt: Long,
    val endedAt: Long? = null,
    /** Seconds actually spent with the session on screen or the voice playing. */
    val activeSeconds: Int = 0,
    val rating: SessionRating? = null,
    val quizCorrect: Int? = null,
    val quizTotal: Int? = null,
    val recallFound: Int? = null,
    val recallTotal: Int? = null,
)

/** A word or name and how the voice should say it. */
@Serializable
data class PronunciationEntry(
    val id: Long = 0,
    val written: String,
    val spoken: String,
    /** ISO 639-1 code, or null for every language. */
    val language: String? = null,
)
