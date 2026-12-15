package io.github.benidrissa.lectio.testing

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AiModelInfo
import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.AudioAvailability
import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.AudioRequest
import io.github.benidrissa.lectio.model.AudioState
import io.github.benidrissa.lectio.model.AudioStatus
import io.github.benidrissa.lectio.model.BackupReport
import io.github.benidrissa.lectio.model.BackupService
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.Coach
import io.github.benidrissa.lectio.model.CoverCandidate
import io.github.benidrissa.lectio.model.CoverPages
import io.github.benidrissa.lectio.model.CoverSearch
import io.github.benidrissa.lectio.model.CoverService
import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.DocumentTranslation
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.EvidenceLevel
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.ImportService
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmUsage
import io.github.benidrissa.lectio.model.LookupRequest
import io.github.benidrissa.lectio.model.MemoryKeySentenceStore
import io.github.benidrissa.lectio.model.MemorySocraticStore
import io.github.benidrissa.lectio.model.NewDocument
import io.github.benidrissa.lectio.model.OtherMeaning
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.ProgressRepository
import io.github.benidrissa.lectio.model.ProgressSummary
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.PronunciationRepository
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionService
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.RecallIdea
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.RecallService
import io.github.benidrissa.lectio.model.Reference
import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.model.ReviewScheduler
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.SessionRecord
import io.github.benidrissa.lectio.model.SessionRepository
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.Skeleton
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.model.SpeechItem
import io.github.benidrissa.lectio.model.SpeechKind
import io.github.benidrissa.lectio.model.Suggestion
import io.github.benidrissa.lectio.model.SyncLinking
import io.github.benidrissa.lectio.model.SyncService
import io.github.benidrissa.lectio.model.SyncState
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.model.TimeBudget
import io.github.benidrissa.lectio.model.TranslatedBlock
import io.github.benidrissa.lectio.model.TranslatedOrigin
import io.github.benidrissa.lectio.model.TranslationAvailability
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationException
import io.github.benidrissa.lectio.model.TranslationFailure
import io.github.benidrissa.lectio.model.TranslationHint
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.model.TranslationSession
import io.github.benidrissa.lectio.model.TranslationState
import io.github.benidrissa.lectio.model.TranslationView
import io.github.benidrissa.lectio.model.Translator
import io.github.benidrissa.lectio.model.VoiceEngine
import io.github.benidrissa.lectio.model.VoiceGender
import io.github.benidrissa.lectio.model.VoiceInfo
import io.github.benidrissa.lectio.model.VoiceReadiness
import io.github.benidrissa.lectio.model.VoiceRepository
import io.github.benidrissa.lectio.model.VoiceStatus
import io.github.benidrissa.lectio.model.WordMeaning
import io.github.benidrissa.lectio.model.readingMinutes
import io.github.benidrissa.lectio.model.sentence
import io.github.benidrissa.lectio.model.sentenceCount
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Locale

/**
 * The whole app in memory, for tests, previews and screenshots. Every part is a simple, working stand-in whose state can be read and
 * changed from a test. Nothing here touches Android.
 */
class FakeGraph(
    initialDocuments: List<DocumentInfo> = listOf(Samples.article(), Samples.novel(), Samples.report()),
) : LectioGraph {
    override val documents: FakeDocuments = FakeDocuments(initialDocuments)
    override val importer: FakeImporter = FakeImporter(documents)
    override val coach: FakeCoach = FakeCoach()
    override val sessions: FakeSessions = FakeSessions()
    override val questions: FakeQuestions = FakeQuestions()
    override val recall: FakeRecall = FakeRecall()
    override val reviews: FakeReviews = FakeReviews()
    override val audio: FakeAudio = FakeAudio()
    override val voices: FakeVoices = FakeVoices()
    override val dictation: FakeDictation = FakeDictation()
    override val ai: FakeAi = FakeAi()
    override val settings: FakeSettings = FakeSettings()
    override val pronunciation: FakePronunciation = FakePronunciation()
    override val progress: FakeProgress = FakeProgress()
    override val backup: FakeBackup = FakeBackup()
    override val keySentences: MemoryKeySentenceStore = MemoryKeySentenceStore()
    override val socratic: MemorySocraticStore = MemorySocraticStore()
    override val sync: FakeSync = FakeSync()
    override val covers: FakeCovers = FakeCovers(documents)
    override val translator: FakeTranslator =
        FakeTranslator { id ->
            // FakeDocuments never suspends: reading the content here is not blocking anything.
            try {
                runBlocking { documents.content(id) }
            } catch (e: NoSuchElementException) {
                null
            }
        }
}

class FakeDocuments(initial: List<DocumentInfo>) : DocumentRepository {
    val all = MutableStateFlow(initial)
    val contents = HashMap<String, DocumentContent>()
    val seen = HashMap<String, MutableSet<Int>>()

    override fun observeAll(): Flow<List<DocumentInfo>> = all

    override fun observe(id: String): Flow<DocumentInfo?> = all.map { list -> list.firstOrNull { it.id == id } }

    override suspend fun get(id: String): DocumentInfo? = all.value.firstOrNull { it.id == id }

    override suspend fun content(id: String): DocumentContent {
        if (all.value.none { it.id == id }) throw NoSuchElementException(id)
        return contents[id] ?: Samples.contentOf(id)
    }

    override fun imagePath(id: String, relative: String): String = "/nonexistent/$id/$relative"

    override suspend fun add(document: NewDocument): DocumentInfo {
        val info =
            DocumentInfo(
                id = "doc-${all.value.size + 1}",
                title = document.title,
                author = document.author,
                language = document.language,
                format = document.format,
                source = document.source,
                sourceLabel = document.sourceLabel,
                docType = document.detectedType,
                detectedType = document.detectedType,
                stats = document.stats,
                pageCount = document.pageCount,
                addedAt = 1_700_000_000_000,
                warnings = document.warnings,
            )
        contents[info.id] = document.content
        all.update { listOf(info) + it }
        return info
    }

