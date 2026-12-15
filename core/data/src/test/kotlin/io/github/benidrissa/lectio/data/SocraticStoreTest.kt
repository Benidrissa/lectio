package io.github.benidrissa.lectio.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.data.backup.BackupLayout
import io.github.benidrissa.lectio.model.DocumentSocratic
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.SocraticChapter
import io.github.benidrissa.lectio.model.SocraticPages
import io.github.benidrissa.lectio.model.SocraticSpeaker
import io.github.benidrissa.lectio.model.SocraticTurn
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** The conversations with the Socratic tutor: kept beside their document, gone with it, carried between devices, never believed blindly. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SocraticStoreTest : DataTestBase() {
    private fun app(text: String) = SocraticTurn(SocraticSpeaker.APP, text)

    private fun reader(text: String, app: String = "") = SocraticTurn(SocraticSpeaker.READER, text, app)

    private fun tutor(text: String) = SocraticTurn(SocraticSpeaker.TUTOR, text)

    private val started = SocraticChapter(turns = listOf(app("début"), tutor("Que vaut une part ?\n[idée 1/3]")), text = 42, updatedAt = 1_000)
    private val further = started.copy(turns = started.turns + reader("Un quart", "[Application : idée en cours 1/3.]") + tutor("Oui.\n[idée 2/3]"), updatedAt = 2_000)
    private val closed = further.copy(turns = further.turns + app("terminer") + tutor("Acquis.\n[chapitre terminé]"), done = true, updatedAt = 3_000)

    private fun LectioData.socraticWork(): DocumentWork = works.single { it.name == "socratic" }

    @Test
    fun whatIsKeptIsReadBackFromTheDocumentsOwnDirectory() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        assertEquals(DocumentSocratic(), data.socratic.read(info.id))
        val file = File(documentDirectory(info.id), "socratic.json")
        assertFalse("nothing is created before something is written", file.exists())

        val kept = DocumentSocratic(chapters = mapOf("0-4" to started.copy(spentUsd = 0.08, requests = 1)))
        assertEquals(kept, data.socratic.update(info.id) { kept })
        assertTrue(file.isFile)
        assertEquals(kept, data.socratic.read(info.id))
        assertFalse(File(file.parentFile, "socratic.json.tmp").exists())

        // An update sees what is kept: the next answer adds to the conversation, it does not replace the other chapters.
        val next = data.socratic.update(info.id) { it.copy(chapters = it.chapters + ("5-9" to further.copy(spentUsd = 0.01, requests = 1))) }
        assertEquals(setOf("0-4", "5-9"), next.chapters.keys)
        // What the document has cost is the sum of its chapters.
        assertEquals(2, data.socratic.read(info.id).requests)
        assertEquals(0.09, data.socratic.read(info.id).spentUsd, 1e-9)
        // The app's line under a message of the reader comes back with it: the conversation can be sent again as it was.
        assertEquals("Un quart\n\n[Application : idée en cours 1/3.]", data.socratic.read(info.id).chapters.getValue("5-9").turns[2].sent)
    }

    @Test
    fun deletingTheDocumentDeletesThemAndALateAnswerDoesNotBringItBack() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        val kept = DocumentSocratic(chapters = mapOf("0-4" to started))
        data.socratic.update(info.id) { kept }
        data.documents.delete(info.id)
        assertFalse(documentDirectory(info.id).exists())

        data.socratic.update(info.id) { kept }
        assertFalse(documentDirectory(info.id).exists())
        assertEquals(DocumentSocratic(), data.socratic.read(info.id))
        // An id that would lead out of the documents directory writes nothing anywhere.
        data.socratic.update("../../x") { kept }
        assertFalse(File(root, "x").exists())
    }

    @Test
    fun aFileThatMakesNoSenseIsNotBelieved() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        val file = File(documentDirectory(info.id), "socratic.json")
        file.writeText("pas du JSON")
        assertEquals(DocumentSocratic(), data.socratic.read(info.id))

        file.writeText(
            """{"chapters":{""" +
                // Kept: a conversation as the app writes them.
                """"0-4":{"turns":[{"speaker":"APP","text":"début"},{"speaker":"TUTOR","text":"Bonjour"}],"text":7,"updatedAt":5,"spentUsd":-3.0,"requests":-4},""" +
                // Dropped: a key that names no blocks, the tutor speaking first, the tutor twice in a row, a closed chapter that
                // does not end on the tutor's words, the app's line under a message that is not the reader's.
                """"../x":{"turns":[]},""" +
                """"5-6":{"turns":[{"speaker":"TUTOR","text":"Moi d'abord"}]},""" +
                """"7-8":{"turns":[{"speaker":"APP","text":"début"},{"speaker":"TUTOR","text":"a"},{"speaker":"TUTOR","text":"b"}]},""" +
                """"9-10":{"turns":[{"speaker":"APP","text":"début"}],"done":true},""" +
                """"11-12":{"turns":[{"speaker":"APP","text":"début","app":"faux"}]}""" +
                """},"unknown":true}""",
        )
        val read = data.socratic.read(info.id)
        assertEquals(setOf("0-4"), read.chapters.keys)
        assertEquals(2, read.chapters.getValue("0-4").turns.size)
        // An amount that is not an amount is none.
        assertEquals(0.0, read.spentUsd, 0.0)
        assertEquals(0, read.requests)
    }

    @Test
    fun theFileIsOneOfThoseABackupAndTheLibraryCarry() {
        assertTrue(BackupLayout.isDocumentFile("socratic.json"))
        assertFalse(BackupLayout.isDocumentFile("socratic.json/x"))
        assertFalse(BackupLayout.isDocumentFile("images/../socratic.json"))
    }

    @Test
    fun aChapterWorkedOnOneDeviceIsTakenByTheOtherAndBothEndWithTheSame() {
        val phone = DocumentSocratic(chapters = mapOf("0-4" to closed.copy(spentUsd = 0.30, requests = 6)))
        val tablet = DocumentSocratic(chapters = mapOf("5-9" to started.copy(spentUsd = 0.08, requests = 1)))

        val onPhone = mergedSocratic(phone, tablet)
        val onTablet = mergedSocratic(tablet, phone)
        assertEquals(onPhone, onTablet)
        assertEquals(setOf("0-4", "5-9"), onPhone.chapters.keys)
        // Two devices, two chapters: what each spent adds up.
        assertEquals(0.38, onPhone.spentUsd, 1e-9)
        assertEquals(7, onPhone.requests)
        assertTrue(phone.isAheadOf(tablet))
        assertTrue(tablet.isAheadOf(phone))
        // Once made one, neither has anything more to say: nothing is sent again.
        assertFalse(onPhone.isAheadOf(onTablet))
        assertEquals(onPhone, mergedSocratic(onPhone, onTablet))
    }

    @Test
    fun ofTwoConversationsOnOneChapterTheOneThatChangedLastIsKeptOnBoth() {
        val phone = DocumentSocratic(chapters = mapOf("0-4" to started))
        val tablet = DocumentSocratic(chapters = mapOf("0-4" to further))
        assertEquals(further, mergedSocratic(phone, tablet).chapters["0-4"])
        assertEquals(further, mergedSocratic(tablet, phone).chapters["0-4"])
        // The conversation carried on already counts what came before it: one chapter's cost is the larger figure, not the sum.
        val paid = mergedSocratic(DocumentSocratic(mapOf("0-4" to started.copy(spentUsd = 0.10, requests = 1))), DocumentSocratic(mapOf("0-4" to further.copy(spentUsd = 0.12, requests = 2))))
        assertEquals(0.12, paid.spentUsd, 1e-9)
        assertEquals(2, paid.requests)

        // A chapter started again on one device is the newer one, even with nothing said yet: the old talk does not come back.
        val again = SocraticChapter(turns = emptyList(), updatedAt = 9_000)
        assertEquals(again, mergedSocratic(DocumentSocratic(chapters = mapOf("0-4" to closed)), DocumentSocratic(chapters = mapOf("0-4" to again))).chapters["0-4"])
        assertEquals(again, mergedSocratic(DocumentSocratic(chapters = mapOf("0-4" to again)), DocumentSocratic(chapters = mapOf("0-4" to closed))).chapters["0-4"])

        // Changed at the very same instant: the longer one, on both; and two of the same length, the same one on both.
        val a = started.copy(updatedAt = 2_000)
        assertEquals(further, mergedSocratic(DocumentSocratic(chapters = mapOf("0-4" to a)), tablet).chapters["0-4"])
        val b = a.copy(turns = listOf(app("début"), tutor("Autre question ?\n[idée 1/3]")))
        assertEquals(
            mergedSocratic(DocumentSocratic(chapters = mapOf("0-4" to a)), DocumentSocratic(chapters = mapOf("0-4" to b))),
            mergedSocratic(DocumentSocratic(chapters = mapOf("0-4" to b)), DocumentSocratic(chapters = mapOf("0-4" to a))),
        )
    }

    @Test
    fun theSynchronisationCarriesTheConversationsFromOneDeviceToTheOther() = runBlocking {
        val here = data.documents.add(newDocument("Texte"))
        val work = data.socraticWork()
        assertEquals("", work.stamp(here.id))

        val exported = File(root, "carried").apply { mkdirs() }
        work.export(here.id, exported)
        assertEquals("nothing is written when nothing is kept", 0, exported.listFiles().orEmpty().size)

        data.socratic.update(here.id) { DocumentSocratic(chapters = mapOf("0-4" to further.copy(spentUsd = 0.09, requests = 2))) }
        val stamp = work.stamp(here.id)
        assertTrue(stamp.isNotEmpty())
        work.export(here.id, exported)
        assertTrue(File(exported, "socratic.json").isFile)

        // The other device's folder holds a later conversation on the same chapter, and a chapter this one has not opened.
        File(exported, "socratic.json").writeText(
            LectioJson.encodeToString(DocumentSocratic.serializer(), DocumentSocratic(chapters = mapOf("0-4" to closed.copy(spentUsd = 0.04, requests = 9), "5-9" to started))),
        )
        val merge = work.merge(here.id, exported)
        assertTrue(merge.took)
        val now = data.socratic.read(here.id)
        assertEquals(closed.copy(spentUsd = 0.09, requests = 9), now.chapters["0-4"])
        assertEquals(started, now.chapters["5-9"])
        assertEquals(0.09, now.spentUsd, 1e-9)
        assertEquals(9, now.requests)
        // This device spent more than the folder says: it still has something to send.
        assertTrue(merge.ahead)

        // The same folder again: nothing to take, and the file is not written a second time.
        File(exported, "socratic.json").writeText(LectioJson.encodeToString(DocumentSocratic.serializer(), now))
        val changed = work.stamp(here.id)
        val quiet = work.merge(here.id, exported)
        assertFalse(quiet.took)
        assertFalse(quiet.ahead)
        assertEquals(changed, work.stamp(here.id))

        // A folder that holds nonsense takes nothing away.
        File(exported, "socratic.json").writeText("pas du JSON")
        assertFalse(work.merge(here.id, exported).took)
        assertEquals(now, data.socratic.read(here.id))
    }

    @Test
    fun thePagesAChapterWasGivenAreKeptWithItByTheNameOfTheirDeposit() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        val pages = SocraticPages(first = 41, last = 55, fileId = "file_exemple_0001")
        assertEquals(15, pages.count)
        // A conversation held with its pages, and a chapter that only has a deposit yet: its first answer has not come.
        val kept = DocumentSocratic(chapters = mapOf("0-4" to started.copy(pages = pages), "5-9" to SocraticChapter(pages = pages.copy(first = 56, last = 60))))
        assertEquals(kept, data.socratic.update(info.id) { kept })
        assertEquals(kept, data.socratic.read(info.id))
        // A file written before the pages existed reads as a conversation on the text alone.
        File(documentDirectory(info.id), "socratic.json").writeText(
            """{"chapters":{"0-4":{"turns":[{"speaker":"APP","text":"début"},{"speaker":"TUTOR","text":"Que vaut une part ?"}],"text":42,"updatedAt":1000}}}""",
        )
        assertEquals(null, data.socratic.read(info.id).chapters.getValue("0-4").pages)
    }

    @Test
    fun aConversationHeldWithPagesThatCannotBeIsNotBelieved() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        // Not carried on without them as if nothing had happened: the tutor's earlier answers speak of what it saw there.
        for (pages in listOf(SocraticPages(0, 3, "file_a"), SocraticPages(9, 3, "file_a"), SocraticPages(1, 900, "file_a"), SocraticPages(-4, -1, "file_a"))) {
            val now = data.socratic.update(info.id) { DocumentSocratic(chapters = mapOf("0-4" to started.copy(pages = pages), "5-9" to further)) }
            assertEquals("$pages", setOf("5-9"), now.chapters.keys)
        }
    }

    @Test
    fun aNameTheServiceCouldNotHaveGivenNeverReachesARequest() = runBlocking {
        val info = data.documents.add(newDocument("Texte"))
        // The conversation stays one held with its pages; their deposit is forgotten, and they will be deposited again.
        for (name in listOf("file a/../b", "file\"}],\"x\":[{\"", "x".repeat(200), "fichier_é")) {
            val now = data.socratic.update(info.id) { DocumentSocratic(chapters = mapOf("0-4" to started.copy(pages = SocraticPages(1, 3, name)))) }
            assertEquals(name, started.copy(pages = SocraticPages(1, 3)), now.chapters["0-4"])
        }
        // Pages not deposited yet have no name: that is a state the app writes itself.
        val waiting = started.copy(pages = SocraticPages(1, 3))
        assertEquals(waiting, data.socratic.update(info.id) { DocumentSocratic(chapters = mapOf("0-4" to waiting)) }.chapters["0-4"])
    }

    @Test
    fun theConversationThatIsKeptOnBothDevicesBringsItsPagesWithIt() {
        val here = started.copy(pages = SocraticPages(41, 55, "file_here"))
        val there = further.copy(pages = SocraticPages(41, 55, "file_there"))
        val mine = DocumentSocratic(chapters = mapOf("0-4" to here))
        val theirs = DocumentSocratic(chapters = mapOf("0-4" to there))
        // The later conversation wins whole, on both devices: one deposit is named from then on, and nothing is sent again.
        assertEquals(there, mergedSocratic(mine, theirs).chapters["0-4"])
        assertEquals(mergedSocratic(mine, theirs), mergedSocratic(theirs, mine))
        // A chapter that only one device has opened comes with its pages.
        assertEquals(here, mergedSocratic(mine, DocumentSocratic()).chapters["0-4"])
    }
}
