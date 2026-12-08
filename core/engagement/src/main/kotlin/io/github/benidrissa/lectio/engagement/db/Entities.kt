package io.github.benidrissa.lectio.engagement.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * The three tables of the engagement database, as in the specification. A new column always gets a default value (in the schema and
 * in the constructor), so that a later migration never has to guess. Enums are stored as their names, a FactId as its string and a
 * boolean as 0 or 1. There is no foreign key to the library: a deleted document keeps its events.
 */

/** One judged attempt, append-only (only [contested] is ever updated). */
@Entity(
    tableName = "feed_events",
    indices = [Index(value = ["at"], name = "index_feed_events_at"), Index(value = ["factId"], name = "index_feed_events_factId")],
)
internal data class FeedEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(defaultValue = "0") val at: Long = 0,
    @ColumnInfo(defaultValue = "0") val day: Long = 0,
    @ColumnInfo(defaultValue = "''") val documentId: String = "",
    @ColumnInfo(defaultValue = "''") val factId: String = "",
    @ColumnInfo(defaultValue = "''") val itemKey: String = "",
    @ColumnInfo(defaultValue = "'CARD'") val kind: String = "CARD",
    @ColumnInfo(defaultValue = "0") val variant: Int = 0,
    @ColumnInfo(defaultValue = "'DUE'") val freshness: String = "DUE",
    @ColumnInfo(defaultValue = "'WRONG'") val verdict: String = "WRONG",
    @ColumnInfo(defaultValue = "'RULES'") val evidence: String = "RULES",
    @ColumnInfo(defaultValue = "'RULES'") val engine: String = "RULES",
    @ColumnInfo(defaultValue = "NULL") val confidence: String? = null,
    @ColumnInfo(defaultValue = "'TYPED'") val mode: String = "TYPED",
    @ColumnInfo(defaultValue = "0") val words: Int = 0,
    @ColumnInfo(defaultValue = "0") val hintUsed: Boolean = false,
    @ColumnInfo(defaultValue = "0") val contested: Boolean = false,
    @ColumnInfo(defaultValue = "0") val points: Int = 0,
    @ColumnInfo(defaultValue = "0") val anchorPoints: Int = 0,
    @ColumnInfo(defaultValue = "NULL") val gapDays: Float? = null,
    @ColumnInfo(defaultValue = "0") val runId: Long = 0,
    @ColumnInfo(defaultValue = "0") val durationMs: Long = 0,
    @ColumnInfo(defaultValue = "0") val seed: Long = 0,
    @ColumnInfo(defaultValue = "0") val coverage: Float = 0f,
    @ColumnInfo(defaultValue = "0") val gold: Boolean = false,
    @ColumnInfo(defaultValue = "0") val textHash: Long = 0,
)

/** How many ideas the feed could draw from on a local day; the first number of the day stays. */
@Entity(tableName = "feed_days")
internal data class FeedDayEntity(
    @PrimaryKey val day: Long,
    @ColumnInfo(defaultValue = "0") val supplyItems: Int = 0,
)

/** Small key-value pairs of the game: the preferences, the reset marker, the weekly goal seed. */
@Entity(tableName = "engagement_kv")
internal data class KvEntity(
    @PrimaryKey val key: String,
    @ColumnInfo(defaultValue = "''") val value: String = "",
)