    private fun change(id: String, transform: (DocumentInfo) -> DocumentInfo) {
        all.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    override suspend fun setPosition(id: String, block: Int) {
        val total = content(id).blocks.size.coerceAtLeast(1)
        change(id) { it.copy(lastBlock = block, progress = block.toFloat() / total, lastOpenedAt = 1_700_000_100_000) }
    }

    override suspend fun markSeen(id: String, blocks: Collection<Int>) {
        val set = seen.getOrPut(id) { HashSet() }
        set.addAll(blocks)
        val total = content(id).blocks.size.coerceAtLeast(1)
        change(id) { it.copy(coverage = set.size.toFloat() / total) }
    }

    override suspend fun seenBlocks(id: String): Set<Int> = seen[id].orEmpty()

    override suspend fun setLanguage(id: String, language: String) = change(id) { it.copy(language = language) }

    override suspend fun setDocType(id: String, type: DocType?) = change(id) { it.copy(docType = type ?: it.detectedType) }

    override suspend fun setFinished(id: String, finished: Boolean) = change(id) { it.copy(finishedAt = if (finished) 1_700_000_200_000 else null) }

    override suspend fun rename(id: String, title: String) = change(id) { it.copy(title = title) }

    /** The cover each document had before one was chosen for it, to put it back. */
    private val importCovers = HashMap<String, String?>()

    override suspend fun setCover(id: String, picture: File): Boolean {
        val document = get(id) ?: return false
        if (!document.coverChosen) importCovers[id] = document.coverPath
        change(id) { it.copy(coverPath = picture.absolutePath, coverChosen = true) }
        return true
    }

    override suspend fun resetCover(id: String) = change(id) { if (it.coverChosen) it.copy(coverPath = importCovers[id], coverChosen = false) else it }

    override suspend fun delete(id: String) {
        all.update { list -> list.filterNot { it.id == id } }
    }
}

/**
 * Covers changed in memory. A document has pages to offer when it keeps an original ([DocumentInfo.originalPath]), as many as
 * its [DocumentInfo.pageCount]. What was asked is listed in [calls], in order.
 */
class FakeCovers(private val documents: FakeDocuments) : CoverService {
    val calls = mutableListOf<String>()

    /** The picture of a page (1 based) as an encoded image. Null, the default, is a page that could not be drawn. */
    var pagePicture: (page: Int) -> ByteArray? = { null }

    /** The file that becomes the cover, whatever was chosen. It need not exist: a cover whose file is missing shows the letters. */
    var picture: File = File("/nonexistent/cover-chosen.jpg")

    /** True: nothing can be made a cover, as when the storage is full or the picture is unreadable. */
    var failing = false

    /** What the catalogue answers to a search, whatever the document. */
    var searchResult: CoverSearch = CoverSearch.NoneFound

    /** The small picture of a candidate, encoded. Null, the default, is a picture that could not be fetched. */
    var candidatePicture: (CoverCandidate) -> ByteArray? = { null }

    override suspend fun pages(documentId: String, firstPage: Int, count: Int, widthPx: Int): CoverPages {
        val document = documents.get(documentId)
        val total = if (document?.originalPath != null) document.pageCount ?: 0 else 0
        val last = minOf(total, firstPage + count - 1)
        calls += "pages $documentId $firstPage..$last"
        return CoverPages(total, firstPage, (firstPage..last).map { pagePicture(it) })
    }

    override suspend fun usePage(documentId: String, page: Int): Boolean {
        calls += "page $documentId $page"
        return !failing && documents.setCover(documentId, picture)
    }

    override suspend fun usePicture(documentId: String, uri: String): Boolean {
        calls += "picture $documentId $uri"
        return !failing && documents.setCover(documentId, picture)
    }

    override suspend fun useOriginal(documentId: String) {
        calls += "original $documentId"
        documents.resetCover(documentId)
    }

    override suspend fun search(documentId: String): CoverSearch {
        calls += "search $documentId"
        return searchResult
    }

    override suspend fun candidatePicture(candidate: CoverCandidate): ByteArray? = candidatePicture.invoke(candidate)

    override suspend fun useCandidate(documentId: String, candidate: CoverCandidate): Boolean {
        calls += "candidate $documentId ${candidate.id}"
        return !failing && documents.setCover(documentId, picture)
    }

    override suspend fun fetchByIsbn(documentId: String): Boolean {
        calls += "isbn $documentId"
        val found = (searchResult as? CoverSearch.Found)?.takeIf { it.byIsbn } ?: return false
        return useCandidate(documentId, found.candidates.first())
    }
}

class FakeImporter(private val documents: FakeDocuments) : ImportService {
    /** Set to make the next import fail with this progress. */
    var failure: ImportProgress.Failed? = null

    private fun run(title: String, source: SourceKind): Flow<ImportProgress> =
        flow {
            emit(ImportProgress.Working(ImportStage.READING, 0.3f))
            val failed = failure
            if (failed != null) {
                emit(failed)
                return@flow
            }
            emit(ImportProgress.Working(ImportStage.ANALYZING, null))
            val content = Samples.articleContent()
            val info =
                documents.add(
                    NewDocument(
                        title = title,
                        author = null,
                        language = "fr",
                        format = DocFormat.PDF,
                        source = source,
                        sourceLabel = title,
                        detectedType = DocType.SCIENTIFIC_ARTICLE,
                        stats = Samples.article().stats,
                        pageCount = 12,
                        content = content,
                        warnings = emptySet(),
                        imagesDir = null,
                        cover = null,
                        original = null,
                    ),
                )
            emit(ImportProgress.Done(info))
        }

    override fun importUri(uri: String, source: SourceKind): Flow<ImportProgress> = run(uri.substringAfterLast('/'), source)

    override fun importUrl(url: String): Flow<ImportProgress> = run(url, SourceKind.URL)

    override fun importText(title: String?, text: String): Flow<ImportProgress> = run(title ?: "Texte partagé", SourceKind.SHARED)
}

class FakeCoach : Coach {
    override fun stats(content: DocumentContent): DocStats =
        DocStats(wordCount = content.sections.sumOf { it.wordCount }, sectionCount = content.sections.size)

