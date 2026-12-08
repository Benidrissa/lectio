package io.github.benidrissa.lectio.app

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.feed.FeedModule
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.data.LectioData
import io.github.benidrissa.lectio.engagement.LectioEngagement
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.testing.FeedSamples
import io.github.benidrissa.lectio.testing.typedAttempt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The library of the owner cannot be harmed by Flux: writing the game's events, supply and values changes no row of `lectio.db`, and
 * answering a card changes nothing there but the review card and the review log.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LibraryUntouchedTest {
    private lateinit var context: Context
    private lateinit var data: LectioData

    private val text =
        """
        La lecture active

        Lire pour comprendre demande autre chose que de passer les yeux sur les lignes. Les études sur la mémoire montrent que se poser des questions avant de lire aide à retenir.

        Se rappeler

        Après la lecture, fermer le texte et écrire ce dont on se souvient oblige le cerveau à rechercher l'information. Les révisions espacées prolongent l'effet dans le temps.
        """.trimIndent()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        data = LectioData.create(context)
    }

    @After
    fun tearDown() {
        runCatching { LectioEngagement.create(context).close() }
        runCatching { runBlocking { data.close() } }
    }

    /** A document and one review card, written through the public repositories. */
    private fun fillLibrary() =
        runBlocking {
            val graph = AppGraph(context, NotificationGate(context)) { data }
            val last = withTimeout(60_000) { graph.importer.importText("Notes sur la lecture", text).first { it is ImportProgress.Done || it is ImportProgress.Failed } }
            assertTrue("Import: $last", last is ImportProgress.Done)
            val document = (last as ImportProgress.Done).document
            data.questionStore.insert(
                listOf(
                    Question(
                        documentId = document.id,
                        section = 0,
                        kind = QuestionKind.FACTUAL,
                        origin = AiEngineKind.RULES,
                        text = "Que faut-il fermer après la lecture pour se rappeler ce que l'on a retenu ?",
                        answer = "Le texte",
                        passage = Passage(block = 3, start = 0, end = 20),
                        quote = "fermer le texte",
                    ),
                ),
            )
            assertEquals(1, data.reviews.createForDocument(document.id, System.currentTimeMillis()))
            data.flush()
        }

    /** Every table of lectio.db with every row (not SQLite's own counter of autoincrement ids, which moves with each insert), read from the file with a second, read-only connection. */
    private fun dump(): Map<String, List<String>> {
        val file = context.getDatabasePath("lectio.db")
        val database = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val tables = mutableListOf<String>()
            database.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name <> 'android_metadata' AND name <> 'sqlite_sequence'", null).use {
                while (it.moveToNext()) tables += it.getString(0)
            }
            return tables.sorted().associateWith { table ->
                database.rawQuery("SELECT * FROM \"$table\"", null).use { cursor ->
                    val rows = mutableListOf<String>()
                    while (cursor.moveToNext()) rows += (0 until cursor.columnCount).joinToString("|") { cursor.cell(it) }
                    rows.sorted()
                }
            }
        } finally {
            database.close()
        }
    }

    private fun Cursor.cell(index: Int): String =
        when (getType(index)) {
            Cursor.FIELD_TYPE_NULL -> "null"
            Cursor.FIELD_TYPE_BLOB -> getBlob(index).contentToString()
            else -> getString(index)
        }

    private fun changedTables(before: Map<String, List<String>>, after: Map<String, List<String>>): Set<String> =
        (before.keys + after.keys).filter { before[it] != after[it] }.toSet()

    @Test
    fun `file separation, the game's own writes land in its own file and change nothing in the library file`() {
        fillLibrary()
        val before = dump()
        assertTrue(before.getValue("review_cards").isNotEmpty())

        val engagement = LectioEngagement.create(context)
        runBlocking {
            val item = FeedSamples.item(0)
            val outcome = FeedSamples.outcome(item, typedAttempt("une réponse"), runId = 1, now = System.currentTimeMillis(), board = FeedSamples.board())
            engagement.store.append(outcome.event)
            engagement.store.recordSupply(day = 20_000, items = 5)
            engagement.store.kvPut("probe", "value")
            assertEquals(1, engagement.store.all().size)
        }
        engagement.close()

        assertEquals(before, dump())
        assertTrue(context.getDatabasePath(LectioEngagement.FILE_NAME).exists())
        assertTrue(context.getDatabasePath(LectioEngagement.FILE_NAME).path != context.getDatabasePath("lectio.db").path)
    }

    @Test
    fun `answering a card changes only the review card and the review log`() {
        fillLibrary()
        val service = FeedModule.create(context).service
        assertTrue(service != null)
        val before = dump()
        val outcome =
            runBlocking {
                val run = service!!.nextRun()
                val item = run.items.firstOrNull { it.fact.cardId != null }
                assertTrue("The run offered no item made of the card", item != null)
                service.submit(item!!, typedAttempt(item.expected), run.id).also { data.flush() }
            }
        assertTrue("The answer must be judged, not rejected: ${outcome.judgement.verdict}", outcome.judgement.verdict != Verdict.REJECTED)
        val after = dump()
        assertEquals(before.getValue("review_log").size + 1, after.getValue("review_log").size)
        assertEquals(setOf("review_cards", "review_log"), changedTables(before, after))
    }
}
