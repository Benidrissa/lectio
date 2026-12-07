package io.github.benidrissa.lectio.data

import androidx.datastore.preferences.core.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.ProgressSummary
import io.github.benidrissa.lectio.model.ReaderFont
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.RecallIdea
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.ThemeMode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.TimeZone

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ProgressRepositoryTest : DataTestBase() {
    private val paris = TimeZone.getTimeZone("Europe/Paris")
    private val storage: LectioData by lazy { open(folder.newFolder("paris"), zone = paris) }

    private fun utc(day: Int, hour: Int, minute: Int = 0): Long =
        ZonedDateTime.of(2026, 1, day, hour, minute, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

    private fun parisDay(day: Int): Long = LocalDate.of(2026, 1, day).toEpochDay()

    @Test
    fun withoutAnyDataEverythingIsZero() = runBlocking {
        assertEquals(ProgressSummary(), storage.progress.observe().first())
    }

    @Test
    fun figuresFollowAScriptedHistory() = runBlocking {
        clock.now = utc(1, 9)
        val first = storage.documents.add(newDocument("Premier"))
        val second = storage.documents.add(newDocument("Second"))
        storage.documents.setFinished(first.id, true)

        suspend fun session(at: Long, document: String, seconds: Int, rating: SessionRating? = null, quiz: Pair<Int, Int>? = null, recall: Pair<Int, Int>? = null): Long {
            clock.now = at
            val started = storage.sessions.start(document, DocType.TEXTBOOK, Goal.UNDERSTAND, 15, ReadingPlan(), null)
            storage.sessions.addActiveSeconds(started.id, seconds)
            rating?.let { storage.sessions.rate(started.id, it) }
            quiz?.let { storage.sessions.setQuiz(started.id, it.first, it.second) }
            recall?.let { storage.sessions.setRecall(started.id, it.first, it.second) }
            return started.id
        }

        val s0 = session(utc(8, 10), first.id, 60)
        val s1 = session(utc(10, 23, 30), first.id, 600, SessionRating.USEFUL, quiz = 3 to 4, recall = 2 to 3) // Paris: 11 January, 00:30
        val s2 = session(utc(14, 8), first.id, 330, SessionRating.NOT_USEFUL, quiz = 2 to 5)
        session(utc(15, 20), second.id, 0)
        session(utc(15, 22, 30), second.id, 0)

        // Recalls: counted through their session when the session has its own figures, otherwise on their own, never twice.
        fun recall(session: Long?, vararg found: Boolean) =
            RecallResult(
                documentId = first.id,
                sessionId = session,
                text = "texte",
                mode = AnswerMode.TYPED,
                ideas = found.map { RecallIdea("idée", Passage(1, 0, 5), it) },
                engine = AiEngineKind.RULES,
            )
        storage.recallStore.insert(recall(null, true, false)) // +1 found of 2
        storage.recallStore.insert(recall(s1, true, true, true)) // session 1 has its figures (2 of 3): not added
        storage.recallStore.insert(recall(s2, true)) // session 2 has none: +1 of 1

        // Reviews: three cards, two reviewed.
        storage.questionStore.insert((1..3).map { question(first.id, "Q$it ?", block = it) })
        clock.now = utc(1, 9)
        storage.reviews.createForDocument(first.id, utc(1, 9))
        val cards = storage.reviews.observeAll().first()
        storage.reviews.review(cards[0].id, ReviewGrade.GOOD, utc(9, 10)) // due again on the 16th
        storage.reviews.review(cards[1].id, ReviewGrade.FORGOT, utc(14, 11)) // due again on the 15th at 11:00

        clock.now = utc(15, 22, 45) // Paris: 23:45 on the 15th

        val summary = storage.progress.observe().first()
        assertEquals(2, summary.documentsTotal)
        assertEquals(1, summary.documentsFinished)
        assertEquals(5, summary.sessionsTotal)
        assertEquals(2, summary.sessionsRated)
        assertEquals(1, summary.sessionsUseful)
        assertEquals(5, summary.quizCorrect)
        assertEquals(9, summary.quizTotal)
        assertEquals(2 + 1 + 1, summary.recallFound)
        assertEquals(3 + 2 + 1, summary.recallTotal)
        assertEquals(2, summary.reviewsDone)
        assertEquals(1, summary.reviewsRemembered)
        assertEquals(3, summary.cardsTotal)
        assertEquals("the forgotten card and the one never reviewed are due; the one done on the 9th is not", 2, summary.cardsDue)
        assertEquals((60 + 600 + 330 + 30) / 60, summary.minutesActive)

        // Local calendar days of the phone: the session at 23:30 UTC on the 10th happened on the 11th in Paris.
        assertEquals(listOf(8, 9, 11, 14, 15).map(::parisDay), summary.activeDays)
        assertEquals("the last seven days, today included: the 9th to the 15th", 4, summary.activeDaysThisWeek)
        assertTrue(s0 > 0)
    }

    @Test
    fun theFiguresFollowTheDataAsItChanges() = runBlocking {
        val doc = storage.documents.add(newDocument())
        clock.now = utc(5, 12)
        assertEquals(1, storage.progress.observe().first().documentsTotal)

        val session = storage.sessions.start(doc.id, DocType.REPORT, Goal.TRIAGE, 5, ReadingPlan(), null)
        val withSession = withTimeout(10_000) { storage.progress.observe().first { it.sessionsTotal == 1 } }
        assertEquals(1, withSession.activeDaysThisWeek)

        storage.sessions.rate(session.id, SessionRating.USEFUL)
        withTimeout(10_000) { storage.progress.observe().first { it.sessionsUseful == 1 } }

        storage.documents.delete(doc.id)
        val after = withTimeout(10_000) { storage.progress.observe().first { it.documentsTotal == 0 } }
        assertEquals("sessions go with their document", 0, after.sessionsTotal)
        assertEquals(emptyList<Long>(), after.activeDays)
    }

    @Test
    fun cardsDueFollowTheClockEvenWhenNothingElseChanges() = runBlocking {
        val doc = storage.documents.add(newDocument())
        storage.questionStore.insert(listOf(question(doc.id)))
        clock.now = utc(5, 12)
        storage.reviews.createForDocument(doc.id, clock.now)
        assertEquals(0, storage.progress.observe().first().cardsDue)

        clock.now = utc(7, 12)
        // A new subscription evaluates "now" again.
        assertEquals(1, storage.progress.observe().first().cardsDue)
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SettingsRepositoryTest : DataTestBase() {
    @Test
    fun withoutAnythingStoredTheSettingsAreTheDefaults() = runBlocking {
        assertEquals(AppSettings(), data.settings.current())
        assertEquals(AppSettings(), data.settings.settings.first())
    }

    @Test
    fun anUpdateIsStoredSeenByTheFlowAndKeptAcrossARestart() = runBlocking {
        data.settings.update { it.copy(theme = ThemeMode.SEPIA, reminderHour = 7, selectedVoices = mapOf("fr" to "voice-1"), reader = it.reader.copy(fontScale = 1.4f, font = ReaderFont.SANS)) }

        val now = data.settings.settings.first { it.theme == ThemeMode.SEPIA }
        assertEquals(7, now.reminderHour)
        assertEquals(mapOf("fr" to "voice-1"), now.selectedVoices)
        assertEquals(1.4f, now.reader.fontScale, 0f)
        assertEquals(ReaderFont.SANS, now.reader.font)

        data.close()
        val reopened = open(root)
        assertEquals(now, reopened.settings.current())
    }

    @Test
    fun twoStoragesOnTheSameFilesShareTheSettingsInsteadOfCrashing() = runBlocking {
        data.settings.update { it.copy(reminderHour = 9) }
        val second = open(root)
        assertEquals(9, second.settings.current().reminderHour)
        second.settings.update { it.copy(reminderHour = 10) }
        assertEquals(10, data.settings.current().reminderHour)

        // The first one closing does not take the file away from the second.
        data.close()
        second.settings.update { it.copy(reminderHour = 11) }
        assertEquals(11, second.settings.current().reminderHour)
    }

    @Test
    fun concurrentUpdatesDoNotLoseOneAnother() = runBlocking {
        coroutineScope { (1..100).map { async { data.settings.update { it.copy(wordsPerMinute = it.wordsPerMinute + 1) } } }.awaitAll() }
        assertEquals(DEFAULT_WPM + 100, data.settings.current().wordsPerMinute)
    }

    @Test
    fun damagedTextFallsBackToDefaultsAndTheNextUpdateRepairsIt() = runBlocking {
        for (garbage in listOf("{ not json", "", "[]", "null", "{\"theme\": \"DARK\"", "\u0000\u0001")) {
            data.settingsImpl.store.edit { it[SettingsRepositoryImpl.KEY] = garbage }
            assertEquals("for «$garbage»", AppSettings(), data.settings.current())
        }
        data.settings.update { it.copy(onboardingDone = true) }
        assertTrue(data.settings.current().onboardingDone)
    }

    @Test
    fun unknownValuesAndOutOfRangeNumbersAreMadeSafe() = runBlocking {
        val json =
            """{"theme":"NEON","wordsPerMinute":99999,"reminderHour":-5,"audioSpeed":9.5,"lastGoal":"TRIAGE","futureField":{"a":1},
              |"reader":{"fontScale":9.0,"lineSpacing":0.1,"font":"COMIC","paged":true}}""".trimMargin()
        data.settingsImpl.store.edit { it[SettingsRepositoryImpl.KEY] = json }

        val settings = data.settings.current()
        assertEquals("unknown enum value: the default", ThemeMode.SYSTEM, settings.theme)
        assertEquals(ReaderFont.SERIF, settings.reader.font)
        assertEquals(2000, settings.wordsPerMinute)
        assertEquals(0, settings.reminderHour)
        assertEquals(2f, settings.audioSpeed, 0f)
        assertEquals(2f, settings.reader.fontScale, 0f)
        assertEquals(1.2f, settings.reader.lineSpacing, 0f)
        assertEquals("what is readable is kept", Goal.TRIAGE, settings.lastGoal)
        assertTrue(settings.reader.paged)

        data.settings.update { it.copy(audioSpeed = 0.1f, wordsPerMinute = 1) }
        assertEquals(0.8f, data.settings.current().audioSpeed, 0f)
        assertEquals(60, data.settings.current().wordsPerMinute)
    }

    @Test
    fun aDamagedPreferencesFileDoesNotStopTheApp() = runBlocking {
        data.settings.update { it.copy(onboardingDone = true) }
        data.close()
        File(root, "datastore/lectio_settings.preferences_pb").writeBytes(ByteArray(64) { (it * 37 + 11).toByte() })

        val reopened = open(root)
        assertEquals(AppSettings(), reopened.settings.current())
        reopened.settings.update { it.copy(theme = ThemeMode.DARK) }
        assertEquals(ThemeMode.DARK, reopened.settings.current().theme)
    }

    private companion object {
        val DEFAULT_WPM = AppSettings().wordsPerMinute
    }
}