    override fun detectType(content: DocumentContent, stats: DocStats, format: DocFormat): DocType = DocType.UNKNOWN

    override fun suggest(document: DocumentInfo, goal: Goal, minutes: Int, history: List<SessionRecord>, wordsPerMinute: Int): Suggestion {
        val words = document.stats.wordCount
        if (document.docType == DocType.NARRATIVE) {
            return Suggestion(
                plan = ReadingPlan(),
                ruleId = "narrative",
                title = "Lecture normale",
                explanation = "Ce récit se lit ou s'écoute normalement : les études sur ces techniques portent sur des textes informatifs.",
                estimatedMinutes = readingMinutes(words, wordsPerMinute),
            )
        }
        return when (goal) {
            Goal.TRIAGE ->
                Suggestion(
                    plan = ReadingPlan(reading = ReadingMode.SKIM),
                    ruleId = "triage-skim",
                    title = "Survol",
                    explanation =
                        "Ce document fait $words mots et vous avez $minutes minutes. Je vous propose un survol : résumé, figures, " +
                            "conclusion et première phrase de chaque paragraphe. Les études montrent que cela aide à retenir les idées " +
                            "principales, mais pas les détails.",
                    estimatedMinutes = minOf(minutes, 5),
                )
            Goal.UNDERSTAND ->
                Suggestion(
                    plan = ReadingPlan(prequestions = true, reading = ReadingMode.SKIM_THEN_TARGETED),
                    ruleId = "understand-prequestions",
                    title = "Pré-questions, survol, lecture ciblée",
                    explanation = "Quelques questions avant de lire, puis un survol et la lecture des passages qui comptent.",
                    estimatedMinutes = minutes,
                )
            Goal.RETAIN ->
                Suggestion(
                    plan = ReadingPlan(prequestions = true, reading = ReadingMode.FULL, recall = true, spacedReviews = true),
                    ruleId = "retain-routine",
                    title = "Routine complète",
                    explanation = "Pré-questions, lecture, rappel de mémoire, puis révisions espacées pour retenir durablement.",
                    notes = listOf("Cette combinaison n'a pas été testée telle quelle par la recherche."),
                    estimatedMinutes = minutes,
                )
        }
    }

    override fun estimateMinutes(document: DocumentInfo, plan: ReadingPlan, wordsPerMinute: Int): Int =
        readingMinutes(if (plan.reading == ReadingMode.FULL) document.stats.wordCount else document.stats.wordCount / 3, wordsPerMinute)

    override fun skeleton(content: DocumentContent): Skeleton =
        Skeleton(
            content.blocks.map { block ->
                val role = content.sections.getOrNull(block.section)?.role
                when {
                    block.kind == BlockKind.HEADING || block.kind == BlockKind.CAPTION || block.kind == BlockKind.IMAGE -> SkimLevel.FULL
                    block.kind == BlockKind.REFERENCE || block.kind == BlockKind.FOOTNOTE -> SkimLevel.DIMMED
                    role == SectionRole.ABSTRACT || role == SectionRole.CONCLUSION -> SkimLevel.FULL
                    else -> SkimLevel.FIRST_SENTENCE
                }
            },
        )

    override fun timeBudget(content: DocumentContent, skeleton: Skeleton?, minutes: Int): TimeBudget {
        val total = minutes * 60
        val words = content.sections.map { it.wordCount.coerceAtLeast(1) }
        val sum = words.sum().coerceAtLeast(1)
        return TimeBudget(total, words.map { it * total / sum })
    }

    override fun speech(
        content: DocumentContent,
        language: String,
        skimOnly: Boolean,
        dictionary: List<PronunciationEntry>,
        fromBlock: Int,
    ): List<SpeechItem> {
        val skeleton = skeleton(content)
        val items = ArrayList<SpeechItem>()
        for (block in content.blocks) {
            if (block.index < fromBlock || block.sentenceCount == 0) continue
            when (block.kind) {
                BlockKind.HEADING -> items.add(SpeechItem(block.index, 0, block.text, SpeechKind.HEADING))
                BlockKind.CAPTION -> items.add(SpeechItem(block.index, 0, block.text, SpeechKind.CAPTION))
                BlockKind.PARAGRAPH, BlockKind.LIST_ITEM, BlockKind.QUOTE -> {
                    val level = skeleton.level(block.index)
                    if (skimOnly && level == SkimLevel.DIMMED) continue
                    val count = if (skimOnly && level == SkimLevel.FIRST_SENTENCE) 1 else block.sentenceCount
                    for (i in 0 until count) items.add(SpeechItem(block.index, i, block.sentence(i)))
                }
                else -> Unit
            }
        }
        return items
    }

    override fun evidence(technique: Technique): Evidence =
        when (technique) {
            Technique.SKIM ->
                Evidence(technique, EvidenceLevel.MODERATE, "pour les idées principales", "Le survol aide à retenir les idées importantes d'un texte.", "Ce mode retient l'essentiel, pas les détails.", listOf("duggan2009"))
            Technique.PREQUESTIONS ->
                Evidence(technique, EvidenceLevel.HIGH, "pour l'information visée", "Essayer de répondre avant de lire aide à retenir ce sur quoi portent les questions.", "Les pré-questions aident surtout à retenir ce sur quoi elles portent.", listOf("sthilaire2024"))
            Technique.RECALL, Technique.SPACED_REVIEW ->
                Evidence(technique, EvidenceLevel.HIGH, "", "Se tester et espacer les révisions sont des techniques d'utilité élevée.", "Les intervalles sont indicatifs.", listOf("dunlosky2013"))
            Technique.FULL_ROUTINE ->
                Evidence(technique, EvidenceLevel.UNTESTED, "", "Chaque technique a été étudiée seule.", "Cette combinaison n'a pas été testée telle quelle par la recherche.", listOf("dunlosky2013"))
            Technique.LISTENING ->
                Evidence(technique, EvidenceLevel.HIGH, "compréhension équivalente", "Lire ou écouter donne une compréhension globalement équivalente.", "La lecture garde un avantage pour les inférences.", listOf("clinton2022"))
        }

