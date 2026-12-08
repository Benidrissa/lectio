package io.github.benidrissa.lectio.engagement.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
internal interface EngagementDao {
    @Insert
    suspend fun insertEvent(event: FeedEventEntity): Long

    /** The latest [limit] events, oldest first. */
    @Query("SELECT * FROM (SELECT * FROM feed_events ORDER BY id DESC LIMIT :limit) ORDER BY id ASC")
    suspend fun latestEvents(limit: Int): List<FeedEventEntity>

    @Query("UPDATE feed_events SET contested = 1 WHERE id = :id")
    suspend fun markContested(id: Long)

    /** Keeps the number already recorded for the day. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDay(day: FeedDayEntity)

    @Query("SELECT * FROM feed_days")
    suspend fun days(): List<FeedDayEntity>

    @Query("SELECT value FROM engagement_kv WHERE `key` = :key")
    suspend fun kvGet(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun kvPut(entry: KvEntity)
}
