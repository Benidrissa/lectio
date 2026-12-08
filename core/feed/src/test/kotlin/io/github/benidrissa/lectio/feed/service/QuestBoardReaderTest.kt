package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.Quest
import io.github.benidrissa.lectio.feed.QuestKind
import io.github.benidrissa.lectio.feed.QuestPlan
import io.github.benidrissa.lectio.model.SurprisePolicy
import io.github.benidrissa.lectio.testing.FakeFeedSources
import io.github.benidrissa.lectio.testing.FakeReviews
import io.github.benidrissa.lectio.testing.FeedSamples
import io.github.benidrissa.lectio.testing.InMemoryFeedEventStore
import io.github.benidrissa.lectio.testing.typedAttempt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/**
 * The quests of the day read from an in-memory log, beside the real service that writes it. The samples hold six facts of two
 * documents: one old card due after eight days (an old idea to find again), one overdue, four never asked.
 */
class QuestBoardReaderTest {
    private val now = FeedSamples.NOW
    private val day = DayClock.dayOf(now, ZoneOffset.UTC)
    private val store = InMemoryFeedEventStore()
    private val sources = FakeFeedSources()
    private val service =
        FeedServiceImpl(store, sources, FakeReviews(), zone = { ZoneOffset.UTC }, surprises = SurprisePolicy { _, _ -> null }, dispatcher = Dispatchers.Unconfined, clock = { now })
    private val reader = QuestBoardReader(store, sources, zone = { ZoneOffset.UTC }, dispatcher = Dispatchers.Unconfined)

    /** The quest of effort that opens this day (they take turns from one day to the next). */
    private val effortOfTheDay = if (Math.floorMod(day, 2L) == 0L) QuestKind.EFFORT else QuestKind.RIGHT
    private val effortTarget = if (effortOfTheDay == QuestKind.EFFORT) 5 else 3

    @Test
    fun theFirstReadingOfADayChoosesItsQuestsFromWhatTheFeedCanAsk() = runTest {
        val board = reader.board(now)

        assertEquals(day, board.day)
        assertEquals(listOf(Quest(effortOfTheDay, effortTarget, 0), Quest(QuestKind.LONG_MEMORY, 1, 0), Quest(QuestKind.LUCID, 3, 0)), board.quests)
        assertEquals(0, board.completed)
    }

    @Test
    fun theQuestsOfADayDoNotChangeWhenTheSupplyDoes() = runTest {
        val first = reader.board(now)
        // The old idea leaves the library: the quest that was set stays, and a new reader on the same store reads the same.
        sources.snapshots = FeedSamples.snapshots().drop(2)

        assertEquals(first, reader.board(now + 60_000))
        assertEquals(first, QuestBoardReader(store, sources, zone = { ZoneOffset.UTC }, dispatcher = Dispatchers.Unconfined).board(now + 120_000))
    }

    @Test
    fun anAnswerWrittenByTheServiceMovesTheQuests() = runTest {
        reader.board(now)
        // Fact 0 is the card last reviewed eight days ago: found again, it is the old idea of the day.
        service.submit(FeedSamples.item(0), typedAttempt("Pendant le sommeil profond"), runId = 1, now = now)

        val board = reader.board(now + 1_000)
        assertEquals(Quest(QuestKind.LONG_MEMORY, 1, 1), board.quests[1])
        assertEquals(1, board.quests[0].done)
        assertEquals(Quest(QuestKind.LUCID, 3, 1), board.quests[2])
        assertEquals(1, board.completed)
    }

    @Test
    fun aDayWithTooLittleHasNoQuestAndWritesNothingUntilItHasEnough() = runTest {
        sources.snapshots = FeedSamples.snapshots().drop(4)

        assertEquals(emptyList<Quest>(), reader.board(now).quests)
        assertNull(store.kvGet(QuestBoardReader.QUESTS))

        // New ideas arrive in the day (« Créer des défis »): the quests are set then.
        sources.snapshots = FeedSamples.snapshots().drop(2)
        val later = reader.board(now + 60_000)
        assertEquals(3, later.quests.size)
        assertTrue(later.quests.none { it.kind == QuestKind.LONG_MEMORY })
    }

    @Test
    fun aNewDayChoosesAgain() = runTest {
        val first = reader.board(now)
        val tomorrow = reader.board(now + FeedSamples.DAY)

        assertEquals(day + 1, tomorrow.day)
        assertTrue(first.quests.first().kind != tomorrow.quests.first().kind)
        assertEquals(0, tomorrow.completed)
    }

    @Test
    fun aFactFlaggedAsUselessIsNotCountedInTheSupply() = runTest {
        sources.snapshots = FeedSamples.snapshots().drop(3)
        service.flagUseless(FeedSamples.item(3))

        assertEquals(emptyList<Quest>(), reader.board(now).quests)
    }

    @Test
    fun theReaderReadsThePreferencesTheServiceWrites() = runTest {
        reader.board(now)
        service.submit(FeedSamples.item(0), typedAttempt("Pendant le sommeil profond"), runId = 1, now = now)
        assertEquals(1, reader.board(now + 1_000).quests[0].done)

        // « Réinitialiser le jeu »: the answers before the reset no longer count, for the quests as for the rest.
        service.updatePrefs { it.copy(resetAt = now + 2_000) }
        assertEquals(0, reader.board(now + 3_000).quests[0].done)
    }

    @Test
    fun aDamagedOrForeignRecordIsChosenAgain() = runTest {
        val expected = reader.board(now).quests
        for (damaged in listOf("", "not json", "[]", "{\"day\":$day}", "{\"day\":$day,\"quests\":[{\"kind\":\"UNKNOWN\",\"target\":2}]}", "{\"day\":$day,\"quests\":[{\"kind\":\"LUCID\",\"target\":0}]}")) {
            store.kvPut(QuestBoardReader.QUESTS, damaged)
            assertEquals(damaged, expected, reader.board(now).quests)
        }
    }

    @Test
    fun theRecordGoesThroughItsTextUnchanged() {
        val plans = listOf(QuestPlan(QuestKind.RIGHT, 3), QuestPlan(QuestKind.REVENGE, 1), QuestPlan(QuestKind.LUCID, 3))
        val text = QuestBoardReader.encode(day, plans)

        assertEquals(plans, QuestBoardReader.decode(text, day))
        assertEquals(emptyList<QuestPlan>(), QuestBoardReader.decode(text, day + 1))
        assertEquals(emptyList<QuestPlan>(), QuestBoardReader.decode(null, day))
        // The same quest twice is no day's choice.
        assertEquals(emptyList<QuestPlan>(), QuestBoardReader.decode(QuestBoardReader.encode(day, plans + plans.first()), day))
    }
}
