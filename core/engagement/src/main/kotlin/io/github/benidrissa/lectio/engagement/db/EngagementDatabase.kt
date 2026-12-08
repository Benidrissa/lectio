package io.github.benidrissa.lectio.engagement.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration

/**
 * The database of the game (`lectio_engagement.db`), separate from the library database. Version 1.
 *
 * Schemas are exported to `core/engagement/schemas/`. To change a table: bump [version][Database.version], add the [Migration] to
 * [MIGRATIONS] and commit the new schema file. The database is never rebuilt destructively: a reader's streak and history must
 * survive every update.
 */
@Database(
    entities = [FeedEventEntity::class, FeedDayEntity::class, KvEntity::class],
    version = 1,
    exportSchema = true,
)
internal abstract class EngagementDatabase : RoomDatabase() {
    abstract fun engagement(): EngagementDao

    companion object {
        const val FILE_NAME: String = "lectio_engagement.db"

        /** Every step from an older version to the next. Empty while the schema is at version 1. */
        val MIGRATIONS: Array<Migration> = emptyArray()
    }
}