    override fun references(): List<Reference> =
        listOf(
            Reference("duggan2009", "Duggan, G. B., et Payne, S. J. (2009). Text skimming. Journal of Experimental Psychology: Applied, 15(3), 228–242.", "https://doi.org/10.1037/a0016995"),
            Reference("sthilaire2024", "St. Hilaire, K. J., Chan, J. C. K., et Ahn, D. (2024). Guessing as a learning intervention. Psychonomic Bulletin & Review, 31, 411–441.", "https://doi.org/10.3758/s13423-023-02353-8"),
            Reference("dunlosky2013", "Dunlosky, J. et al. (2013). Improving students' learning with effective learning techniques. PSPI, 14(1), 4–58.", "https://doi.org/10.1177/1529100612453266"),
            Reference("clinton2022", "Clinton-Lisell, V. (2022). Listening ears or reading eyes. Review of Educational Research.", "https://doi.org/10.3102/00346543211060871"),
        )

    override fun studyLimits(): List<String> = listOf("La plupart des études portent sur des étudiants, des textes courts de vulgarisation, en anglais, en laboratoire.")
}

class FakeSessions : SessionRepository {
    val all = MutableStateFlow<List<SessionRecord>>(emptyList())

    override fun observeAll(): Flow<List<SessionRecord>> = all

    override suspend fun history(): List<SessionRecord> = all.value

    override suspend fun get(id: Long): SessionRecord? = all.value.firstOrNull { it.id == id }

    override suspend fun unfinished(documentId: String): SessionRecord? = all.value.lastOrNull { it.documentId == documentId && it.endedAt == null }

    override suspend fun start(documentId: String, docType: DocType, goal: Goal, minutes: Int, plan: ReadingPlan, ruleId: String?): SessionRecord {
        val record = SessionRecord(all.value.size + 1L, documentId, docType, goal, minutes, plan, ruleId, startedAt = 1_700_000_000_000)
        all.update { it + record }
        return record
    }

    private fun change(id: Long, transform: (SessionRecord) -> SessionRecord) = all.update { list -> list.map { if (it.id == id) transform(it) else it } }

    override suspend fun addActiveSeconds(id: Long, seconds: Int) = change(id) { it.copy(activeSeconds = it.activeSeconds + seconds) }

    override suspend fun finish(id: Long) = change(id) { it.copy(endedAt = 1_700_000_900_000) }

    override suspend fun rate(id: Long, rating: SessionRating) = change(id) { it.copy(rating = rating) }

    override suspend fun setQuiz(id: Long, correct: Int, total: Int) = change(id) { it.copy(quizCorrect = correct, quizTotal = total) }

    override suspend fun setRecall(id: Long, found: Int, total: Int) = change(id) { it.copy(recallFound = found, recallTotal = total) }
}

class FakeQuestions : QuestionService {
    val all = MutableStateFlow<List<Question>>(emptyList())
    var currentEngine: AiEngineKind = AiEngineKind.RULES

    override fun observe(documentId: String): Flow<List<Question>> = all.map { list -> list.filter { it.documentId == documentId } }

    override suspend fun engine(): AiEngineKind = currentEngine

    override fun generate(documentId: String, focus: PlanFocus, maxQuestions: Int): Flow<GenerationProgress> =
        flow {
            emit(GenerationProgress.Working(0, 3, currentEngine))
            if (all.value.none { it.documentId == documentId }) {
                all.update { it + Samples.questions(documentId).take(maxQuestions).map { q -> q.copy(origin = currentEngine) } }
            }
            emit(GenerationProgress.Done(all.value.count { it.documentId == documentId }, 1, currentEngine))
        }

    private fun change(id: Long, transform: (Question) -> Question) = all.update { list -> list.map { if (it.id == id) transform(it) else it } }

    override suspend fun saveGuess(questionId: Long, guess: String?, mode: AnswerMode) =
        change(questionId) { it.copy(guess = guess, guessMode = mode, guessedAt = 1_700_000_000_000) }

    override suspend fun revealAll(documentId: String) = all.update { list -> list.map { if (it.documentId == documentId) it.copy(revealed = true) else it } }

    override suspend fun judgeGuess(questionId: Long, wasRight: Boolean) = change(questionId) { it.copy(guessWasRight = wasRight) }

    override suspend fun flag(questionId: Long) = change(questionId) { it.copy(flagged = true) }
}

class FakeRecall : RecallService {
    val all = MutableStateFlow<List<RecallResult>>(emptyList())
    var engine: AiEngineKind = AiEngineKind.RULES

    override fun observe(documentId: String): Flow<List<RecallResult>> = all.map { list -> list.filter { it.documentId == documentId } }

    override suspend fun compare(documentId: String, sessionId: Long?, text: String, mode: AnswerMode, focus: PlanFocus): RecallResult {
        val content = Samples.contentOf(documentId)
        val ideas =
            content.blocks
                .filter { it.kind == BlockKind.PARAGRAPH }
                .take(4)
                .mapIndexed { i, block ->
                    val first = block.sentence(0)
                    RecallIdea(first, Passage(block.index, 0, first.length), found = text.isNotBlank() && i % 2 == 0)
                }
        val result = RecallResult(all.value.size + 1L, documentId, sessionId, text, mode, ideas, engine, createdAt = 1_700_000_500_000)
        all.update { it + result }
        return result
    }
}

class FakeReviews : ReviewRepository {
    val all = MutableStateFlow<List<ReviewCard>>(emptyList())

    /** Fills the deck with the sample questions, all due at [dueAt]. */
    fun seed(dueAt: Long = 0) {
        all.value =
            Samples.questions().map {
                ReviewCard(it.id, it.id, it.documentId, Samples.article().title, it.text, it.answer, it.quote, it.passage, dueAt)
            }
    }

    override fun observeAll(): Flow<List<ReviewCard>> = all

    override suspend fun due(now: Long): List<ReviewCard> = all.value.filter { it.dueAt <= now }.sortedBy { it.dueAt }

    override suspend fun dueCount(now: Long): Int = due(now).size

