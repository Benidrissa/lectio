package io.github.benidrissa.lectio.engagement.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** The events of a stretch of time in three figures that change whenever one of them does. */
internal data class EventStamp(val count: Int, val times: Long?, val contested: Long?)

@Dao
internal interface EngagementDao {
    @Insert
    suspend fun insertEvent(event: FeedEventEntity): Long

    /**
     * The latest [limit] events, oldest first, by the moment of the answer and then by id. On one device that is the order of the
     * ids; it is not once answers given on another device have arrived, which get later ids and are no later for that.
     */
    @Query("SELECT * FROM (SELECT * FROM feed_events ORDER BY at DESC, id DESC LIMIT :limit) ORDER BY at ASC, id ASC")
    suspend fun latestEvents(limit: Int): List<FeedEventEntity>

    /** The months, as `2026-12` in universal time, that have events between two moments: see `FluxJournal`. */
    @Query("SELECT DISTINCT strftime('%Y-%m', at / 1000, 'unixepoch') FROM feed_events WHERE at >= :from AND at < :until")
    suspend fun months(from: Long, until: Long): List<String>

    @Query("SELECT * FROM feed_events WHERE at >= :from AND at < :until ORDER BY at, id")
    suspend fun eventsBetween(from: Long, until: Long): List<FeedEventEntity>

    @Query("SELECT COUNT(*) AS count, SUM(at) AS times, SUM(contested) AS contested FROM feed_events WHERE at >= :from AND at < :until")
    suspend fun stampBetween(from: Long, until: Long): EventStamp

    @Query("UPDATE feed_events SET contested = 1 WHERE id = :id")
    suspend fun markContested(id: Long)

    /** Keeps the number already recorded for the day. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDay(day: FeedDayEntity)

    /**
     * The larger of the points two devices gave to the correcting row of the same contest (see `FluxJournal`): the only other
     * thing that is ever changed in an event.
     */
    @Query("UPDATE feed_events SET points = :points WHERE id = :id")
    suspend fun setPoints(id: Long, points: Int)

    /** Takes the number another device recorded for the day, when it is the one both devices keep. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putDay(day: FeedDayEntity)

    @Query("SELECT * FROM feed_days")
    suspend fun days(): List<FeedDayEntity>

    @Query("SELECT value FROM engagement_kv WHERE `key` = :key")
    suspend fun kvGet(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun kvPut(entry: KvEntity)
}
