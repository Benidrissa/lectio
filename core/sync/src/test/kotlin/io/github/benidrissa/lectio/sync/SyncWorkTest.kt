package io.github.benidrissa.lectio.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.DocumentKeySentences
import io.github.benidrissa.lectio.model.KeyPick
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.SyncProgress
import io.github.benidrissa.lectio.model.SyncStep
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * What an AI wrote for a document, and the person paid for, follows them from device to device after the book itself was sent:
 * nothing of it is ever paid for twice, and nothing of it is ever lost to a synchronisation.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class SyncWorkTest : SyncTestBase() {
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

    private fun archive(vararg files: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, text) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun manifest(document: String, format: Int = 1) = "work.json" to """{"format":$format,"document":"$document","device":"ailleurs","at":1}"""

    /** Two devices that both have the same book, and agree with the folder about it. */
    private suspend fun twoDevicesWithOneBook(): Triple<Device, Device, String> {
        val phone = smartDevice("phone")
        val book = phone.add("Un manuel", blocks = 8)
        phone.sync()
        val tablet = smartDevice("tablet")
        tablet.sync()
        remote.writes.clear()
        return Triple(phone, tablet, book.id)
    }

    @Test
    fun whatWasPaidForAfterTheBookWasSentReachesTheOtherDevice() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "paragraphe 3 traduit")

        val steps = ArrayList<SyncStep>()
        val sent = phone.engine.run(wifiOnly = false) { progress: SyncProgress -> steps += progress.step }
        assertEquals(1, sent.aiSent)
        assertEquals(0, sent.aiReceived)
        assertEquals(listOf("upload work $id"), remote.writes)
        assertTrue(SyncStep.AI_WORK in steps)
        // The person recognises the file in their Drive.
        assertEquals("Un manuel (${id.take(8)}).ia.zip", remote.workOf(id)!!.name)

        val received = tablet.sync()
        assertEquals(1, received.aiReceived)
        assertEquals(0, received.aiSent)
        assertEquals(setOf("paragraphe 3 traduit"), tablet.notes!!.of(id))
    }

    @Test
    fun aPassWithNothingNewReadsNothingAndWritesNothing() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "a")
        phone.sync()
        tablet.sync()
        remote.writes.clear()
        remote.reads = 0
        val merges = phone.notes!!.merges + tablet.notes!!.merges

        val first = phone.sync()
        val second = tablet.sync()

        assertEquals(emptyList<String>(), remote.writes)
        assertEquals(0, remote.reads)
        assertEquals(merges, phone.notes!!.merges + tablet.notes!!.merges)
        assertEquals(0, first.aiSent + first.aiReceived + second.aiSent + second.aiReceived)
    }

    @Test
    fun whatEachDevicePaidForEndsOnBoth() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "chapitre 1")
        tablet.notes!!.add(id, "chapitre 2")

        phone.sync()
        val second = tablet.sync()
        // The tablet took the phone's part and sent the two together: the archive was replaced, not doubled.
        assertEquals(1, second.aiReceived)
        assertEquals(1, second.aiSent)
        assertEquals(1, remote.all().count { it.kind == RemoteKind.WORK })
        val third = phone.sync()
        assertEquals(1, third.aiReceived)
        assertEquals(0, third.aiSent)

        assertEquals(setOf("chapitre 1", "chapitre 2"), phone.notes!!.of(id))
        assertEquals(setOf("chapitre 1", "chapitre 2"), tablet.notes!!.of(id))

        // And then both are at rest.
        remote.writes.clear()
        phone.sync()
        tablet.sync()
        assertEquals(emptyList<String>(), remote.writes)
    }

    @Test
    fun aDeviceThatLostItsCopyTakesItBackAndRemovesNothingFromTheFolder() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "a", "b")
        phone.sync()
        tablet.sync()
        remote.writes.clear()

        // The tablet's housekeeping freed some room: that is not the person erasing their translations.
        tablet.notes!!.kept.getValue(id).remove("a")
        tablet.sync()

        assertEquals(setOf("a", "b"), tablet.notes!!.of(id))
        assertEquals(emptyList<String>(), remote.writes)
        assertTrue(entries(remote.bytes(remote.workOf(id)!!)).getValue("notes/lines.txt").contains("a"))
    }

    @Test
    fun twoDevicesThatWriteAtTheSameMomentLoseNothing() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "du téléphone")
        phone.sync()
        // The tablet writes over the phone's archive without having read it, as two devices that send at the same moment do.
        val file = remote.workOf(id)!!
        remote.overwrite(file, archive(manifest(id), "notes/lines.txt" to "de la tablette"))

        phone.sync()

        assertEquals(setOf("du téléphone", "de la tablette"), phone.notes!!.of(id))
        val lines = entries(remote.bytes(remote.workOf(id)!!)).getValue("notes/lines.txt").lines().toSet()
        assertEquals(setOf("du téléphone", "de la tablette"), lines)
    }

    @Test
    fun theSentencesAnAiChoseFollowAndErasingThemFollowsToo() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.data.keySentences.update(id) { DocumentKeySentences(picks = mapOf(2 to KeyPick(listOf(1), 77, "claude-haiku-5-5")), spentUsd = 0.02, requests = 1) }
        phone.sync()
        tablet.sync()

        val there = tablet.data.keySentences.read(id)
        assertEquals(mapOf(2 to KeyPick(listOf(1), 77, "claude-haiku-5-5")), there.picks)
        assertEquals(0.02, there.spentUsd, 1e-9)

        // The tablet asks about another paragraph; the phone finds it without paying for it.
        tablet.data.keySentences.update(id) { it.copy(picks = it.picks + (5 to KeyPick(listOf(0), 12, "claude-haiku-5-5")), spentUsd = 0.03, requests = 2) }
        tablet.sync()
        phone.sync()
        assertEquals(setOf(2, 5), phone.data.keySentences.read(id).picks.keys)
        assertEquals(0.03, phone.data.keySentences.read(id).spentUsd, 1e-9)

        // « Effacer les repères de ce document » on the phone: they do not come back from the tablet, they go there too.
        phone.data.keySentences.update(id) { DocumentKeySentences(spentUsd = it.spentUsd, acceptedUsd = it.acceptedUsd, requests = it.requests, erased = it.erased + 1) }
        phone.sync()
        tablet.sync()
        phone.sync()
        assertEquals(emptyMap<Int, KeyPick>(), phone.data.keySentences.read(id).picks)
        assertEquals(emptyMap<Int, KeyPick>(), tablet.data.keySentences.read(id).picks)
        // What they cost is not forgotten.
        assertEquals(0.03, tablet.data.keySentences.read(id).spentUsd, 1e-9)
    }

    private fun asked(documentId: String, text: String, block: Int, origin: AiEngineKind = AiEngineKind.CLOUD) =
        Question(documentId = documentId, section = 0, kind = QuestionKind.FACTUAL, origin = origin, text = text, answer = "Une réponse.", passage = Passage(block, 0, 12), quote = "Paragraphe n")

    @Test
    fun theQuestionsAModelWroteFollowAndAreNotAnsweredForThePerson() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        val written = phone.data.questionStore.insert(listOf(asked(id, "Que dit le paragraphe 2 ?", 2), asked(id, "Écrite par les règles ?", 3, AiEngineKind.RULES)))
        phone.data.questionStore.update(written[0].copy(guess = "je crois que…", revealed = true))

        val sent = phone.sync()
        val received = tablet.sync()

        assertEquals(1, sent.aiSent)
        assertEquals(1, received.aiReceived)
        val there = tablet.data.questionStore.list(id)
        // The question of the model, and not the one of the rules: those cost nothing, and a model on the tablet would do better.
        assertEquals(listOf("Que dit le paragraphe 2 ?"), there.map { it.text })
        assertNull(there.single().guess)
        assertFalse(there.single().revealed)

        // The tablet has more written for another passage; the phone finds it without paying for it.
        tablet.data.questionStore.insert(listOf(asked(id, "Que dit le paragraphe 5 ?", 5)))
        tablet.sync()
        phone.sync()
        assertEquals(setOf("Que dit le paragraphe 2 ?", "Écrite par les règles ?", "Que dit le paragraphe 5 ?"), phone.data.questionStore.list(id).map { it.text }.toSet())
        // What the person answered on the phone is still theirs, there.
        assertEquals("je crois que…", phone.data.questionStore.list(id).single { it.text == "Que dit le paragraphe 2 ?" }.guess)

        remote.writes.clear()
        phone.sync()
        tablet.sync()
        assertEquals(emptyList<String>(), remote.writes)
    }

    @Test
    fun aDeviceOfTheVersionBeforeCarriesTheQuestionsWithoutKnowingThem() = runBlocking {
        val (phone, _, id) = twoDevicesWithOneBook()
        phone.data.questionStore.insert(listOf(asked(id, "Que dit le paragraphe 2 ?", 2)))
        phone.sync()

        // The version before this one keeps the sentences of the skim mode and knows nothing of the questions.
        val older = smartDevice("older") { it.name != "questions" }
        older.sync()
        older.data.questionStore.insert(listOf(asked(id, "Restée sur l'ancien appareil ?", 4)))
        older.notes!!.add(id, "traduit sur l'ancien appareil")
        older.sync()

        // It sent what it has, and what it does not know went back as it came.
        val archive = entries(remote.bytes(remote.workOf(id)!!))
        assertTrue(archive.getValue("questions/questions.json").contains("Que dit le paragraphe 2 ?"))
        assertTrue(archive.getValue("notes/lines.txt").contains("traduit sur l'ancien appareil"))
        assertEquals(emptyList<String>(), older.data.questionStore.list(id).filter { it.text == "Que dit le paragraphe 2 ?" }.map { it.text })

        // And the device that knows them has lost nothing.
        phone.sync()
        assertEquals(listOf("Que dit le paragraphe 2 ?"), phone.data.questionStore.list(id).map { it.text })
        assertEquals(setOf("traduit sur l'ancien appareil"), phone.notes!!.of(id))
    }

    @Test
    fun aBookReceivedLaterComesWithEverythingWrittenSinceItWasSent() = runBlocking {
        val phone = smartDevice("phone")
        val book = phone.add("Un manuel", blocks = 8)
        phone.sync()
        phone.notes!!.add(book.id, "traduit après l'envoi")
        phone.sync()

        val tablet = smartDevice("tablet")
        val report = tablet.sync()

        assertEquals(1, report.received)
        assertEquals(1, report.aiReceived)
        assertEquals(setOf("traduit après l'envoi"), tablet.notes!!.of(book.id))
    }

    @Test
    fun movingInABookDoesNotMakeTheWorkTravelAgain() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "a")
        phone.sync()
        tablet.sync()
        val merges = tablet.notes!!.merges
        remote.writes.clear()

        // The state file changes at every reading; what is remembered of the work must survive that.
        phone.data.documents.setPosition(id, 4)
        phone.sync()
        tablet.sync()

        assertEquals(listOf("update state $id"), remote.writes)
        assertEquals(merges, tablet.notes!!.merges)
        assertEquals(4, tablet.data.documents.get(id)!!.lastBlock)
    }

    @Test
    fun aDeletedBookTakesItsWorkToTheBin() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "a")
        phone.sync()
        tablet.sync()

        phone.data.documents.delete(id)
        phone.sync()

        assertNull(remote.workOf(id))
        assertTrue(remote.trashed.any { it.kind == RemoteKind.WORK && it.document == id })
        tablet.sync()
        assertNull(tablet.data.documents.get(id))
    }

    @Test
    fun theWorkLeftBehindByAVersionThatDoesNotKnowItIsTidied() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "a")
        phone.sync()
        tablet.sync()

        // A device with the version before this one deletes the book: it marks the state, bins the book, and leaves the work.
        phone.data.documents.delete(id)
        phone.sync()
        remote.put("Un manuel.ia.zip", RemoteKind.WORK, id, archive(manifest(id), "notes/lines.txt" to "a"))

        tablet.sync()

        assertNull(tablet.data.documents.get(id))
        assertNull(remote.workOf(id))
    }

    @Test
    fun anArchiveThatIsNotOneIsReplacedByWhatThisDeviceHas() = runBlocking {
        val (phone, _, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "a")
        phone.sync()
        remote.overwrite(remote.workOf(id)!!, "pas une archive".toByteArray())
        remote.writes.clear()

        val report = phone.sync()

        assertEquals(listOf("replace work $id"), remote.writes)
        assertEquals(0, report.failed)
        assertEquals("a", entries(remote.bytes(remote.workOf(id)!!)).getValue("notes/lines.txt"))
    }

    @Test
    fun anArchiveThisDeviceCannotUnpackIsNeverWrittenOver() = runBlocking {
        val (phone, _, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "du téléphone")
        // The folder holds what the tablet paid for, in a good archive.
        val theirs = archive(manifest(id), "notes/lines.txt" to "de la tablette")
        remote.put("Un manuel.ia.zip", RemoteKind.WORK, id, theirs)
        // The phone's own storage fails while it unpacks: where a directory should be made, something is in the way.
        remote.afterDownload = { file, target -> if (file.kind == RemoteKind.WORK) File(target.parentFile, "in").writeText("pas un dossier") }

        val report = phone.sync()

        // It is this device's trouble, not an archive that is not one: nothing was sent over what the tablet wrote.
        assertEquals(1, report.failed)
        assertEquals(emptyList<String>(), remote.writes)
        assertTrue(theirs.contentEquals(remote.bytes(remote.workOf(id)!!)))
        assertEquals(setOf("du téléphone"), phone.notes!!.of(id))

        // Once the storage works again, the two are made one.
        remote.afterDownload = null
        phone.sync()
        assertEquals(setOf("du téléphone", "de la tablette"), phone.notes!!.of(id))
        assertEquals(setOf("du téléphone", "de la tablette"), entries(remote.bytes(remote.workOf(id)!!)).getValue("notes/lines.txt").lines().toSet())
    }

    @Test
    fun aSecondArchiveOfADocumentGoesAndNothingOfItIsLost() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "a")
        phone.sync()
        // The tablet sent its first archive at the same moment: there are two, and every device uses the older.
        tablet.notes!!.add(id, "b")
        remote.put("Un manuel.ia.zip", RemoteKind.WORK, id, archive(manifest(id), "notes/lines.txt" to "b"), createdTime = "2026-12-11T23:00:00.000Z")
        assertEquals(2, remote.all().count { it.kind == RemoteKind.WORK })

        phone.sync()
        assertEquals(1, remote.all().count { it.kind == RemoteKind.WORK })
        tablet.sync()
        phone.sync()

        assertEquals(1, remote.all().count { it.kind == RemoteKind.WORK })
        assertEquals(setOf("a", "b"), phone.notes!!.of(id))
        assertEquals(setOf("a", "b"), tablet.notes!!.of(id))
    }

    @Test
    fun anArchiveOfANewerVersionIsLeftAlone() = runBlocking {
        val (phone, _, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "a")
        val newer = archive(manifest(id, format = 2), "notes/lines.txt" to "autrement rangé")
        remote.put("Un manuel.ia.zip", RemoteKind.WORK, id, newer)

        val report = phone.sync()

        assertTrue(report.newerVersionSeen)
        assertEquals(emptyList<String>(), remote.writes)
        assertTrue(newer.contentEquals(remote.bytes(remote.workOf(id)!!)))
        assertEquals(setOf("a"), phone.notes!!.of(id))

        // It is not fetched again at every pass while it stays as it is, and the screen goes on saying so.
        remote.reads = 0
        phone.notes!!.add(id, "b")
        val again = phone.sync()
        assertTrue(again.newerVersionSeen)
        assertEquals(0, remote.reads)
        assertEquals(emptyList<String>(), remote.writes)

        // Once that device has written it anew, it is looked at again.
        remote.overwrite(remote.workOf(id)!!, archive(manifest(id, format = 2), "notes/lines.txt" to "encore autrement"))
        phone.sync()
        assertEquals(1, remote.reads)
    }

    @Test
    fun whatANewerVersionKeepsInTheArchiveGoesBackAsItCame() = runBlocking {
        val (phone, _, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "a")
        remote.put("Un manuel.ia.zip", RemoteKind.WORK, id, archive(manifest(id), "notes/lines.txt" to "b", "resumes/chapitre-1.json" to """{"texte":"…"}"""))

        phone.sync()

        val sent = entries(remote.bytes(remote.workOf(id)!!))
        assertEquals(setOf("a", "b"), sent.getValue("notes/lines.txt").lines().toSet())
        assertEquals("""{"texte":"…"}""", sent.getValue("resumes/chapitre-1.json"))
    }

    @Test
    fun anArchiveCannotWriteOutsideItsOwnPlace() = runBlocking {
        val (phone, _, id) = twoDevicesWithOneBook()
        val hostile =
            archive(
                manifest(id),
                "notes/../../../evil.txt" to "x",
                "../evil.txt" to "x",
                "/evil.txt" to "x",
                "NOTES/lines.txt" to "pas un nom de cette application",
                "notes/lines.txt" to "honnête",
            )
        remote.put("Un manuel.ia.zip", RemoteKind.WORK, id, hostile)

        phone.sync()

        assertEquals(setOf("honnête"), phone.notes!!.of(id))
        assertFalse(phone.directory.walkTopDown().any { it.name == "evil.txt" })
        assertFalse(File(phone.directory.parentFile, "evil.txt").exists())
    }

    @Test
    fun anArchiveOfAnotherDocumentIsNotBelieved() = runBlocking {
        val (phone, _, id) = twoDevicesWithOneBook()
        remote.put("Un manuel.ia.zip", RemoteKind.WORK, id, archive(manifest("un-autre-document"), "notes/lines.txt" to "d'un autre livre"))

        phone.sync()

        assertEquals(emptySet<String>(), phone.notes!!.of(id))
    }

    @Test
    fun aHeavyWorkWaitsForWifiAndALightOneDoesNot() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.unmetered = false
        phone.notes!!.add(id, "léger")

        val light = phone.sync(wifiOnly = true)
        assertEquals(1, light.aiSent)
        assertEquals(0, light.waitingForWifi)

        // Three megabytes that do not compress: a very large book translated nearly whole.
        phone.notes!!.ballast = 3 * 1024 * 1024
        phone.notes!!.add(id, "lourd")
        remote.writes.clear()
        val heavy = phone.sync(wifiOnly = true)
        assertEquals(0, heavy.aiSent)
        assertEquals(1, heavy.waitingForWifi)
        assertEquals(emptyList<String>(), remote.writes)

        phone.unmetered = true
        val onWifi = phone.sync(wifiOnly = true)
        assertEquals(1, onWifi.aiSent)
        assertEquals(0, onWifi.waitingForWifi)

        // The same on the way in: the tablet, on mobile data, waits for the heavy archive.
        tablet.unmetered = false
        val waiting = tablet.sync(wifiOnly = true)
        assertEquals(1, waiting.waitingForWifi)
        assertEquals(emptySet<String>(), tablet.notes!!.of(id))
        tablet.unmetered = true
        tablet.sync(wifiOnly = true)
        assertEquals(setOf("léger", "lourd"), tablet.notes!!.of(id))
    }

    @Test
    fun twoDevicesThatEachRefuseSomethingOfTheOtherDoNotSendTheArchiveForEver() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        // Each keeps a line the other does not take: each archive lacks something the other device holds.
        phone.notes!!.refused = { it.startsWith("tablette") }
        tablet.notes!!.refused = { it.startsWith("téléphone") }
        phone.notes!!.add(id, "téléphone : ligne a")
        tablet.notes!!.add(id, "tablette : ligne b")

        repeat(6) {
            phone.sync()
            tablet.sync()
        }

        // Each sent its own once, then again three times, and stopped.
        assertEquals(8, remote.writes.count { it.endsWith("work $id") })
        remote.writes.clear()
        val read = remote.reads
        repeat(3) {
            phone.sync()
            tablet.sync()
        }
        assertEquals(emptyList<String>(), remote.writes)
        assertEquals(read, remote.reads)
        assertEquals(setOf("téléphone : ligne a"), phone.notes!!.of(id))
        assertEquals(setOf("tablette : ligne b"), tablet.notes!!.of(id))

        // Something new on the phone is sent as always.
        phone.notes!!.add(id, "téléphone : ligne c")
        assertEquals(1, phone.sync().aiSent)
        assertTrue(entries(remote.bytes(remote.workOf(id)!!)).getValue("notes/lines.txt").contains("téléphone : ligne c"))
    }

    @Test
    fun whatADeviceLostFromTheFolderIsPutBackWithoutAnythingHavingChangedOnIt() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "paragraphe 3 traduit")
        phone.sync()
        tablet.sync()
        // The archive is thrown away in Drive, by hand: nothing changed on either device.
        remote.trash(remote.workOf(id)!!)
        remote.writes.clear()

        assertEquals(1, phone.sync().aiSent)

        assertNotNull(remote.workOf(id))
        assertEquals(listOf("upload work $id"), remote.writes)
    }

    @Test
    fun whatIsNotWorthAFileIsNotSent() = runBlocking {
        val (phone, tablet, id) = twoDevicesWithOneBook()
        // The device keeps something that changes its stamp and that it does not send.
        phone.notes!!.unsent = { true }
        phone.notes!!.add(id, "gardé pour soi")

        val reports = listOf(phone.sync(), tablet.sync(), phone.sync())

        assertNull(remote.workOf(id))
        assertEquals(emptyList<String>(), remote.writes)
        assertEquals(0, reports.sumOf { it.aiSent + it.aiReceived + it.failed })
    }

    @Test
    fun aPartThatFailsOnOneBookDoesNotStopTheOthers() = runBlocking {
        val phone = smartDevice("phone")
        val first = phone.add("Premier", blocks = 4)
        val second = phone.add("Second", blocks = 4)
        phone.notes!!.add(first.id, "a")
        phone.notes!!.add(second.id, "b")
        phone.sync()
        val tablet = smartDevice("tablet")
        tablet.notes!!.failure = IllegalStateException("le disque refuse")

        val report = tablet.sync()

        // Both books are there; their work is tried again at the next pass, and arrives.
        assertEquals(2, report.received)
        assertEquals(2, report.failed)
        tablet.notes!!.failure = null
        val again = tablet.sync()
        assertEquals(0, again.failed)
        assertEquals(setOf("a"), tablet.notes!!.of(first.id))
        assertEquals(setOf("b"), tablet.notes!!.of(second.id))
    }

    @Test
    fun aDeviceThatKeepsNoWorkLeavesTheFoldersAlone() = runBlocking {
        val (phone, _, id) = twoDevicesWithOneBook()
        phone.notes!!.add(id, "a")
        phone.sync()
        val before = remote.bytes(remote.workOf(id)!!)

        // The version before this one: it does not know this kind of file, and must not touch it.
        val old = device("old")
        old.sync()
        old.data.documents.setPosition(id, 3)
        old.sync()

        assertTrue(before.contentEquals(remote.bytes(remote.workOf(id)!!)))
    }
}
