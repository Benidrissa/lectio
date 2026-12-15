package io.github.benidrissa.lectio.app

import android.content.Context
import io.github.benidrissa.lectio.ai.LectioAi
import io.github.benidrissa.lectio.app.notifications.GatedAudio
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.app.sync.SyncLinkingService
import io.github.benidrissa.lectio.coach.LectioCoach
import io.github.benidrissa.lectio.data.LectioData
import io.github.benidrissa.lectio.engagement.LectioEngagement
import io.github.benidrissa.lectio.importer.LectioChapterPages
import io.github.benidrissa.lectio.importer.LectioCovers
import io.github.benidrissa.lectio.importer.LectioImporter
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AudioController
import io.github.benidrissa.lectio.model.BackupService
import io.github.benidrissa.lectio.model.ChapterPages
import io.github.benidrissa.lectio.model.Coach
import io.github.benidrissa.lectio.model.CoverService
import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.ImportService
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ProgressRepository
import io.github.benidrissa.lectio.model.PronunciationRepository
import io.github.benidrissa.lectio.model.QuestionService
import io.github.benidrissa.lectio.model.RecallService
import io.github.benidrissa.lectio.model.SecretsPort
import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.model.SessionRepository
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.model.SyncService
import io.github.benidrissa.lectio.model.KeySentenceStore
import io.github.benidrissa.lectio.model.SocraticPictureStore
import io.github.benidrissa.lectio.model.SocraticStore
import io.github.benidrissa.lectio.model.Translator
import io.github.benidrissa.lectio.model.VoiceRepository
import io.github.benidrissa.lectio.parsing.LectioParsers
import io.github.benidrissa.lectio.quiz.LectioQuestionService
import io.github.benidrissa.lectio.quiz.LectioRecallService
import io.github.benidrissa.lectio.speech.LectioSpeech
import io.github.benidrissa.lectio.sync.LectioSync
import io.github.benidrissa.lectio.translate.LectioTranslator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * The whole app, wired once for the process. Each part is built the first time something asks for it, so that the first frame waits
 * for none of them: the database, the speech engines and the models are only touched when a screen needs them (and the work itself
 * happens off the main thread, inside the modules).
 *
 * [dataFactory] is the real storage in the app; tests give one over a temporary directory.
 */
