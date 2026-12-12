package io.github.benidrissa.lectio.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * What the app keeps for the person as a whole and not for one document (the game's log) follows them through the folder, part
 * by part: a month that is over is never sent again.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class SyncJournalTest : SyncTestBase() {
    private fun journalFiles(): List<RemoteFile> = remote.all().filter { it.kind == RemoteKind.JOURNAL }

    private fun fileOf(key: String): RemoteFile? = journalFiles().firstOrNull { it.document == key }

    @Test
    fun aLogTravelsPartByPartAndOnlyThePartThatChangedIsSentAgain() = runBlocking {
        val onPhone = FakeJournal()
        val onTablet = FakeJournal()
        val phone = device("phone", journals = listOf(onPhone))
        val tablet = device("tablet", journals = listOf(onTablet))
        onPhone.add("2026-11", "réponse a")
        onPhone.add("2026-12", "réponse b")
        // The tablet has its own answers of December, and nothing for November.
        onTablet.add("2026-12", "réponse c")

        val sent = phone.sync()
        val met = tablet.sync()
        val back = phone.sync()

        assertEquals(2, sent.gameSent)
        assertEquals(2, met.gameReceived)
        assertEquals(1, met.gameSent)
        assertEquals(1, back.gameReceived)
        assertEquals(0, sent.failed + met.failed + back.failed)
        // One file per part, marked with the log and the part, under a name the person can read.
        assertEquals(setOf("carnet.2026-11", "carnet.2026-12"), journalFiles().map { it.document }.toSet())
        assertEquals("Carnet 2026-11.journal.zip", fileOf("carnet.2026-11")!!.name)
        for (journal in listOf(onPhone, onTablet)) {
            assertEquals(setOf("réponse a"), journal.of("2026-11"))
            assertEquals(setOf("réponse b", "réponse c"), journal.of("2026-12"))
        }

        // One more answer in December: November is not touched, and not even read.
        val november = fileOf("carnet.2026-11")!!.md5
        onTablet.add("2026-12", "réponse d")
        remote.writes.clear()
        tablet.sync()
        phone.sync()
        assertEquals(listOf("replace journal carnet.2026-12"), remote.writes)
        assertEquals(november, fileOf("carnet.2026-11")!!.md5)
        assertEquals(setOf("réponse b", "réponse c", "réponse d"), onPhone.of("2026-12"))

        // Then nothing moves any more.
        remote.writes.clear()
        val read = remote.reads
        val quiet = listOf(phone.sync(), tablet.sync())
        assertEquals(emptyList<String>(), remote.writes)
        assertEquals(read, remote.reads)
        assertEquals(0, quiet.sumOf { it.gameSent + it.gameReceived })
    }

    @Test
    fun aLogThatCannotBeReadDoesNotStopTheBooks() = runBlocking {
        val onPhone = FakeJournal()
        val onTablet = FakeJournal()
        val phone = device("phone", journals = listOf(onPhone))
        val tablet = device("tablet", journals = listOf(onTablet))
        onPhone.add("2026-12", "réponse a")
        phone.add("Un manuel")
        phone.sync()

        // The tablet's own log is damaged: the book still arrives, and the screen does not speak of a book that failed.
        onTablet.broken = true
        val report = tablet.sync()

        assertEquals(1, report.received)
        assertEquals(0, report.failed)
        assertEquals(0, report.gameReceived)
        assertEquals(1, tablet.library().size)
        // Nothing of the folder was written over meanwhile, and the log is taken once it can be read again.
        assertTrue(fileOf("carnet.2026-12") != null)
        onTablet.broken = false
        assertEquals(1, tablet.sync().gameReceived)
        assertEquals(setOf("réponse a"), onTablet.of("2026-12"))
    }

    @Test
    fun aDeviceOfAnEarlierVersionAndAStrangeFileLeaveTheLogAlone() = runBlocking {
        val onPhone = FakeJournal()
        val phone = device("phone", journals = listOf(onPhone))
        onPhone.add("2026-12", "réponse a")
        phone.sync()
        val file = fileOf("carnet.2026-12")!!
        // Files marked as parts of a log in a way no part is ever named: they are not the app's.
        val strange = remote.put("ailleurs.zip", RemoteKind.JOURNAL, "carnet.../../ailleurs", "pas une archive".toByteArray())
        val unnamed = remote.put("sans-nom.zip", RemoteKind.JOURNAL, null, "pas une archive".toByteArray())

        // A device that keeps no log (the version before): it sees these files and touches none of them.
        val older = device("older")
        older.add("Un autre livre")
        older.sync()
        val report = phone.sync()

        assertEquals(0, report.failed)
        assertEquals(1, report.received)
        assertEquals(file.md5, fileOf("carnet.2026-12")!!.md5)
        assertNotNull(remote.all().firstOrNull { it.id == strange.id })
        assertNotNull(remote.all().firstOrNull { it.id == unnamed.id })
        assertEquals(setOf("réponse a"), onPhone.of("2026-12"))
    }

    @Test
    fun aSecondArchiveOfTheSamePartGoesAndNothingOfItIsLost() = runBlocking {
        val onPhone = FakeJournal()
        val onTablet = FakeJournal()
        val phone = device("phone", journals = listOf(onPhone))
        val tablet = device("tablet", journals = listOf(onTablet))
        onPhone.add("2026-12", "réponse a")
        phone.sync()
        // Another device sent its first archive of the same part at the same moment: the folder holds two.
        val first = fileOf("carnet.2026-12")!!
        val second = remote.put(first.name, RemoteKind.JOURNAL, "carnet.2026-12", remote.bytes(first), createdTime = "2026-12-12T09:00:00.000Z")

        onTablet.add("2026-12", "réponse b")
        tablet.sync()
        phone.sync()

        // Every device uses the older one; the other is put in the bin.
        assertEquals(1, journalFiles().size)
        assertTrue(remote.trashed.any { it.id == first.id || it.id == second.id })
        for (journal in listOf(onPhone, onTablet)) assertEquals(setOf("réponse a", "réponse b"), journal.of("2026-12"))
    }
}