    override suspend fun createForDocument(documentId: String, now: Long): Int {
        val existing = all.value.map { it.questionId }.toSet()
        val fresh =
            Samples.questions(documentId).filter { it.id !in existing }.map {
                ReviewCard(it.id, it.id, documentId, Samples.article().title, it.text, it.answer, it.quote, it.passage, ReviewScheduler.firstDue(now))
            }
        all.update { it + fresh }
        return fresh.size
    }

    override suspend fun review(cardId: Long, grade: ReviewGrade, now: Long) =
        all.update { list -> list.map { if (it.id == cardId) ReviewScheduler.next(it, grade, now) else it } }

    override suspend fun remove(cardId: Long) = all.update { list -> list.filterNot { it.id == cardId } }

    override suspend fun nextDueAt(): Long? = all.value.minOfOrNull { it.dueAt }
}

class FakeAudio : AudioController {
    private val _state = MutableStateFlow(AudioState())
    override val state: StateFlow<AudioState> = _state
    var request: AudioRequest? = null

    /** Lets a test put the player in any state. */
    fun set(state: AudioState) {
        _state.value = state
    }

    override fun start(request: AudioRequest) {
        this.request = request
        val item = request.items.getOrNull(request.startIndex)
        _state.value =
            AudioState(
                status = AudioStatus.PLAYING,
                documentId = request.documentId,
                title = request.title,
                index = request.startIndex,
                total = request.items.size,
                block = item?.block,
                sentence = item?.sentence,
                speed = _state.value.speed,
                skim = request.skim,
                translated = request.source?.translates == true,
                preparable = request.source == null,
            )
    }

    override fun play() = _state.update { it.copy(status = AudioStatus.PLAYING) }

    override fun pause() = _state.update { it.copy(status = AudioStatus.PAUSED) }

    override fun stop() {
        _state.value = AudioState(speed = _state.value.speed)
    }

    override fun seekTo(index: Int) {
        val item = request?.items?.getOrNull(index) ?: return
        _state.update { it.copy(index = index, block = item.block, sentence = item.sentence) }
    }

    override fun seekToBlock(block: Int, sentence: Int) {
        val index = request?.items?.indexOfFirst { it.block > block || (it.block == block && it.sentence >= sentence) } ?: -1
        if (index >= 0) seekTo(index)
    }

    override fun rewind(seconds: Int) = seekTo((_state.value.index - 1).coerceAtLeast(0))

    override fun forward(seconds: Int) = seekTo(_state.value.index + 1)

    override fun repeatSentence() = Unit

    override fun setSpeed(speed: Float) = _state.update { it.copy(speed = speed.coerceIn(0.8f, 2f)) }

    override fun setSleepTimer(minutes: Int?) = _state.update { it.copy(sleepTimerEndsAt = minutes?.let { m -> 1_700_000_000_000 + m * 60_000L }) }

    override fun prepareAll() = _state.update { it.copy(preparedItems = it.total) }

    /** How many times the reader said that what the request's source gives had changed. */
    var refreshes = 0

    override fun refreshAhead() {
        refreshes++
    }
}

class FakeVoices : VoiceRepository {
    private val _voices =
        MutableStateFlow(
            listOf(
                VoiceInfo("system:fr-fr-x-vlf-local", VoiceEngine.SYSTEM, "Voix du téléphone (français)", "fr", "fr-FR", VoiceGender.FEMALE, VoiceStatus.READY, recommended = true),
                VoiceInfo(
                    "embedded:piper-fr-siwis",
                    VoiceEngine.EMBEDDED,
                    "Siwis (Piper)",
                    "fr",
                    "fr-FR",
                    VoiceGender.FEMALE,
                    VoiceStatus.NOT_DOWNLOADED,
                    sizeBytes = 63_000_000,
                    license = "CC BY 4.0",
                    credits = "Voix SIWIS, Université de Genève",
                    note = "Rapide, convient aux téléphones anciens.",
                ),
                VoiceInfo("embedded:kokoro-en", VoiceEngine.EMBEDDED, "Kokoro (anglais)", "en", "en-US", VoiceGender.FEMALE, VoiceStatus.NOT_DOWNLOADED, sizeBytes = 330_000_000, license = "Apache 2.0"),
            ),
        )
    override val voices: StateFlow<List<VoiceInfo>> = _voices
    val selectedIds = MutableStateFlow<Map<String, String>>(emptyMap())
    var previewed: String? = null
    var unmetered: Boolean = true

    fun set(voices: List<VoiceInfo>) {
        _voices.value = voices
    }

    override suspend fun refresh() = Unit

    private fun chosenFor(ids: Map<String, String>, language: String): VoiceInfo? =
        _voices.value.firstOrNull { it.id == ids[language] && it.language == language && it.validated && it.status == VoiceStatus.READY }

    /**
     * The languages that have a chosen and accepted voice, French first. A voice that is no longer in the list still counts (as in
     * the app, where the settings hold the acceptance); one that is listed counts when it is validated.
     */
    private fun chosenLanguages(ids: Map<String, String>): List<String> =
        ids.filter { (_, id) -> _voices.value.firstOrNull { it.id == id }?.validated ?: true }
            .keys.sortedWith(compareBy({ if (it == "fr") 0 else if (it == "en") 1 else 2 }, { it }))

    // The rule of the app: a known language is itself ("fr-CA" and "FR" are French); an unknown one ("und", blank) is the only
    // language with a chosen voice.
    private fun resolve(ids: Map<String, String>, language: String): String =
        Locale.forLanguageTag(language.trim().replace('_', '-')).language.lowercase(Locale.ROOT)
            .ifEmpty { chosenLanguages(ids).singleOrNull().orEmpty() }

    override fun selected(language: String): Flow<VoiceInfo?> =
        selectedIds.map { ids -> resolve(ids, language).takeIf { it.isNotEmpty() }?.let { chosenFor(ids, it) } }

    override suspend fun availability(language: String): AudioAvailability = readiness(language).availability

