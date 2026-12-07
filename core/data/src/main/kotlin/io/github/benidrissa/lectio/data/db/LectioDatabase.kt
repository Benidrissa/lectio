package io.github.benidrissa.lectio.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration

/**
 * The local SQLite database (`lectio.db`). Version 1.
 *
 * Schemas are exported to `core/data/schemas/`. To change a table: bump [version][Database.version], add the [Migration] to
 * [MIGRATIONS] and commit the new schema file. The database is never rebuilt destructively: a person's reading history and review
 * cards must survive every update.
 */
@Database(
    entities = [
        DocumentEntity::class,
        SeenEntity::class,
        SessionEntity::class,
        QuestionEntity::class,
        RecallEntity::class,
        ReviewCardEntity::class,
        ReviewLogEntity::class,
        PronunciationEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
internal abstract class LectioDatabase : RoomDatabase() {
    abstract fun documents(): DocumentDao

    abstract fun sessions(): SessionDao

    abstract fun questions(): QuestionDao

    abstract fun recalls(): RecallDao

    abstract fun reviews(): ReviewDao

    abstract fun pronunciations(): PronunciationDao

    abstract fun progress(): ProgressDao

    companion object {
        const val FILE_NAME: String = "lectio.db"

        /** Every step from an older version to the next. Empty while the schema is at version 1. */
        val MIGRATIONS: Array<Migration> = emptyArray()
    }
}
