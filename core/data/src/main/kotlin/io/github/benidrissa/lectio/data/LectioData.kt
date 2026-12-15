package io.github.benidrissa.lectio.data

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import io.github.benidrissa.lectio.data.backup.BackupCrypto
import io.github.benidrissa.lectio.data.backup.BackupServiceImpl
import io.github.benidrissa.lectio.data.db.LectioDatabase
import io.github.benidrissa.lectio.data.db.LectioDatabase_Impl
import io.github.benidrissa.lectio.data.sync.LibrarySync
import io.github.benidrissa.lectio.model.BackupService
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.KeySentenceStore
import io.github.benidrissa.lectio.model.SocraticPictureStore
import io.github.benidrissa.lectio.model.SocraticStore
import io.github.benidrissa.lectio.model.PronunciationRepository
import io.github.benidrissa.lectio.model.ProgressRepository
import io.github.benidrissa.lectio.model.QuestionStore
import io.github.benidrissa.lectio.model.RecallStore
import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.model.SessionRepository
import io.github.benidrissa.lectio.model.SettingsRepository
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Everything the app keeps on the phone: a Room database (`lectio.db`) for the library, sessions, questions, recalls, review cards
 * and the pronunciation dictionary; a Preferences DataStore for the settings; and the documents' text and pictures in the app's
 * private files (`filesDir/documents/<id>/`). Nothing here uses the network.
 *
 * Build it once, off nothing heavy: [create] does no disk access, the database opens on the first query.
 */
