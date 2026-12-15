package io.github.benidrissa.lectio.model

import kotlinx.coroutines.flow.Flow
import java.io.File
import kotlinx.serialization.Serializable

/** The library. Implemented in `:core:data`: metadata in SQLite, content and pictures in the app's private files. */
interface DocumentRepository {
    /** Most recently opened or added first. */
    fun observeAll(): Flow<List<DocumentInfo>>

    fun observe(id: String): Flow<DocumentInfo?>

    suspend fun get(id: String): DocumentInfo?

    /** The text of the document. Throws [NoSuchElementException] when the document is gone. */
    suspend fun content(id: String): DocumentContent

    /** Absolute path of a picture named by [Block.image]. */
    fun imagePath(id: String, relative: String): String

    /** Stores a new document and returns it. */
    suspend fun add(document: NewDocument): DocumentInfo

    /** Saves the reading position and marks the document as opened now. */
    suspend fun setPosition(id: String, block: Int)

    /** Records blocks that have been on screen, for the coverage bar. */
    suspend fun markSeen(id: String, blocks: Collection<Int>)

    suspend fun seenBlocks(id: String): Set<Int>

    /** The person corrects the detected type. Null goes back to the detected one. */
    suspend fun setDocType(id: String, type: DocType?)

    /** The person says which language the document is written in; the reader asks only when the import could not tell. */
    suspend fun setLanguage(id: String, language: String)

    suspend fun setFinished(id: String, finished: Boolean)

    suspend fun rename(id: String, title: String)

    /**
     * Makes [picture] the cover of the document, in place of the one the import made, which is kept aside. The file is copied: the
     * caller keeps its own. False when the document is gone or the picture could not be stored.
     */
    suspend fun setCover(id: String, picture: File): Boolean = false

    /** Puts back the cover the import made (none when it made none) and forgets the one that was chosen. */
    suspend fun resetCover(id: String) = Unit

    /** Deletes the document with its questions, recalls, cards, sessions and cached audio. */
    suspend fun delete(id: String)
}

/** Cuts the pages of a chapter out of a document's original PDF. Implemented in `:core:importer`, where the PDF library lives. */
interface ChapterPages {
    /**
     * A PDF that holds pages [first] to [last] (from 1, inclusive) of the PDF at [originalPath], in a temporary file that the
     * caller deletes. Null when it cannot be made: no such file, a locked or damaged PDF, pages the file does not have.
     */
    suspend fun cut(originalPath: String, first: Int, last: Int): File?
}

/** For an app built without the PDF library, and for the tests: no page can be cut. */
object NoChapterPages : ChapterPages {
    override suspend fun cut(originalPath: String, first: Int, last: Int): File? = null
}

@Serializable
enum class ThemeMode { SYSTEM, LIGHT, DARK, SEPIA }

@Serializable
enum class ReaderFont { SERIF, SANS }

/** When the reader shows two pages side by side. It only does so in the "Pages" layout. */
@Serializable
enum class TwoPages {
    /** On wide screens: a tablet held in landscape, a large unfolded screen. */
    AUTO,

    /** Also in landscape on narrower screens, such as a large phone. */
    LANDSCAPE,

    /** Always one page. */
    NEVER,
}

@Serializable
data class ReaderSettings(
    /**
     * Text size multiplier, [MIN_FONT_SCALE] to [MAX_FONT_SCALE] (80 % to 400 %): the reader's zoom. The text is laid out again at
     * the new size, so it never has to be scrolled sideways. 1.0 is the reader's normal size, before the phone's own font size.
     */
    val fontScale: Float = 1f,
    /** Line height as a multiple of the text size, 1.2 to 2.0. */
    val lineSpacing: Float = 1.5f,
    val font: ReaderFont = ReaderFont.SERIF,
    val justify: Boolean = false,
    /** True: pages turned with a touch on the sides. False: free scrolling. */
    val paged: Boolean = false,
    val keepScreenOn: Boolean = true,
    val twoPages: TwoPages = TwoPages.AUTO,
) {
    companion object {
        const val MIN_FONT_SCALE: Float = 0.8f

        /** 400 %: what the accessibility guidelines ask a reflowing text to reach (WCAG 2.2, 1.4.10). */
        const val MAX_FONT_SCALE: Float = 4f
    }
}

/** How the library shows its documents: covers side by side, or one line per document with its details. */
@Serializable
enum class LibraryLayout { GRID, LIST }