    override suspend fun readiness(language: String): VoiceReadiness {
        val ids = selectedIds.value
        val chosen = chosenLanguages(ids)
        val lang = resolve(ids, language)
        val ready = _voices.value.filter { it.status == VoiceStatus.READY }
        if (lang.isEmpty()) {
            val availability =
                when {
                    chosen.size > 1 -> AudioAvailability.NEEDS_LANGUAGE
                    ready.isNotEmpty() -> AudioAvailability.NEEDS_VALIDATION
                    else -> AudioAvailability.NEEDS_DOWNLOAD
                }
            return VoiceReadiness(availability, "", chosen)
        }
        if (chosenFor(ids, lang) != null) return VoiceReadiness(AudioAvailability.READY, lang, chosen)
        val missing = ids[lang]?.let { id -> ready.none { it.id == id } } ?: false
        val availability = if (ready.any { it.language == lang }) AudioAvailability.NEEDS_VALIDATION else AudioAvailability.NEEDS_DOWNLOAD
        return VoiceReadiness(availability, lang, chosen, chosenVoiceMissing = missing)
    }

    override suspend fun preview(voiceId: String) {
        previewed = voiceId
    }

    override fun stopPreview() {
        previewed = null
    }

    override suspend fun select(voiceId: String) {
        val voice = _voices.value.firstOrNull { it.id == voiceId } ?: return
        _voices.update { list -> list.map { if (it.id == voiceId) it.copy(validated = true) else it } }
        selectedIds.update { it + (voice.language to voiceId) }
    }

    override fun download(voiceId: String, allowMetered: Boolean) =
        _voices.update { list -> list.map { if (it.id == voiceId) it.copy(status = VoiceStatus.READY, downloadProgress = null) else it } }

    override fun cancelDownload(voiceId: String) = Unit

    override suspend fun delete(voiceId: String) =
        _voices.update { list -> list.map { if (it.id == voiceId) it.copy(status = VoiceStatus.NOT_DOWNLOADED, validated = false) else it } }

    override suspend fun benchmark(voiceId: String): Float? = 0.4f

    override fun isUnmetered(): Boolean = unmetered

    override fun openSystemVoiceSettings() = Unit
}

class FakeDictation : Dictation {
    override var available: Boolean = true
    var result: DictationEvent = DictationEvent.Final("Le survol aide à retenir les idées importantes.")

    override fun listen(language: String): Flow<DictationEvent> = flowOf(DictationEvent.Partial("Le survol"), result)
}

class FakeAi : AiManager {
    private val _status = MutableStateFlow(AiStatus(localSupported = true))
    override val status: StateFlow<AiStatus> = _status
    override val catalog: List<AiModelInfo> =
        listOf(AiModelInfo("gemma-4-e2b", "Gemma 4 E2B", 2_580_000_000, "Apache 2.0", "Pour les téléphones récents avec 8 Go de mémoire ou plus.", 8))
    var reply: String? = null

    /** Everything the model was asked, oldest first. */
    val requests = ArrayList<LlmRequest>()

    /** What an answer says it used and which model wrote it, for the tests that add up a cost. */
    var usage: LlmUsage? = null
    var model: String = "fake"

    /** When set, the next requests fail with it. */
    var failure: LlmException? = null

    fun set(status: AiStatus) {
        _status.value = status
    }

    override suspend fun ready(): AiEngineKind? =
        when {
            _status.value.installedModel != null -> AiEngineKind.LOCAL_MODEL
            _status.value.cloudKeySet && _status.value.cloudConsent -> AiEngineKind.CLOUD
            else -> null
        }

    override suspend fun complete(request: LlmRequest): LlmReply {
        val engine = ready() ?: throw LlmException(LlmFailure.NOT_READY)
        requests.add(request)
        failure?.let { throw it }
        return LlmReply(reply ?: "OK", engine, model, usage = usage)
    }

    override fun downloadModel(id: String, allowMetered: Boolean) =
        _status.update { now ->
            val model = catalog.firstOrNull { it.id == id }
            // As the real manager: the model just installed is the one that answers, and the others stay.
            now.copy(installedModel = model, installedModels = if (model == null) now.installedModels else now.installedModels.filter { it.id != id } + model)
        }

    override fun cancelDownload() = _status.update { it.copy(downloadProgress = null, downloadingModelId = null) }

    override fun importModel(uri: String) = downloadModel(catalog.first().id, allowMetered = true)

    override suspend fun selectModel(id: String) =
        _status.update { now -> now.installedModels.firstOrNull { it.id == id }?.let { now.copy(installedModel = it) } ?: now }

    override suspend fun deleteModel(id: String?) =
        _status.update { now ->
            val target = id ?: now.installedModel?.id
            val rest = now.installedModels.filter { it.id != target }
            now.copy(installedModels = rest, installedModel = if (now.installedModel?.id == target) rest.firstOrNull() else now.installedModel)
        }

    override suspend fun setCloudKey(key: String?) = _status.update { it.copy(cloudKeySet = !key.isNullOrBlank()) }

    override suspend fun setCloudConsent(consent: Boolean) = _status.update { it.copy(cloudConsent = consent) }

    override suspend fun setPreference(preference: AiPreference) = _status.update { it.copy(preference = preference) }

    override suspend fun selfTest(): Result<LlmReply> = runCatching { complete(LlmRequest(prompt = "Bonjour")) }

    override fun trimMemory() = Unit
}

class FakeSettings(initial: AppSettings = AppSettings()) : SettingsRepository {
    val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state

    override suspend fun current(): AppSettings = state.value

    override suspend fun update(transform: (AppSettings) -> AppSettings) = state.update(transform)
}

class FakePronunciation : PronunciationRepository {
    val entries = MutableStateFlow<List<PronunciationEntry>>(emptyList())

    override fun observe(): Flow<List<PronunciationEntry>> = entries

    override suspend fun all(): List<PronunciationEntry> = entries.value

    override suspend fun save(entry: PronunciationEntry) {
        val saved = if (entry.id == 0L) entry.copy(id = (entries.value.maxOfOrNull { it.id } ?: 0L) + 1) else entry
        entries.update { list -> list.filterNot { it.id == saved.id } + saved }
    }