class LectioData private constructor(
    val documents: DocumentRepository,
    val sessions: SessionRepository,
    val questionStore: QuestionStore,
    val recallStore: RecallStore,
    val reviews: ReviewRepository,
    val settings: SettingsRepository,
    val pronunciation: PronunciationRepository,
    val progress: ProgressRepository,
    val backup: BackupService,
    /** The sentences an AI chose for the skim mode, kept in each document's directory. */
    val keySentences: KeySentenceStore,
    /** The conversations with the Socratic tutor, kept in each document's directory. */
    val socratic: SocraticStore,
    /** The pictures the reader joined to their answers for the Socratic tutor, kept in each document's directory. */
    val socraticPictures: SocraticPictureStore,
    /** What this module keeps that an AI wrote and the person paid for, as the synchronisation carries it between their devices. */
    val works: List<DocumentWork>,
    /**
     * What the person did with each document (answers, review cards and their calendar, reviews, sessions, recalls), as the
     * synchronisation carries it between their devices. It is carried apart from [works]: it changes every day and is small.
     */
    val history: List<DocumentWork>,
    /** The library as the synchronisation reads and changes it. It never uses the network itself. */
    val sync: LibrarySync,
    internal val database: LectioDatabase,
    private val scope: CoroutineScope,
    private val tracker: ReadingStateTracker,
    private val instanceKey: String?,
    private val settingsFile: File,
    private val files: DocumentFiles,
    internal val documentsImpl: DocumentRepositoryImpl,
    internal val settingsImpl: SettingsRepositoryImpl,
) {
    /**
     * Writes the reading positions and seen blocks that are still waiting (they are written about a quarter of a second after the last
     * change). Call it when the app goes to the background; losing them in a crash would only cost the last moments of reading.
     */
    suspend fun flush() = tracker.flush()

    /**
     * The directory of a document's translations: `documents/<id>/translations`, inside the document's own directory, so that deleting
     * the document deletes them, and a backup carries them with it. It need not exist yet. An id that is not safe gives a directory
     * that is never a real document's.
     */
    fun translationsDirectory(documentId: String): File = files.translationsDirectory(documentId)

    private val closed = AtomicBoolean(false)

    /**
     * Writes what is pending and closes the database and the settings file. The app never needs it; tests do, before opening the same
     * files again. Calling it twice does nothing the second time.
     */
    suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        tracker.flush()
        scope.cancel()
        database.close()
        SettingsStores.release(settingsFile)
        instanceKey?.let { instances.remove(it, this) }
    }

    companion object {
        private val instances = ConcurrentHashMap<String, LectioData>()

        /**
         * The real storage. Calling it again for the same app returns the same object: two databases and two DataStores on the same
         * files would fight, so there is only ever one.
         */
        fun create(context: Context): LectioData {
            val app = context.applicationContext
            val key = app.filesDir.absolutePath
            return synchronized(instances) {
                instances[key] ?: assemble(
                    context = app,
                    database =
                        // The generated class is named here, not looked up by name when the app starts: a build whose generator
                        // produced nothing then fails to compile, instead of shipping an app that cannot open its database (0.4.29).
                        Room.databaseBuilder<LectioDatabase>(app, LectioDatabase.FILE_NAME) { LectioDatabase_Impl() }
                            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                            .addMigrations(*LectioDatabase.MIGRATIONS)
                            .build(),
                    root = app.filesDir,
                    audioRoot = File(app.cacheDir, "audio"),
                    clock = System::currentTimeMillis,
                    zone = TimeZone::getDefault,
                    backupIterations = BackupCrypto.DEFAULT_ITERATIONS,
                    instanceKey = key,
                    sweepOrphans = true,
                ).also { instances[key] = it }
            }
        }

        /**
         * An in-memory database, and every file under [directory]. Cached audio is looked for in `context.cacheDir/audio`, as in the
         * app. Directories that hold no document of this (always empty) database are left alone, unlike in the app.
         */
        fun createForTest(context: Context, directory: File): LectioData =
            createForTest(context, directory, System::currentTimeMillis, TimeZone::getDefault)

        internal fun createForTest(
            context: Context,
            directory: File,
            clock: Clock,
            zone: () -> TimeZone,
            backupIterations: Int = BackupCrypto.DEFAULT_ITERATIONS,
            sweepOrphans: Boolean = false,
        ): LectioData {
            val app = context.applicationContext
            return assemble(
                context = app,
                database = Room.inMemoryDatabaseBuilder<LectioDatabase>(app) { LectioDatabase_Impl() }.build(),
                root = directory,
                audioRoot = File(app.cacheDir, "audio"),
                clock = clock,
                zone = zone,
                backupIterations = backupIterations,
                instanceKey = null,
                sweepOrphans = sweepOrphans,
            )
        }

        private fun assemble(
            context: Context,
            database: LectioDatabase,
            root: File,
            audioRoot: File,
            clock: Clock,
            zone: () -> TimeZone,
            backupIterations: Int,
            instanceKey: String?,
            sweepOrphans: Boolean,
        ): LectioData {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineName("lectio-data"))
            val files = DocumentFiles(root, audioRoot)

            // Directories left by an add or a delete that the process did not survive. An add waits for this to be over, so that the
            // sweep can never meet the directory of an add that is in progress.
            val sweep =
                scope.launch {
                    if (!sweepOrphans) return@launch
                    try {
                        files.sweepOrphans(database.documents().ids().toSet())
                    } catch (_: Exception) {
                        // Nothing is lost by not sweeping: the next start will.
                    }
                }

            // Held by whatever adds a whole document from outside (a backup, a book received by the synchronisation).
            val adding = Mutex()
            val tracker = ReadingStateTracker(database, scope, clock)
            val documents = DocumentRepositoryImpl(database, files, tracker, context.resources, clock, sweep)
            val settingsFile = File(root, "datastore/lectio_settings.preferences_pb")
            val store = SettingsStores.acquire(settingsFile)
            val settings = SettingsRepositoryImpl(store)
            val keySentences = KeySentenceStoreImpl(files)
            val socratic = SocraticStoreImpl(files)
            // The pictures of the reader's answers live by what the conversations refer to.
            val socraticPictures =
                SocraticPictureStoreImpl(files, context, referenced = socratic::pictureReferences, now = clock)
            return LectioData(
                documents = documents,
                sessions = SessionRepositoryImpl(database, clock),
                questionStore = QuestionStoreImpl(database, clock),
                recallStore = RecallStoreImpl(database, clock),
                reviews = ReviewRepositoryImpl(database),
                settings = settings,
                pronunciation = PronunciationRepositoryImpl(database),
                progress = ProgressRepositoryImpl(database, clock, zone),
                backup = BackupServiceImpl(context, database, files, settings, tracker, clock, sweep, backupIterations, adding),
                keySentences = keySentences,
                socratic = socratic,
                socraticPictures = socraticPictures,
                works = listOf(keySentences.work, QuestionWork(database), socratic.work, socraticPictures.work),
                history = listOf(HistoryWork(database, clock)),
                sync = LibrarySync(database, files, tracker, documents, settings, sweep, adding),
                database = database,
                scope = scope,
                tracker = tracker,
                instanceKey = instanceKey,
                settingsFile = settingsFile,
                files = files,
                documentsImpl = documents,
                settingsImpl = settings,
            )
        }
    }
}
