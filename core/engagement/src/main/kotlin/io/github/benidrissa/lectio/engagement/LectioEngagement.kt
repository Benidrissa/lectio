package io.github.benidrissa.lectio.engagement

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import io.github.benidrissa.lectio.engagement.db.EngagementDatabase
import io.github.benidrissa.lectio.engagement.db.EngagementDatabase_Impl
import io.github.benidrissa.lectio.model.FeedEventStore
import io.github.benidrissa.lectio.model.LibraryWork
import java.util.concurrent.ConcurrentHashMap

/** The game's database and its event store. Obtain it with [create]. */
class LectioEngagement private constructor(
    internal val database: EngagementDatabase,
    private val instanceKey: String?,
) {
    private val events = RoomFeedEventStore(database.engagement())

    val store: FeedEventStore = events

    /** The log and the small state of the game, as the synchronisation carries them between the person's devices. */
    val journal: LibraryWork = FluxJournal(database, events)

    /** Closes the database and forgets this instance, so that the next [create] opens the file again. */
    fun close() {
        synchronized(instances) {
            if (instanceKey != null && instances[instanceKey] === this) instances.remove(instanceKey)
        }
        database.close()
    }

    companion object {
        const val FILE_NAME: String = EngagementDatabase.FILE_NAME

        private val instances = ConcurrentHashMap<String, LectioEngagement>()

        /** The engagement database of the app: one instance per process. Room opens the file at the first query. */
        fun create(context: Context): LectioEngagement {
            val app = context.applicationContext
            val key = app.filesDir.absolutePath
            return synchronized(instances) {
                instances[key] ?: LectioEngagement(
                    database =
                        // The generated class is named, so that a build without it fails to compile (see LectioData.create).
                        Room.databaseBuilder<EngagementDatabase>(app, FILE_NAME) { EngagementDatabase_Impl() }
                            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                            .openHelperFactory(KeepFileOnCorruptionFactory())
                            .addMigrations(*EngagementDatabase.MIGRATIONS)
                            .build(),
                    instanceKey = key,
                ).also { instances[key] = it }
            }
        }

        /** In memory, for tests. */
        fun createForTest(context: Context): LectioEngagement =
            LectioEngagement(Room.inMemoryDatabaseBuilder<EngagementDatabase>(context.applicationContext) { EngagementDatabase_Impl() }.build(), null)
    }
}

/**
 * Room's answer to a corrupt file is to delete it. The history and the streak of the reader must never vanish silently, so this
 * factory keeps the file: opening fails, Flux is unavailable and the library carries on. The file stays for a person to inspect.
 */
internal class KeepFileOnCorruptionFactory(
    private val delegate: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory(),
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val room = configuration.callback
        val keeping =
            object : SupportSQLiteOpenHelper.Callback(room.version) {
                override fun onConfigure(db: SupportSQLiteDatabase) = room.onConfigure(db)

                override fun onCreate(db: SupportSQLiteDatabase) = room.onCreate(db)

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = room.onUpgrade(db, oldVersion, newVersion)

                override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = room.onDowngrade(db, oldVersion, newVersion)

                override fun onOpen(db: SupportSQLiteDatabase) = room.onOpen(db)

                /** Deliberately nothing: the default deletes the file. The open then throws. */
                override fun onCorruption(db: SupportSQLiteDatabase) = Unit
            }
        return delegate.create(
            SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                .name(configuration.name)
                .callback(keeping)
                .noBackupDirectory(configuration.useNoBackupDirectory)
                .allowDataLossOnRecovery(false)
                .build(),
        )
    }
}