    override suspend fun delete(id: Long) = entries.update { list -> list.filterNot { it.id == id } }
}

class FakeProgress : ProgressRepository {
    val summary =
        MutableStateFlow(
            ProgressSummary(
                documentsTotal = 3,
                documentsFinished = 1,
                sessionsTotal = 7,
                sessionsRated = 5,
                sessionsUseful = 4,
                quizCorrect = 9,
                quizTotal = 12,
                recallFound = 11,
                recallTotal = 16,
                reviewsDone = 14,
                reviewsRemembered = 11,
                cardsTotal = 9,
                cardsDue = 3,
                minutesActive = 96,
                activeDays = listOf(19_670, 19_671, 19_673, 19_674),
                activeDaysThisWeek = 4,
            ),
        )

    override fun observe(): Flow<ProgressSummary> = summary
}

/**
 * The synchronisation in memory: no account is linked until a test sets one in [current]. [connect] shows a code at once, as Google
 * gives one; a test then sets the account, a progress or a failure itself. Every call is remembered in [calls], in order.
 */
class FakeSync(initial: SyncState = SyncState(loaded = true)) : SyncService {
    companion object {
        /** Stands for Google's page: what a linking gives the screen to open. */
        const val SIGN_IN_PAGE = "https://accounts.google.com/o/oauth2/v2/auth?client_id=essai"
    }

    val current = MutableStateFlow(initial)
    override val state: StateFlow<SyncState> = current

    /** "connect <email> <id> <secret>" (what was left empty is left out), "cancel", "sync", "disconnect", "auto true", "wifi false". */
    val calls = ArrayList<String>()

    override fun connect(email: String?, clientId: String?, clientSecret: String?) {
        calls.add(listOfNotNull("connect", email, clientId, clientSecret).joinToString(" "))
        current.update { it.copy(hasClient = true, failure = null, linking = SyncLinking(SIGN_IN_PAGE)) }
    }

    override fun cancelConnect() {
        calls.add("cancel")
        current.update { it.copy(starting = false, linking = null) }
    }

    override fun syncNow() {
        calls.add("sync")
    }

    override suspend fun disconnect() {
        calls.add("disconnect")
        current.update { it.copy(account = null, lastReport = null, progress = null, failure = null) }
    }

    override suspend fun setAuto(on: Boolean) {
        calls.add("auto $on")
        current.update { it.copy(auto = on) }
    }

    override suspend fun setWifiOnly(on: Boolean) {
        calls.add("wifi $on")
        current.update { it.copy(wifiOnly = on) }
    }
}

class FakeBackup : BackupService {
    var result: Result<BackupReport> = Result.success(BackupReport(documents = 3, cards = 9))

    override suspend fun export(targetUri: String, password: CharArray): Result<BackupReport> = result

    override suspend fun import(sourceUri: String, password: CharArray): Result<BackupReport> = result
}

/**
 * Translation in memory, for the screens' tests, previews and screenshots. Each sentence is "translated" by [translate], which by
 * default puts a visible mark in front of it, so that a screenshot shows which text is translated. Nothing is sent anywhere.
 *
 * What a test can do: change [availability]; open a session with [open] and read [sessions]; set the phase, the problem, the spending
 * and the engine of a session with [FakeTranslationSession.set]; read [calls], every call in order, as text ("follow doc 0 3").
 * The reading ahead of the real translator is not imitated: a session translates the blocks it is told are on screen, and the blocks
 * it is asked for one by one, at once. Set [translateOnFollow] to false to keep a session waiting.
 */
class FakeTranslator(private val contentOf: (String) -> DocumentContent? = { null }) : Translator {
    /** Answered by [availability]. */
    var availability: TranslationAvailability = TranslationAvailability(AiEngineKind.CLOUD, cloudReady = true, localReady = true, hint = TranslationHint.NONE)

    /** How one sentence is "translated". The default puts "[T] " in front of it. */
    var translate: (String) -> String = { "[T] $it" }

    /** False: a session says what is on screen is wanted but translates nothing, as a session does while it waits. */
    var translateOnFollow: Boolean = true

    /** Answered by [lookup]. */
    var lookupResult: (LookupRequest) -> Result<WordMeaning> = { request ->
        Result.success(WordMeaning(translate(request.selection), "sens de la phrase", listOf(OtherMeaning("autre", "autre sens")), AiEngineKind.CLOUD, "fake"))
    }

    /**
     * Makes [lookup] answer as the real translator does when the document's spending stands at a step that the person has not
     * accepted: it fails with [TranslationException] (SPENDING_PAUSE) and sends nothing. [lookupResult] is not touched.
     */
    var lookupsPaused: Boolean = false

    /** Answered by [storedBytes]; [clear] sets it to 0. */
    var stored: Long = 0

    /**
     * Every call, in order, as text: "open doc FR_TO_EN", "follow doc 0 3", "followTitles doc 0,4,9", "translateBlock doc 5", "rest doc",
     * "pause doc", "lookup sensible"...
     */
    val calls = ArrayList<String>()

    /** The sessions opened so far, the last one last. */
    val sessions = ArrayList<FakeTranslationSession>()

    private val documents = HashMap<String, MutableStateFlow<DocumentTranslation>>()

    private fun flowOf(documentId: String) = documents.getOrPut(documentId) { MutableStateFlow(DocumentTranslation()) }

    override suspend fun availability(): TranslationAvailability = availability

    override fun document(documentId: String): Flow<DocumentTranslation> = flowOf(documentId)

    override suspend fun setDisplay(documentId: String, display: TranslationDisplay) {
        calls.add("setDisplay $documentId $display")
        flowOf(documentId).update { it.copy(display = display) }
    }

    override suspend fun setSourceLanguage(documentId: String, language: String?) {
        calls.add("setSourceLanguage $documentId $language")
        flowOf(documentId).update { it.copy(sourceLanguage = language) }
    }

    /** Sets what the document is said to have cost, for a screen that shows it. */
    fun setSpent(documentId: String, usd: Double) = flowOf(documentId).update { it.copy(spentUsd = usd) }