internal class AppGraph(
    private val context: Context,
    private val gate: NotificationGate,
    /**
     * The synchronisation over the storage it is given, with what else follows the person from device to device: what the AI
     * wrote for their documents, and its key. Tests leave the real one, which does nothing until an account is linked.
     */
    private val syncFactory: (storage: () -> LectioData, works: () -> List<DocumentWork>, secrets: () -> SecretsPort?) -> LectioSync = { storage, works, secrets ->
        LectioSync.create(
            context,
            storage,
            BuildConfig.GOOGLE_CLIENT_ID,
            BuildConfig.GOOGLE_CLIENT_SECRET,
            returnUrl = SyncLinkingService.returnUrl(BuildConfig.APPLICATION_ID),
            works = works,
            secrets = secrets,
            // The game's log is the same object the Flux screen writes to: one per process, opened at its first query.
            // Whatever fails there, the library still synchronises.
            journals = { runCatching { listOf(LectioEngagement.create(context).journal) }.getOrDefault(emptyList()) },
        )
    },
    dataFactory: () -> LectioData = { LectioData.create(context) },
) : LectioGraph {
    private val dataLazy = lazy(dataFactory)
    private val data: LectioData get() = dataLazy.value

    private val coachLazy = lazy { LectioCoach() }
    private val parsersLazy = lazy { LectioParsers() }
    private val speechLazy = lazy { LectioSpeech.create(context, data.settings) }
    private val aiLazy = lazy { LectioAi.create(context, data.settings) }

    // One translator for the whole app: its sessions share what a document has cost. Its scope lives as long as the process, and a
    // failing session must not bring the others down.
    private val translatorLazy =
        lazy {
            LectioTranslator(
                documents = data.documents,
                ai = aiLazy.value,
                settings = data.settings,
                directoryFor = data::translationsDirectory,
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            )
        }

    // The search for a cover after an import runs on its own: it outlives the screen that asked for the import.
    private val importerImpl =
        CoversAfterImport(
            importer = LazyImportService { LectioImporter(context, parsersLazy.value, coachLazy.value, data.documents) },
            covers = { coversLazy.value },
            settings = { data.settings },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    private val questionsLazy = lazy { LectioQuestionService(data.documents, data.questionStore, aiLazy.value, data.reviews) }
    private val recallLazy = lazy { LectioRecallService(data.documents, data.recallStore, aiLazy.value) }
    private val audioLazy = lazy { GatedAudio(speechLazy.value.audio, gate) }

    // Building it reads nothing of the library: the storage is only opened when a synchronisation runs.
    private val syncLazy = lazy { syncFactory({ data }, { listOf(translatorLazy.value.work) }, { aiLazy.value }) }

    // Built when a cover is changed for the first time: it only holds the context and the library.
    private val coversLazy = lazy { LectioCovers(context, data.documents) }
    private val chapterPagesLazy = lazy { LectioChapterPages(context) }

    override val documents: DocumentRepository get() = data.documents
    override val importer: ImportService get() = importerImpl
    override val coach: Coach get() = coachLazy.value
    override val sessions: SessionRepository get() = data.sessions
    override val questions: QuestionService get() = questionsLazy.value
    override val recall: RecallService get() = recallLazy.value
    override val reviews: ReviewRepository get() = data.reviews
    override val audio: AudioController get() = audioLazy.value
    override val voices: VoiceRepository get() = speechLazy.value.voices
    override val dictation: Dictation get() = speechLazy.value.dictation
    override val ai: AiManager get() = aiLazy.value
    override val translator: Translator get() = translatorLazy.value
    override val keySentences: KeySentenceStore get() = data.keySentences
    override val socratic: SocraticStore get() = data.socratic
    override val socraticPictures: SocraticPictureStore get() = data.socraticPictures
    override val settings: SettingsRepository get() = data.settings
    override val pronunciation: PronunciationRepository get() = data.pronunciation
    override val progress: ProgressRepository get() = data.progress
    override val backup: BackupService get() = data.backup
    override val sync: SyncService get() = syncLazy.value
    override val covers: CoverService get() = coversLazy.value
    override val chapterPages: ChapterPages get() = chapterPagesLazy.value

    /** The synchronisation itself, for what the app starts on its own: a pass when it comes to the front, one when it has left. */
    val synchronisation: LectioSync get() = syncLazy.value

    /** True once the language model's holder exists (it is not built just to be told to free its memory). */
    val isAiCreated: Boolean get() = aiLazy.isInitialized()

    /** The system is short of memory: the model on the phone lets go of what it holds, if it was ever loaded. */
    fun trimMemory() {
        if (aiLazy.isInitialized()) aiLazy.value.trimMemory()
    }

    /** Writes the reading positions that are still waiting. Called when the app goes to the background. */
    suspend fun flush() {
        if (dataLazy.isInitialized()) dataLazy.value.flush()
    }
}

/**
 * The importer, built when the first import starts rather than when the library screen is drawn, and run off the main thread (the
 * importer itself already works on its own dispatchers: this only covers its construction).
 */
internal class LazyImportService(create: () -> ImportService) : ImportService {
    private val delegate by lazy(create)

    override fun importUri(uri: String, source: SourceKind): Flow<ImportProgress> =
        flow { emitAll(delegate.importUri(uri, source)) }.flowOn(Dispatchers.Default)

    override fun importUrl(url: String): Flow<ImportProgress> = flow { emitAll(delegate.importUrl(url)) }.flowOn(Dispatchers.Default)

    override fun importText(title: String?, text: String): Flow<ImportProgress> =
        flow { emitAll(delegate.importText(title, text)) }.flowOn(Dispatchers.Default)
}