@Serializable
data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val reader: ReaderSettings = ReaderSettings(),
    /** Used for time estimates only. */
    val wordsPerMinute: Int = DEFAULT_WORDS_PER_MINUTE,
    val remindersEnabled: Boolean = true,
    /** Hour of the day (0..23) of the review reminder. */
    val reminderHour: Int = 18,
    val audioSpeed: Float = 1f,
    /** Models and voices download on Wi-Fi only unless the person says otherwise. */
    val wifiOnlyDownloads: Boolean = true,
    val lastGoal: Goal = Goal.UNDERSTAND,
    val lastMinutes: Int = 15,
    val onboardingDone: Boolean = false,
    /** Chosen voice id for each language code. */
    val selectedVoices: Map<String, String> = emptyMap(),
    /** Ids of the voices the person listened to and accepted. */
    val validatedVoices: Set<String> = emptySet(),
    val translation: TranslationSettings = TranslationSettings(),
    /** The sentences an AI puts forward in skim mode: asked for automatically or not, and by which model. */
    val keySentences: KeySentenceSettings = KeySentenceSettings(),
    /** Names of the one-time hints and notes already shown (for example [HINT_READER_ZOOM]), so that each appears once. */
    val hintsSeen: Set<String> = emptySet(),
    /** Chosen on each device: a phone and a tablet do not have the same room. */
    val libraryLayout: LibraryLayout = LibraryLayout.GRID,
    /**
     * True: after an import, the ISBN printed in the book is sent to the catalogue of covers (Open Library) and its cover is taken.
     * Off until the person turns it on, on each device: it is something that leaves the phone by itself.
     */
    val coverLookup: Boolean = false,
    /** True: in the Socratic tutor, each answer of the tutor is read aloud as it comes. */
    val socraticReadAloud: Boolean = false,
) {
    companion object {
        /** "You can pinch the text to change its size." */
        const val HINT_READER_ZOOM: String = "reader.zoom"

        /**
         * The person has said yes, once, to the passages they read being sent to the cloud to be translated. It is asked on each
         * phone: a restored backup does not carry it.
         */
        const val HINT_TRANSLATION_NOTE: String = "translation.note"

        /**
         * The person has turned the translation on at least once on this phone. Until then the reader's gestures are exactly what
         * they were before translation existed: no long press on the text.
         */
        const val HINT_TRANSLATION_USED: String = "translation.used"

        /**
         * The person has read, once, what a search for a cover sends to the catalogue (an ISBN, or a title and an author), and
         * went on. It is said on each phone: a restored backup does not carry it.
         */
        const val HINT_COVER_SEARCH: String = "covers.search"
    }
}

/** Preferences. Implemented in `:core:data`. */
interface SettingsRepository {
    val settings: Flow<AppSettings>

    suspend fun current(): AppSettings

    suspend fun update(transform: (AppSettings) -> AppSettings)
}

/** The pronunciation dictionary for technical terms and names. Implemented in `:core:data`. */
interface PronunciationRepository {
    fun observe(): Flow<List<PronunciationEntry>>

    suspend fun all(): List<PronunciationEntry>

    /** Adds the entry, or replaces the one with the same id. */
    suspend fun save(entry: PronunciationEntry)

    suspend fun delete(id: Long)
}

/** Figures of the progress screen. Words per minute are deliberately absent. */
data class ProgressSummary(
    val documentsTotal: Int = 0,
    val documentsFinished: Int = 0,
    val sessionsTotal: Int = 0,
    val sessionsRated: Int = 0,
    val sessionsUseful: Int = 0,
    val quizCorrect: Int = 0,
    val quizTotal: Int = 0,
    val recallFound: Int = 0,
    val recallTotal: Int = 0,
    val reviewsDone: Int = 0,
    val reviewsRemembered: Int = 0,
    val cardsTotal: Int = 0,
    val cardsDue: Int = 0,
    val minutesActive: Int = 0,
    /** Days with at least one session or review, as days since 1970-01-01 in the phone's time zone, oldest first. */
    val activeDays: List<Long> = emptyList(),
    /** Active days in the last seven, today included. */
    val activeDaysThisWeek: Int = 0,
)

/** Implemented in `:core:data`. */
interface ProgressRepository {
    fun observe(): Flow<ProgressSummary>
}

data class BackupReport(val documents: Int, val cards: Int)

/**
 * Encrypted export and import of everything, to move to another phone without any server (a stand-in for the sync planned later).
 * The file is encrypted with a password chosen by the person. Implemented in `:core:data`.
 */
interface BackupService {
    /** Writes the backup to a `content://` URI chosen with the system picker. */
    suspend fun export(targetUri: String, password: CharArray): Result<BackupReport>

    /** Reads a backup and merges it into the library. Fails with a clear error on a wrong password. */
    suspend fun import(sourceUri: String, password: CharArray): Result<BackupReport>
}

/**
 * Everything the screens need, wired once by the app. Screens get it from `LocalGraph` in `:core:ui`.
 * Tests and previews use `FakeGraph` from `:core:testing`.
 */
interface LectioGraph {
    val documents: DocumentRepository
    val importer: ImportService
    val coach: Coach
    val sessions: SessionRepository
    val questions: QuestionService
    val recall: RecallService
    val reviews: ReviewRepository
    val audio: AudioController
    val voices: VoiceRepository
    val dictation: Dictation
    val ai: AiManager
    val settings: SettingsRepository
    val pronunciation: PronunciationRepository
    val progress: ProgressRepository
    val backup: BackupService

    /** Translation between French and English. Until the app wires `:core:translate`, nobody can translate. */
    val translator: Translator get() = UnavailableTranslator

    /** Where the sentences an AI chose for the skim mode are kept, document by document. */
    val keySentences: KeySentenceStore

    /** Where the conversations with the Socratic tutor are kept, document by document. */
    val socratic: SocraticStore

    /** Where the pictures the reader joins to an answer for the Socratic tutor are kept. Until the app wires `:core:data`'s, none can be. */
    val socraticPictures: SocraticPictureStore get() = NoSocraticPictures

    /** The pages of a chapter, cut out of the original PDF for the Socratic tutor. Until the app wires `:core:importer`'s, none can be cut. */
    val chapterPages: ChapterPages get() = NoChapterPages

    /** The synchronisation of the library through the person's Google Drive. Until the app wires `:core:sync`, nothing synchronises. */
    val sync: SyncService get() = NoSync

    /** Changing the cover of a document. Until the app wires `:core:importer`'s, no cover can be changed. */
    val covers: CoverService get() = NoCovers
}