    override fun open(documentId: String, direction: TranslationDirection): FakeTranslationSession {
        calls.add("open $documentId $direction")
        val session = FakeTranslationSession(this, documentId, direction) { contentOf(documentId) }
        sessions.add(session)
        return session
    }

    override suspend fun lookup(request: LookupRequest): Result<WordMeaning> {
        calls.add("lookup ${request.selection}")
        if (lookupsPaused) return Result.failure(TranslationException(TranslationProblem.SPENDING_PAUSE))
        return lookupResult(request)
    }

    override suspend fun storedBytes(): Long = stored

    override suspend fun clear(documentId: String?) {
        calls.add("clear $documentId")
        stored = 0
    }
}

/** A session of [FakeTranslator]: translates at once, in memory, and lets a test set what the screen shows. */
class FakeTranslationSession internal constructor(
    private val owner: FakeTranslator,
    val documentId: String,
    val direction: TranslationDirection,
    private val content: () -> DocumentContent?,
) : TranslationSession {
    private val blocks = HashMap<Int, TranslatedBlock>()
    private val failures = HashMap<Int, TranslationFailure>()
    private var revision = 0L
    private var phase = TranslationPhase.IDLE
    private var problem: TranslationProblem? = null
    private var engine: AiEngineKind? = null
    private var pending = 0
    private var spentUsd = 0.0
    private var pauseAtUsd = 2.0
    var closed = false
        private set

    private val _state = MutableStateFlow(snapshot())
    override val state: StateFlow<TranslationState> = _state

    private fun snapshot(): TranslationState {
        val view =
            object : TranslationView {
                override val revision: Long = this@FakeTranslationSession.revision

                private val frozen = HashMap(blocks)
                private val frozenFailures = HashMap(failures)

                override fun get(block: Int): TranslatedBlock? = frozen[block]

                override fun failure(block: Int): TranslationFailure? = frozenFailures[block]
            }
        return TranslationState(view, phase, engine, problem, pending, spentUsd, pauseAtUsd)
    }

    private fun publish() {
        _state.value = snapshot()
    }

    /** Sets what the screen shows of the work. Anything left out stays as it was; [problem] null is "no problem". */
    fun set(
        phase: TranslationPhase = this.phase,
        problem: TranslationProblem? = this.problem,
        engine: AiEngineKind? = this.engine,
        pendingBlocks: Int = this.pending,
        spentUsd: Double = this.spentUsd,
        pauseAtUsd: Double = this.pauseAtUsd,
    ) {
        this.phase = phase
        this.problem = problem
        this.engine = engine
        this.pending = pendingBlocks
        this.spentUsd = spentUsd
        this.pauseAtUsd = pauseAtUsd
        publish()
    }

    /** Marks a block as one that could not be translated. */
    fun fail(block: Int, why: TranslationFailure) {
        failures[block] = why
        publish()
    }

    private fun translated(block: Block): TranslatedBlock {
        val used = engine ?: owner.availability.engine ?: AiEngineKind.CLOUD
        val kept = block.kind == BlockKind.CODE || block.kind == BlockKind.FORMULA || block.kind == BlockKind.REFERENCE || block.text.isBlank()
        if (kept) {
            val starts = block.sentenceStarts.ifEmpty { listOf(0).takeIf { block.text.isNotBlank() }.orEmpty() }
            return TranslatedBlock(block.index, block.text, starts, starts.indices.toList(), TranslatedOrigin.KEPT, engine = used)
        }
        val sentences = block.sentenceStarts.indices.map { block.sentence(it) }.ifEmpty { listOf(block.text) }
        val out = StringBuilder()
        val starts = ArrayList<Int>()
        for (sentence in sentences) {
            if (out.isNotEmpty()) out.append(' ')
            starts.add(out.length)
            out.append(owner.translate(sentence))
        }
        return TranslatedBlock(block.index, out.toString(), starts, sentences.indices.toList(), TranslatedOrigin.MODEL, engine = used, model = "fake", translatedAt = 1_700_000_000_000)
    }

    private fun translate(range: IntRange) {
        val c = content() ?: return
        // A window that says it shows the whole document (Int.MAX_VALUE) is cut to the blocks there are, as the real session cuts it.
        for (i in range.first.coerceAtLeast(0)..range.last.coerceAtMost(c.blocks.lastIndex)) {
            val block = c.blocks.getOrNull(i) ?: continue
            blocks[i] = translated(block)
            failures.remove(i)
        }
        revision++
        publish()
    }

    override fun follow(firstVisible: Int, lastVisible: Int) {
        owner.calls.add("follow $documentId $firstVisible $lastVisible")
        if (owner.translateOnFollow) translate(firstVisible.coerceAtLeast(0)..maxOf(firstVisible, lastVisible))
    }

    override fun translateBlock(block: Int) {
        owner.calls.add("translateBlock $documentId $block")
        translate(block..block)
    }

    override fun followTitles(headings: List<Int>) {
        owner.calls.add("followTitles $documentId ${headings.joinToString(",")}")
        if (!owner.translateOnFollow) return
        val c = content() ?: return
        // Headings only, as the real session: the table of contents is not a way to ask for any block.
        for (i in headings) if (c.blocks.getOrNull(i)?.kind == BlockKind.HEADING) translate(i..i)
    }

    override fun rest() {
        owner.calls.add("rest $documentId")
    }

    override fun pause() {
        owner.calls.add("pause $documentId")
    }

    override fun resume() {
        owner.calls.add("resume $documentId")
        problem = null
        phase = TranslationPhase.IDLE
        publish()
    }

    override fun continueOnPhone() {
        owner.calls.add("continueOnPhone $documentId")
        engine = AiEngineKind.LOCAL_MODEL
        problem = null
        phase = TranslationPhase.IDLE
        publish()
    }

    override fun retranslate(block: Int) {
        owner.calls.add("retranslate $documentId $block")
        translate(block..block)
    }

    override fun close() {
        owner.calls.add("close $documentId")
        closed = true
    }
}
