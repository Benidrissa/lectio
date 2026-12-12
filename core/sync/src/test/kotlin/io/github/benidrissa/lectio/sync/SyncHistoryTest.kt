package io.github.benidrissa.lectio.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.SyncProgress
import io.github.benidrissa.lectio.model.SyncStep
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/**
 * What the person did with a document (their answers, their review cards, their sessions) follows them from device to device
 * through the folder, in a small file of its own beside the book.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class SyncHistoryTest : SyncTestBase() {
    private fun entries(bytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                out[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return out
    }

    private fun asked(documentId: String, text: String, block: Int, origin: AiEngineKind = AiEngineKind.RULES) =
        Question(documentId = documentId, section = 0, kind = QuestionKind.FACTUAL, origin = origin, text = text, answer = "Une réponse.", passage = Passage(block, 0, 12), quote = "Paragraphe n")

    /** Two devices that both have the same book, and agree with the folder about it. */
    private suspend fun twoDevicesWithOneBook(smart: Boolean = false): Triple<Device, Device, String> {
        val phone = if (smart) smartDevice("phone", history = true) else device("phone", history = true)
        val book = phone.add("Un manuel", blocks = 8)
        phone.sync()
        val tablet = if (smart) smartDevice("tablet", history = true) else device("tablet", history = true)
        tablet.sync()
        remote.writes.clear()
        return Triple(phone, tablet, book.id)
    }

    /** The person reads a little on [this] device: two questions, their cards, and a review of the first, a day "later". */
    private suspend fun Device.study(id: String): Long {
        val at = System.currentTimeMillis() - 3 * DAY_MS
        data.questionStore.insert(listOf(asked(id, "Que dit le paragraphe 2 ?", 2), asked(id, "Que dit le paragraphe 5 ?", 5)))
        data.reviews.createForDocument(id, at)
        val reviewedAt = at + DAY_MS
        data.reviews.review(data.reviews.observeAll().first().first { it.question == "Que dit le paragraphe 2 ?" }.id, ReviewGrade.GOOD, reviewedAt)
        return reviewedAt
    }

    @Test
    fun aReviewOnThePhoneReachesTheTabletThroughTheFolder() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        val reviewedAt = phone.study(id)
        val steps = ArrayList<SyncStep>()

        val sent = phone.engine.run(wifiOnly = false) { progress: SyncProgress -> steps += progress.step }
        val received = tablet.sync()

        assertEquals(1, sent.historySent)
        assertEquals(0, sent.historyReceived)
        assertEquals(1, received.historyReceived)
        assertEquals(0, received.historySent)
        assertTrue(SyncStep.HISTORY in steps)
        // One small file of its own, with a name the person can read in their Drive.
        val file = remote.historyOf(id)!!
        assertEquals("Un manuel (${id.take(8)}).historique.zip", file.name)
        assertEquals(listOf("work.json", "history/history.json"), entries(remote.bytes(file)).keys.toList())
        assertEquals(listOf("upload history $id"), remote.writes)
        // The tablet has the cards where the phone left them.
        val cards = tablet.data.reviews.observeAll().first()
        assertEquals(setOf("Que dit le paragraphe 2 ?", "Que dit le paragraphe 5 ?"), cards.map { it.question }.toSet())
        val reviewed = cards.single { it.question == "Que dit le paragraphe 2 ?" }
        assertEquals(1, reviewed.step)
        assertEquals(reviewedAt, reviewed.lastReviewedAt)
        assertEquals(1, tablet.data.progress.observe().first().reviewsDone)

        // The tablet reviews the other card; the phone learns it, and the file is replaced, not doubled.
        val later = reviewedAt + DAY_MS
        tablet.data.reviews.review(cards.single { it.question == "Que dit le paragraphe 5 ?" }.id, ReviewGrade.EASY, later)
        remote.writes.clear()
        assertEquals(1, tablet.sync().historySent)
        assertEquals(1, phone.sync().historyReceived)
        assertEquals(listOf("replace history $id"), remote.writes)
        assertEquals(later, phone.data.reviews.observeAll().first().single { it.question == "Que dit le paragraphe 5 ?" }.lastReviewedAt)
        assertEquals(2, phone.data.progress.observe().first().reviewsDone)

        // Then nothing moves any more: nothing is written, and nothing is even read again.
        remote.writes.clear()
        val read = remote.reads
        val quiet = listOf(phone.sync(), tablet.sync(), phone.sync())
        assertEquals(emptyList<String>(), remote.writes)
        assertEquals(read, remote.reads)
        assertEquals(0, quiet.sumOf { it.historySent + it.historyReceived })
    }

    @Test
    fun aDocumentNobodyStudiedHasNoFileOfItsOwn() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        // A question nobody answered and a session still open are not history.
        phone.data.questionStore.insert(listOf(asked(id, "Que dit le paragraphe 2 ?", 2)))
        phone.data.sessions.start(id, DocType.TEXTBOOK, Goal.UNDERSTAND, 15, ReadingPlan(), null)

        val reports = listOf(phone.sync(), tablet.sync())

        assertNull(remote.historyOf(id))
        assertEquals(0, reports.sumOf { it.historySent + it.historyReceived })
        assertEquals(emptyList<String>(), remote.writes)
    }

    @Test
    fun aReviewDoesNotSendAgainWhatAnAiWrote() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook(smart = true)
        // Something an AI wrote, already in the folder; and a question it wrote, which the person then answers.
        phone.notes!!.add(id, "paragraphe 3 traduit")
        val written = phone.data.questionStore.insert(listOf(asked(id, "Que dit le paragraphe 4 ?", 4, AiEngineKind.CLOUD))).single()
        phone.sync()
        tablet.sync()
        val paid = remote.workOf(id)!!
        assertNull(remote.historyOf(id))

        phone.study(id)
        phone.data.questionStore.update(written.copy(guess = "je crois que…", guessMode = AnswerMode.TYPED, guessedAt = System.currentTimeMillis() - DAY_MS, revealed = true))
        remote.writes.clear()
        val sent = phone.sync()
        val received = tablet.sync()

        // Only the history moved: the archive of what was paid for is the same file, untouched.
        assertEquals(listOf("upload history $id"), remote.writes)
        assertEquals(0, sent.aiSent + received.aiSent + received.aiReceived)
        assertEquals(paid.md5, remote.workOf(id)!!.md5)
        assertEquals(1, received.historyReceived)
        // The question the AI wrote was already on the tablet, unanswered: the answer joins it, and it is not there twice.
        val there = tablet.data.questionStore.list(id)
        assertEquals(1, there.count { it.text == "Que dit le paragraphe 4 ?" })
        assertEquals("je crois que…", there.single { it.text == "Que dit le paragraphe 4 ?" }.guess)
        assertEquals(setOf("paragraphe 3 traduit"), tablet.notes!!.of(id))

        // Each of the two files is remembered apart: once both devices agree, neither file is read again.
        phone.sync()
        tablet.sync()
        remote.writes.clear()
        val read = remote.reads
        phone.sync()
        tablet.sync()
        assertEquals(emptyList<String>(), remote.writes)
        assertEquals(read, remote.reads)
    }

    @Test
    fun aDeviceOfAnEarlierVersionLeavesTheHistoryAlone() = runBlocking {
        val phone = device("phone", history = true)
        val book = phone.add("Un manuel", blocks = 8)
        phone.sync()
        phone.study(book.id)
        phone.sync()
        val file = remote.historyOf(book.id)!!

        // A device still on the version before: it receives the book, and knows nothing of the file beside it.
        val older = device("older")
        older.sync()
        older.data.documents.setPosition(book.id, 5)
        older.sync()

        assertEquals(file.md5, remote.historyOf(book.id)!!.md5)
        assertEquals(0, older.data.reviews.observeAll().first().size)
        phone.sync()
        assertEquals(2, phone.data.reviews.observeAll().first().size)
        assertEquals(5, phone.data.documents.get(book.id)!!.lastBlock)

        // It deletes the book: the book goes to the bin. The real version before does not know this kind of file and leaves
        // it behind; the engine of this test does know it, so the file is put back as that version leaves it…
        val left = remote.bytes(remote.historyOf(book.id)!!)
        older.data.documents.delete(book.id)
        older.sync()
        assertNull(remote.bookOf(book.id))
        remote.historyOf(book.id)?.let { remote.trash(it) }
        remote.put(file.name, RemoteKind.HISTORY, book.id, left)
        assertNotNull(remote.historyOf(book.id))
        // …until a device that knows it passes, and tidies it away with the book it belonged to.
        phone.sync()
        assertEquals(0, phone.library().size)
        assertNull(remote.historyOf(book.id))
    }

    @Test
    fun theHistoryOfADeletedBookGoesToTheBinWithIt() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.study(id)
        phone.sync()
        tablet.sync()
        assertNotNull(remote.historyOf(id))

        tablet.data.documents.delete(id)
        tablet.sync()

        assertNull(remote.historyOf(id))
        assertTrue(remote.trashed.any { it.kind == RemoteKind.HISTORY && it.document == id })
        phone.sync()
        assertEquals(0, phone.library().size)
        assertEquals(0, phone.data.reviews.observeAll().first().size)
    }

    @Test
    fun whatEachDeviceDidBeforeTheyMetEndsOnBoth() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        // Both studied the same book before either synchronised: the phone reviewed a card, the tablet finished a session.
        val reviewedAt = phone.study(id)
        val session = tablet.data.sessions.start(id, DocType.TEXTBOOK, Goal.RETAIN, 15, ReadingPlan(recall = true), null)
        tablet.data.sessions.addActiveSeconds(session.id, 120)
        tablet.data.sessions.finish(session.id)

        phone.sync()
        val met = tablet.sync()
        val back = phone.sync()

        // The tablet took the phone's cards and added its session to the file; the phone then took the session.
        assertEquals(1, met.historyReceived)
        assertEquals(1, met.historySent)
        assertEquals(1, back.historyReceived)
        assertEquals(0, back.historySent)
        for (device in listOf(phone, tablet)) {
            assertEquals(2, device.data.reviews.observeAll().first().size)
            assertEquals(reviewedAt, device.data.reviews.observeAll().first().single { it.question == "Que dit le paragraphe 2 ?" }.lastReviewedAt)
            assertEquals(120, device.data.sessions.history().single().activeSeconds)
        }
        remote.writes.clear()
        tablet.sync()
        phone.sync()
        assertEquals(emptyList<String>(), remote.writes)
    }

    @Test
    fun aFileThatIsNotOneIsReplacedByWhatThisDeviceHas() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.study(id)
        phone.sync()
        tablet.sync()
        val file = remote.historyOf(id)!!
        remote.overwrite(file, "ceci n'est pas une archive".toByteArray())

        val report = phone.sync()

        assertEquals(1, report.historySent)
        assertNotEquals("ceci n'est pas une archive", remote.text(remote.historyOf(id)!!))
        assertTrue(entries(remote.bytes(remote.historyOf(id)!!)).getValue("history/history.json").contains("Que dit le paragraphe 2 ?"))
        assertEquals(2, phone.data.reviews.observeAll().first().size)
    }

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
