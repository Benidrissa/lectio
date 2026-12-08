package io.github.benidrissa.lectio.engagement

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.feed.Thresholds
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.Confidence
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.testing.FeedSamples
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class EngagementStoreTest {
    private lateinit var engagement: LectioEngagement

    @Before
    fun setUp() {
        engagement = LectioEngagement.createForTest(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() {
        engagement.close()
    }

    private fun event(n: Int = 1): FeedEvent =
        FeedEvent(
            at = FeedSamples.NOW + n, day = 20_000L + n, documentId = FeedSamples.DOCUMENT_ID, factId = FactId("fact-$n"),
            itemKey = "item-$n", kind = ItemKind.CLOZE, variant = 2, freshness = Freshness.OVERDUE, verdict = Verdict.RIGHT,
            evidence = EvidenceClass.AI, engine = AiEngineKind.entries.last(), confidence = Confidence.UNSURE,
            mode = AnswerMode.DICTATED, words = 7, hintUsed = true, contested = true, points = 5, anchorPoints = 3,
            gapDays = 4.5f, runId = 9, durationMs = 1234, seed = 77, coverage = 0.75f, gold = true, textHash = -42,
        )

    @Test
    fun everyFieldSurvivesARoundTrip() = runTest {
        val written = event(1)
        val id = engagement.store.append(written)
        assertEquals(listOf(written.copy(id = id)), engagement.store.all())
    }

    @Test
    fun nullableFieldsSurviveARoundTrip() = runTest {
        val written = event(2).copy(confidence = null, gapDays = null, hintUsed = false, contested = false, gold = false)
        val id = engagement.store.append(written)
        assertEquals(listOf(written.copy(id = id)), engagement.store.all())
    }

    @Test
    fun eventsComeBackInIdOrder() = runTest {
        val ids = (1..5).map { engagement.store.append(event(it)) }
        assertEquals(ids, engagement.store.all().map { it.id })
        assertEquals(ids.sorted(), ids)
    }

    @Test
    fun allIsCappedToTheLatestEvents() = runTest {
        val total = Thresholds.REPLAY_MAX_EVENTS + 5
        engagement.database.openHelper.writableDatabase.apply {
            beginTransaction()
            try {
                repeat(total) { execSQL("INSERT INTO feed_events (at) VALUES (?)", arrayOf<Any>(it.toLong())) }
                setTransactionSuccessful()
            } finally {
                endTransaction()
            }
        }
        val all = engagement.store.all()
        assertEquals(Thresholds.REPLAY_MAX_EVENTS, all.size)
        assertEquals(total.toLong(), all.last().id)
        assertEquals(6L, all.first().id)
        assertEquals(all.map { it.id }.sorted(), all.map { it.id })
    }

    @Test
    fun theFirstSupplyOfADayStays() = runTest {
        engagement.store.recordSupply(10, 12)
        engagement.store.recordSupply(10, 40)
        engagement.store.recordSupply(11, 3)
        assertEquals(mapOf(10L to 12, 11L to 3), engagement.store.supply())
    }

    @Test
    fun kvPutsGetsAndOverwrites() = runTest {
        assertNull(engagement.store.kvGet("prefs"))
        engagement.store.kvPut("prefs", "{\"a\":1}")
        assertEquals("{\"a\":1}", engagement.store.kvGet("prefs"))
        engagement.store.kvPut("prefs", "{}")
        assertEquals("{}", engagement.store.kvGet("prefs"))
        assertNull(engagement.store.kvGet("other"))
    }

    @Test
    fun contestingSetsTheFlagOnlyOnThatEvent() = runTest {
        val first = engagement.store.append(event(1).copy(contested = false))
        val second = engagement.store.append(event(2).copy(contested = false))
        engagement.store.markContested(first)
        assertEquals(listOf(true, false), engagement.store.all().map { it.contested })
        assertEquals(listOf(first, second), engagement.store.all().map { it.id })
    }

    @Test
    fun changesGrowAfterEachWrite() = runTest {
        val seen = ArrayList<Long>()
        seen.add(engagement.store.changes().first())
        val id = engagement.store.append(event(1))
        seen.add(engagement.store.changes().first())
        engagement.store.markContested(id)
        seen.add(engagement.store.changes().first())
        engagement.store.recordSupply(1, 2)
        seen.add(engagement.store.changes().first())
        engagement.store.kvPut("k", "v")
        seen.add(engagement.store.changes().first())
        assertEquals(seen.sorted().distinct(), seen)
        assertEquals(5, seen.size)
    }

    @Test
    fun aRowWithAnUnknownNameIsSkipped() = runTest {
        val kept = engagement.store.append(event(1))
        engagement.database.openHelper.writableDatabase.execSQL("INSERT INTO feed_events (kind) VALUES ('FROM_THE_FUTURE')")
        engagement.database.openHelper.writableDatabase.execSQL("INSERT INTO feed_events (confidence) VALUES ('MAYBE')")
        val last = engagement.store.append(event(2))
        assertEquals(listOf(kept, last), engagement.store.all().map { it.id })
    }

    @Test
    fun everyColumnHasADefaultExceptTheKeys() {
        val db = engagement.database.openHelper.writableDatabase
        val keys = setOf("feed_events" to "id", "feed_days" to "day", "engagement_kv" to "key")
        for (table in listOf("feed_events", "feed_days", "engagement_kv")) {
            db.query("PRAGMA table_info($table)").use { c ->
                var columns = 0
                while (c.moveToNext()) {
                    columns++
                    val name = c.getString(c.getColumnIndexOrThrow("name"))
                    val default = c.getString(c.getColumnIndexOrThrow("dflt_value"))
                    if (table to name in keys) assertNull("$table.$name", default) else assertTrue("$table.$name has no default", default != null)
                }
                assertTrue(columns > 0)
            }
        }
    }

    @Test
    fun anEmptyRowGetsTheDocumentedDefaults() = runTest {
        engagement.database.openHelper.writableDatabase.execSQL("INSERT INTO feed_events (at) VALUES (5)")
        val e = engagement.store.all().single()
        assertEquals(ItemKind.CARD, e.kind)
        assertEquals(Freshness.DUE, e.freshness)
        assertEquals(Verdict.WRONG, e.verdict)
        assertEquals(AnswerMode.TYPED, e.mode)
        assertNull(e.confidence)
        assertFalse(e.contested)
    }
}
