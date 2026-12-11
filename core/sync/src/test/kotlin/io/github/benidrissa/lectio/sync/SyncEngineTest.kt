package io.github.benidrissa.lectio.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.data.sync.DocumentState
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.SyncProgress
import io.github.benidrissa.lectio.model.SyncStep
import io.github.benidrissa.lectio.model.ThemeMode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class SyncEngineTest : SyncTestBase() {
    private fun documentFile(device: Device, id: String, relative: String) = File(device.directory, "documents/$id/$relative")

    // ---- Books ---------------------------------------------------------------------------------------------------------------

    @Test
    fun theBooksOfOneDeviceArriveOnAnotherWithoutBeingImportedAgain() = runBlocking {
        val phone = device("phone")
        val article = phone.add("Article « important »", blocks = 12, withFiles = true)
        val novel = phone.add("Roman", blocks = 6)
        phone.data.documents.setPosition(article.id, 5)
        phone.data.documents.markSeen(article.id, listOf(0, 1, 2, 3))
        phone.data.documents.setDocType(novel.id, DocType.NARRATIVE)
        phone.data.documents.setFinished(novel.id, true)

        val sent = phone.sync()
        assertEquals(2, sent.sent)
        assertEquals(2, sent.documents)
        assertEquals(0, sent.received)

        val tablet = device("tablet")
        val received = tablet.sync()
        assertEquals(2, received.received)
        assertEquals(0, received.sent)
        assertEquals(2, received.documents)

        // Same ids, same figures, same reading state: nothing was imported a second time.
        fun comparable(device: Device) = runBlocking { device.library().map { it.copy(coverPath = null, originalPath = null) }.sortedBy { it.id } }
        assertEquals(comparable(phone), comparable(tablet))
        val there = tablet.data.documents.get(article.id)!!
        assertEquals(5, there.lastBlock)
        assertEquals(setOf(0, 1, 2, 3), tablet.data.documents.seenBlocks(article.id))
        assertEquals(DocType.NARRATIVE, tablet.data.documents.get(novel.id)!!.docType)
        assertNotNull(tablet.data.documents.get(novel.id)!!.finishedAt)

        // The text, the pictures, the cover and the original are there, byte for byte.
        assertEquals(phone.data.documents.content(article.id), tablet.data.documents.content(article.id))
        for (relative in listOf("images/pic1.png", "cover.jpg", "original.pdf")) {
            assertArrayEquals(relative, documentFile(phone, article.id, relative).readBytes(), documentFile(tablet, article.id, relative).readBytes())
        }
        assertNotNull(there.coverPath)
        assertNotNull(there.originalPath)
    }

    @Test
    fun aPassWithNothingNewWritesNothing() = runBlocking {
        val phone = device("phone")
        phone.add("Un livre")
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()
        remote.writes.clear()

        val again = phone.sync()
        tablet.sync()
        assertEquals(emptyList<String>(), remote.writes)
        assertEquals(0, again.sent + again.received + again.removed + again.failed)
        assertEquals(1, again.documents)
    }

    @Test
    fun theStoredTranslationsAndTheSentencesAnAiChoseTravelWithTheBook() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Livre traduit")
        val translation = File(phone.data.translationsDirectory(book.id), "FR_TO_EN/cloud/0.json").apply {
            parentFile!!.mkdirs()
            writeText("""{"blocks":[]}""")
        }
        documentFile(phone, book.id, "key-sentences.json").writeText("""{"picks":{}}""")
        // Something that is not part of a document never leaves the phone.
        documentFile(phone, book.id, "notes-privees.txt").writeText("rien à voir")
        phone.sync()

        val tablet = device("tablet")
        tablet.sync()
        assertEquals(translation.readText(), File(tablet.data.translationsDirectory(book.id), "FR_TO_EN/cloud/0.json").readText())
        assertTrue(documentFile(tablet, book.id, "key-sentences.json").isFile)
        assertFalse(documentFile(tablet, book.id, "notes-privees.txt").exists())
    }

    // ---- Reading state -------------------------------------------------------------------------------------------------------

    @Test
    fun readingOnOneDeviceMovesThePositionOnTheOther() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre", blocks = 40)
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()

        now += 60_000
        tablet.data.documents.setPosition(book.id, 22)
        tablet.data.documents.markSeen(book.id, (10..22).toList())
        phone.data.documents.markSeen(book.id, listOf(0, 1, 2))
        tablet.sync()
        phone.sync()

        assertEquals(22, phone.data.documents.get(book.id)!!.lastBlock)
        // What each device saw is added together, on both.
        val all = (0..2).toSet() + (10..22).toSet()
        assertEquals(all, phone.data.documents.seenBlocks(book.id))
        tablet.sync()
        assertEquals(all, tablet.data.documents.seenBlocks(book.id))
        assertEquals(all.size / 40f, tablet.data.documents.get(book.id)!!.coverage, 0.001f)
    }

    @Test
    fun aBookOpenedOnADeviceThatWasBehindDoesNotTakeTheOtherDeviceBack() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre", blocks = 60)
        phone.data.documents.setPosition(book.id, 3)
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()

        // The phone reads on to block 50. The tablet, without a network, is opened on the book afterwards (it still shows block 3)
        // and closed again without moving.
        phone.data.documents.setPosition(book.id, 50)
        phone.sync()
        Thread.sleep(5)
        tablet.data.documents.setPosition(book.id, 3)
        tablet.data.flush()
        assertTrue(tablet.data.documents.get(book.id)!!.lastOpenedAt!! > phone.data.documents.get(book.id)!!.lastOpenedAt!!)

        tablet.sync()
        assertEquals(50, tablet.data.documents.get(book.id)!!.lastBlock)
        phone.sync()
        assertEquals(50, phone.data.documents.get(book.id)!!.lastBlock)
        // And they agree: nothing more is written.
        tablet.sync()
        remote.writes.clear()
        phone.sync()
        tablet.sync()
        assertEquals(emptyList<String>(), remote.writes)
    }

    @Test
    fun aWriteToTheFolderThatFailsLeavesNothingHalfTaken() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre", blocks = 30)
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()

        // The tablet changes a setting, a position and a title; the phone changes other things of its own.
        tablet.data.settings.update { it.copy(wordsPerMinute = 300) }
        tablet.data.documents.rename(book.id, "Renommé sur la tablette")
        tablet.sync()
        phone.data.settings.update { it.copy(reminderHour = 7) }
        phone.data.documents.setPosition(book.id, 12)

        // The phone's pass reads all that, and the network drops as it is about to write what it merged.
        remote.beforeWrite = { throw RemoteException(RemoteFailure.OFFLINE, "plus de réseau") }
        try {
            phone.sync()
            fail("the pass should have stopped")
        } catch (e: RemoteException) {
            assertEquals(RemoteFailure.OFFLINE, e.failure)
        }
        // Nothing of the tablet's was taken here without the folder and the ledger knowing: the phone is as it was.
        assertEquals(230, phone.data.settings.current().wordsPerMinute)
        assertEquals("Un livre", phone.data.documents.get(book.id)!!.title)

        // Meanwhile the tablet changes the same setting again. The phone's next pass must not prefer the older value to it.
        remote.beforeWrite = null
        tablet.data.settings.update { it.copy(wordsPerMinute = 320) }
        tablet.sync()
        phone.sync()
        tablet.sync()
        for (device in listOf(phone, tablet)) {
            assertEquals(device.name, 320, device.data.settings.current().wordsPerMinute)
            assertEquals(device.name, 7, device.data.settings.current().reminderHour)
            assertEquals(device.name, "Renommé sur la tablette", device.data.documents.get(book.id)!!.title)
            assertEquals(device.name, 12, device.data.documents.get(book.id)!!.lastBlock)
        }
    }

    @Test
    fun withThreeDevicesTheLastRealMoveWinsNotTheLastOpening() = runBlocking {
        val a = device("a")
        val book = a.add("Un livre", blocks = 80)
        a.data.documents.setPosition(book.id, 3)
        a.sync()
        val b = device("b")
        val c = device("c")
        b.sync()
        c.sync()

        // A reads to 50. C, without a network, then reads to 10. B, last of all, is opened on the book and does not move in it.
        a.data.documents.setPosition(book.id, 50)
        a.sync()
        Thread.sleep(5)
        c.data.documents.setPosition(book.id, 10)
        c.data.flush()
        Thread.sleep(5)
        b.data.documents.setPosition(book.id, 3)
        b.data.flush()

        // B synchronises first: it takes A's page, and what it writes carries the latest opening.
        b.sync()
        assertEquals(50, b.data.documents.get(book.id)!!.lastBlock)
        // C comes back: its move is later than A's, though earlier than B's opening. It is the one kept, everywhere.
        c.sync()
        assertEquals(10, c.data.documents.get(book.id)!!.lastBlock)
        a.sync()
        b.sync()
        assertEquals(10, a.data.documents.get(book.id)!!.lastBlock)
        assertEquals(10, b.data.documents.get(book.id)!!.lastBlock)

        // And then nothing is written any more.
        c.sync()
        a.sync()
        remote.writes.clear()
        for (device in listOf(a, b, c, a, b, c)) device.sync()
        assertEquals(emptyList<String>(), remote.writes)
    }

    @Test
    fun aVeryLongTitleTravelsWholeAndIsNeverRewritten() = runBlocking {
        val phone = device("phone")
        val long = "Un titre démesuré ".repeat(60).trim()
        assertTrue(long.length > 1_000)
        val book = phone.add(long)
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()
        assertEquals(long, tablet.data.documents.get(book.id)!!.title)

        remote.writes.clear()
        tablet.sync()
        phone.sync()
        tablet.sync()
        assertEquals(emptyList<String>(), remote.writes)

        // The tablet reads on: the phone takes its position, and the title is still whole everywhere.
        tablet.data.documents.setPosition(book.id, 4)
        tablet.sync()
        phone.sync()
        assertEquals(4, phone.data.documents.get(book.id)!!.lastBlock)
        assertEquals(long, phone.data.documents.get(book.id)!!.title)
        tablet.sync()
        remote.writes.clear()
        phone.sync()
        tablet.sync()
        assertEquals(emptyList<String>(), remote.writes)
        assertTrue(remote.text(remote.stateOf(book.id)!!).contains(long))
    }

    @Test
    fun aTitleOfUnreasonableLengthInTheFolderDoesNotKeepBeingRewritten() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre", blocks = 20)
        phone.sync()
        // Somebody, or a fault, wrote megabytes where the title goes.
        val file = remote.stateOf(book.id)!!
        val absurd = SyncJson.decodeFromString(DocumentState.serializer(), remote.text(file)).copy(title = "T".repeat(200_000), lastBlock = 6, lastOpenedAt = Long.MAX_VALUE / 2)
        remote.overwrite(file, SyncJson.encodeToString(DocumentState.serializer(), absurd).toByteArray())

        phone.sync()
        assertEquals(10_000, phone.data.documents.get(book.id)!!.title.length)
        assertEquals(6, phone.data.documents.get(book.id)!!.lastBlock)
        // What this device holds of it is not taken for a change made here: nothing is sent back, pass after pass.
        remote.writes.clear()
        phone.sync()
        phone.sync()
        assertEquals(emptyList<String>(), remote.writes)
    }

    @Test
    fun aRenameHereAndAReadingThereAreBothKept() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Titre d'origine", blocks = 30)
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()

        phone.data.documents.rename(book.id, "Titre corrigé")
        phone.data.documents.setLanguage(book.id, "en")
        tablet.data.documents.setPosition(book.id, 17)
        tablet.data.documents.setFinished(book.id, true)
        phone.sync()
        tablet.sync()
        phone.sync()

        for (device in listOf(phone, tablet)) {
            val info = device.data.documents.get(book.id)!!
            assertEquals(device.name, "Titre corrigé", info.title)
            assertEquals(device.name, "en", info.language)
            assertEquals(device.name, 17, info.lastBlock)
            assertNotNull(device.name, info.finishedAt)
        }
    }

    @Test
    fun whatThePersonDoesWhileAPassTalksToTheDriveIsNotUndone() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Titre d'origine", blocks = 50)
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()
        tablet.data.documents.setPosition(book.id, 10)
        tablet.sync()

        // The phone's pass has read the phone's state and is asking the Drive for the tablet's. Meanwhile, on the phone, the person
        // renames the book, marks it finished and reads on.
        remote.beforeRead = { file ->
            if (file.kind == RemoteKind.STATE) {
                remote.beforeRead = null
                phone.data.documents.rename(book.id, "Renommé pendant la synchronisation")
                phone.data.documents.setFinished(book.id, true)
                phone.data.documents.setPosition(book.id, 31)
                phone.data.documents.markSeen(book.id, listOf(30, 31))
            }
        }
        phone.sync()

        val after = phone.data.documents.get(book.id)!!
        assertEquals("Renommé pendant la synchronisation", after.title)
        assertNotNull(after.finishedAt)
        assertEquals(31, after.lastBlock)
        assertEquals(setOf(30, 31), phone.data.documents.seenBlocks(book.id))

        // And it is not lost for the other devices either: the next pass sends it.
        phone.sync()
        tablet.sync()
        val there = tablet.data.documents.get(book.id)!!
        assertEquals("Renommé pendant la synchronisation", there.title)
        assertNotNull(there.finishedAt)
        assertEquals(31, there.lastBlock)
    }

    @Test
    fun twoDevicesThatRenameABookNeitherHasOpenedEndUpWithTheSameTitle() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Titre")
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()

        phone.data.documents.rename(book.id, "Titre du téléphone")
        tablet.data.documents.rename(book.id, "Titre de la tablette")
        phone.sync()
        tablet.sync()
        phone.sync()
        val title = phone.data.documents.get(book.id)!!.title
        assertEquals(title, tablet.data.documents.get(book.id)!!.title)

        // And once they agree, nothing is written any more: neither keeps writing its own over the other's.
        remote.writes.clear()
        tablet.sync()
        phone.sync()
        assertEquals(emptyList<String>(), remote.writes)
    }

    @Test
    fun whatANewerVersionKeepsInAStateFileSurvivesADeviceThatDoesNotKnowIt() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre", blocks = 20)
        phone.sync()
        // A newer version, on another device, adds something of its own to the state file and moves the position.
        val file = remote.stateOf(book.id)!!
        val theirs = SyncJson.parseToJsonElement(remote.text(file)).jsonObject
        val newer = JsonObject(theirs + ("bookmarksOfTomorrow" to JsonPrimitive("12,40")) + ("lastBlock" to JsonPrimitive(7)) + ("lastOpenedAt" to JsonPrimitive(Long.MAX_VALUE / 2)))
        remote.overwrite(file, newer.toString().toByteArray())

        phone.sync()
        assertEquals(7, phone.data.documents.get(book.id)!!.lastBlock)
        // This device changes something and writes the file: what it does not know is still there.
        phone.data.documents.rename(book.id, "Renommé ici")
        phone.sync()
        val after = SyncJson.parseToJsonElement(remote.text(remote.stateOf(book.id)!!)).jsonObject
        assertEquals(JsonPrimitive("12,40"), after["bookmarksOfTomorrow"])
        assertEquals(JsonPrimitive("Renommé ici"), after["title"])
    }

    @Test
    fun aStateFileThatIsNoLongerOneIsReplacedByWhatThisDeviceHas() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre", blocks = 20)
        phone.data.documents.setPosition(book.id, 4)
        phone.sync()
        remote.overwrite(remote.stateOf(book.id)!!, "n'importe quoi, écrit à la main".toByteArray())

        val report = phone.sync()
        assertFalse(report.newerVersionSeen)
        val repaired = SyncJson.decodeFromString(DocumentState.serializer(), remote.text(remote.stateOf(book.id)!!))
        assertEquals("Un livre", repaired.title)
        assertEquals(4, repaired.lastBlock)
        assertEquals(1, phone.library().size)

        // On a device that does not have the book, a state that cannot be read is one book that failed, not the end of the pass.
        remote.overwrite(remote.stateOf(book.id)!!, "{\"title\": 12, \"lastBlock\": \"quatre\"".toByteArray())
        val tablet = device("tablet")
        assertEquals(1, tablet.sync().failed)
        assertEquals(0, tablet.library().size)
    }

    // ---- Deletions -----------------------------------------------------------------------------------------------------------

    @Test
    fun aBookDeletedOnOneDeviceIsDeletedOnTheOthersAndGoesToTheBin() = runBlocking {
        val phone = device("phone")
        val kept = phone.add("Gardé")
        val gone = phone.add("Supprimé")
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()
        assertEquals(2, tablet.library().size)

        phone.data.documents.delete(gone.id)
        phone.sync()
        assertTrue(remote.stateOf(gone.id)!!.deleted)
        assertNull(remote.bookOf(gone.id))
        assertEquals(listOf(gone.id), remote.trashed.map { it.document })

        val report = tablet.sync()
        assertEquals(1, report.removed)
        assertEquals(listOf(kept.id), tablet.library().map { it.id })
        assertFalse(File(tablet.directory, "documents/${gone.id}").exists())

        // And it does not come back, on either device.
        phone.sync()
        tablet.sync()
        assertEquals(listOf(kept.id), phone.library().map { it.id })
        assertEquals(listOf(kept.id), tablet.library().map { it.id })
    }

    @Test
    fun aPositionWrittenAtTheMomentOfADeletionDoesNotEraseTheDeletion() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre", blocks = 20)
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()

        phone.data.documents.delete(book.id)
        phone.sync()
        // The tablet had listed the folder just before, and now writes its reading position over the trace of the deletion.
        val file = remote.stateOf(book.id)!!
        remote.update(file, SyncJson.encodeToString(DocumentState.serializer(), DocumentState(title = "Un livre", lastBlock = 9, lastOpenedAt = 1)).toByteArray())
        assertTrue(remote.stateOf(book.id)!!.deleted)

        val report = tablet.sync()
        assertEquals(1, report.removed)
        assertEquals(0, tablet.library().size)
        phone.sync()
        assertEquals(0, phone.library().size)
        assertNull(remote.bookOf(book.id))
    }

    @Test
    fun aDeviceThatNeverSynchronisedABookDoesNotLoseItOnTheWordOfTheFolder() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre")
        phone.sync()
        // The same book is on another device by another way (a backup), and was never synchronised from there.
        val tablet = device("tablet")
        val archive = File(folder.newFolder(), "livre.zip")
        phone.data.sync.exportBook(book.id, archive)
        assertTrue(tablet.data.sync.importBook(book.id, archive, phone.data.sync.states().getValue(book.id)))

        phone.data.documents.delete(book.id)
        phone.sync()
        assertTrue(remote.stateOf(book.id)!!.deleted)

        val report = tablet.sync()
        assertEquals(0, report.removed)
        assertEquals(listOf(book.id), tablet.library().map { it.id })
        // The tablet's copy is the library's again: no longer marked as deleted, and its book is sent.
        assertFalse(remote.stateOf(book.id)!!.deleted)
        assertNotNull(remote.bookOf(book.id))
    }

    @Test
    fun throwingTheFolderAwayInDriveNeverEmptiesTheLibrary() = runBlocking {
        val phone = device("phone")
        phone.add("Premier")
        phone.add("Second")
        phone.sync()

        remote.throwFolderAway()
        val report = phone.sync()

        assertEquals(2, phone.library().size)
        assertEquals(0, report.removed)
        // Everything is sent again to the new folder.
        assertEquals(2, report.sent)
        assertEquals(2, remote.all().count { it.kind == RemoteKind.BOOK })
    }

    @Test
    fun filesThrownAwayOneByOneInDriveAreSentAgain() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre")
        phone.sync()
        remote.trash(remote.bookOf(book.id)!!)
        remote.trash(remote.stateOf(book.id)!!)

        val report = phone.sync()
        assertEquals(1, phone.library().size)
        assertEquals(1, report.sent)
        assertNotNull(remote.bookOf(book.id))
        assertFalse(remote.stateOf(book.id)!!.deleted)
    }

    @Test
    fun aBookWhoseFilesWereLostOnThisDeviceIsNotToldDeletedToTheOthers() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre")
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()

        File(phone.directory, "documents/${book.id}").deleteRecursively()
        phone.sync()
        tablet.sync()
        assertFalse(remote.stateOf(book.id)!!.deleted)
        assertEquals(1, tablet.library().size)
    }

    // ---- Settings ------------------------------------------------------------------------------------------------------------

    @Test
    fun aNewDeviceFindsTheSettingsButKeepsWhatBelongsToIt() = runBlocking {
        val phone = device("phone")
        phone.data.settings.update {
            it.copy(
                theme = ThemeMode.DARK,
                wordsPerMinute = 310,
                reader = it.reader.copy(fontScale = 1.4f, paged = true),
                selectedVoices = mapOf("fr" to "voix-du-telephone"),
                validatedVoices = setOf("voix-du-telephone"),
                hintsSeen = setOf(AppSettings.HINT_TRANSLATION_NOTE),
                keySentences = it.keySentences.copy(auto = true),
                onboardingDone = true,
            )
        }
        phone.sync()

        val tablet = device("tablet")
        tablet.data.settings.update { it.copy(selectedVoices = mapOf("fr" to "voix-de-la-tablette"), onboardingDone = true) }
        tablet.sync()

        val there = tablet.data.settings.current()
        assertEquals(ThemeMode.DARK, there.theme)
        assertEquals(310, there.wordsPerMinute)
        assertEquals(1.4f, there.reader.fontScale, 0.0001f)
        assertTrue(there.reader.paged)
        // The voices are those of the tablet's own engines; an agreement given on the phone is not given on the tablet.
        assertEquals(mapOf("fr" to "voix-de-la-tablette"), there.selectedVoices)
        assertEquals(emptySet<String>(), there.validatedVoices)
        assertEquals(emptySet<String>(), there.hintsSeen)
        assertFalse(there.keySentences.auto)
        assertTrue(there.onboardingDone)
        // And nothing of it is in the folder.
        val written = remote.text(remote.settingsFile()!!)
        assertFalse(written, written.contains("voix-du-telephone"))
        assertFalse(written, written.contains(AppSettings.HINT_TRANSLATION_NOTE))
    }

    @Test
    fun aSettingChangedOnEitherDeviceReachesTheOtherAndTheDeviceInHandWinsADisagreement() = runBlocking {
        val phone = device("phone")
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()

        tablet.data.settings.update { it.copy(audioSpeed = 1.5f) }
        phone.data.settings.update { it.copy(reminderHour = 7) }
        tablet.sync()
        phone.sync()
        tablet.sync()
        for (device in listOf(phone, tablet)) {
            assertEquals(device.name, 1.5f, device.data.settings.current().audioSpeed, 0.0001f)
            assertEquals(device.name, 7, device.data.settings.current().reminderHour)
        }

        // Both change the same setting between two passes: the one that synchronises last keeps its own.
        phone.data.settings.update { it.copy(theme = ThemeMode.SEPIA) }
        tablet.data.settings.update { it.copy(theme = ThemeMode.DARK) }
        phone.sync()
        tablet.sync()
        phone.sync()
        assertEquals(ThemeMode.DARK, tablet.data.settings.current().theme)
        assertEquals(ThemeMode.DARK, phone.data.settings.current().theme)
    }

    @Test
    fun aDeviceThatWasNotUpdatedYetDoesNotResetTheSettingsItDoesNotKnow() = runBlocking {
        val phone = device("phone")
        phone.sync()
        // A newer version of the app, on another device, wrote two settings this version has never heard of.
        val file = remote.settingsFile()!!
        val theirs = SyncJson.decodeFromString(SettingsFile.serializer(), remote.text(file))
        val newer =
            theirs.copy(
                device = "tablette à jour",
                settings =
                    JsonObject(
                        theirs.settings +
                            ("settingOfTomorrow" to JsonPrimitive("bleu")) +
                            ("reader" to JsonObject(theirs.settings.getValue("reader").jsonObject + ("marginOfTomorrow" to JsonPrimitive(3)))),
                    ),
            )
        remote.overwrite(file, SyncJson.encodeToString(SettingsFile.serializer(), newer).toByteArray())

        phone.sync()
        phone.data.settings.update { it.copy(wordsPerMinute = 280) }
        phone.sync()

        val after = SyncJson.decodeFromString(SettingsFile.serializer(), remote.text(remote.settingsFile()!!))
        assertEquals(JsonPrimitive("bleu"), after.settings["settingOfTomorrow"])
        assertEquals(JsonPrimitive(3), after.settings.getValue("reader").jsonObject["marginOfTomorrow"])
        assertEquals(JsonPrimitive(280), after.settings["wordsPerMinute"])
    }

    @Test
    fun aValueOfASettingThatThisVersionCannotHoldIsNotSentBackOverTheNewerOne() = runBlocking {
        val phone = device("phone")
        phone.sync()
        // A newer version, on another device, chose a theme this version has never heard of, and a reading speed beyond what its
        // own screen offers.
        val file = remote.settingsFile()!!
        val theirs = SyncJson.decodeFromString(SettingsFile.serializer(), remote.text(file))
        val newer = theirs.copy(settings = JsonObject(theirs.settings + ("theme" to JsonPrimitive("THEME_OF_TOMORROW")) + ("audioSpeed" to JsonPrimitive(3.5))))
        remote.overwrite(file, SyncJson.encodeToString(SettingsFile.serializer(), newer).toByteArray())

        // This device reads them as best it can.
        phone.sync()
        assertEquals(ThemeMode.SYSTEM, phone.data.settings.current().theme)
        assertEquals(2f, phone.data.settings.current().audioSpeed, 0.0001f)

        // It never writes its own reading of them back, pass after pass, even when the person changes something else here.
        remote.writes.clear()
        phone.sync()
        assertEquals(emptyList<String>(), remote.writes)
        phone.data.settings.update { it.copy(wordsPerMinute = 280) }
        phone.sync()
        var after = SyncJson.decodeFromString(SettingsFile.serializer(), remote.text(remote.settingsFile()!!)).settings
        assertEquals(JsonPrimitive("THEME_OF_TOMORROW"), after["theme"])
        assertEquals(JsonPrimitive(3.5), after["audioSpeed"])
        assertEquals(JsonPrimitive(280), after["wordsPerMinute"])

        // Until the person chooses a theme here: that is a change, and it goes.
        phone.data.settings.update { it.copy(theme = ThemeMode.DARK) }
        phone.sync()
        after = SyncJson.decodeFromString(SettingsFile.serializer(), remote.text(remote.settingsFile()!!)).settings
        assertEquals(JsonPrimitive("DARK"), after["theme"])
        assertEquals(JsonPrimitive(3.5), after["audioSpeed"])
    }

    @Test
    fun translatingOnThePhoneOnlyIsChosenDeviceByDevice() = runBlocking {
        val phone = device("phone")
        phone.data.settings.update { it.copy(translation = it.translation.copy(phoneOnly = true, readAhead = false)) }
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()
        // The rest of the translation's settings travels; "never send my text to the cloud" does not.
        assertFalse(tablet.data.settings.current().translation.readAhead)
        assertFalse(tablet.data.settings.current().translation.phoneOnly)

        // And a device where it is off cannot turn it off on the one where the person turned it on.
        tablet.data.settings.update { it.copy(translation = it.translation.copy(readAhead = true)) }
        tablet.sync()
        phone.sync()
        assertTrue(phone.data.settings.current().translation.readAhead)
        assertTrue(phone.data.settings.current().translation.phoneOnly)
    }

    @Test
    fun whatANewerVersionKeepsBesideTheSettingsSurvivesToo() = runBlocking {
        val phone = device("phone")
        phone.sync()
        val file = remote.settingsFile()!!
        val theirs = SyncJson.parseToJsonElement(remote.text(file)).jsonObject
        remote.overwrite(file, JsonObject(theirs + ("shelvesOfTomorrow" to JsonPrimitive("romans,essais"))).toString().toByteArray())

        phone.sync()
        phone.data.settings.update { it.copy(wordsPerMinute = 280) }
        phone.sync()
        val after = SyncJson.parseToJsonElement(remote.text(remote.settingsFile()!!)).jsonObject
        assertEquals(JsonPrimitive("romans,essais"), after["shelvesOfTomorrow"])
        assertEquals(JsonPrimitive(280), after.getValue("settings").jsonObject["wordsPerMinute"])
    }

    @Test
    fun aSettingsFileThatIsNoLongerOneIsReplacedByWhatThisDeviceHas() = runBlocking {
        val phone = device("phone")
        phone.data.settings.update { it.copy(wordsPerMinute = 310) }
        phone.sync()
        remote.overwrite(remote.settingsFile()!!, "plus du tout du JSON".toByteArray())

        val report = phone.sync()
        assertFalse(report.newerVersionSeen)
        val repaired = SyncJson.decodeFromString(SettingsFile.serializer(), remote.text(remote.settingsFile()!!))
        assertEquals(JsonPrimitive(310), repaired.settings["wordsPerMinute"])
        assertEquals(310, phone.data.settings.current().wordsPerMinute)
    }

    @Test
    fun aWordAddedToTheDictionaryWhileAPassTalksToTheDriveIsNotTakenForOneRemovedElsewhere() = runBlocking {
        val phone = device("phone")
        phone.data.pronunciation.save(PronunciationEntry(written = "IRM", spoken = "i-r-m", language = "fr"))
        phone.sync()
        val tablet = device("tablet")
        tablet.data.pronunciation.save(PronunciationEntry(written = "Piper", spoken = "païpeur", language = "fr"))
        tablet.sync()

        // The phone's pass has read the phone's dictionary and is reading the folder's; the person adds a word meanwhile.
        remote.beforeRead = { file ->
            if (file.kind == RemoteKind.SETTINGS) {
                remote.beforeRead = null
                phone.data.pronunciation.save(PronunciationEntry(written = "Kokoro", spoken = "kokoro"))
            }
        }
        phone.sync()
        assertTrue(phone.data.pronunciation.all().any { it.written == "Kokoro" })

        // The next pass starts from what they wrote: every device ends with the three words.
        phone.sync()
        tablet.sync()
        val all = setOf("IRM", "Piper", "Kokoro")
        assertEquals(all, phone.data.pronunciation.all().map { it.written }.toSet())
        assertEquals(all, tablet.data.pronunciation.all().map { it.written }.toSet())
    }

    @Test
    fun aWordAddedWhileTheMergedDictionaryIsBeingWrittenToTheFolderIsKeptAndSentNext() = runBlocking {
        val phone = device("phone")
        phone.data.pronunciation.save(PronunciationEntry(written = "IRM", spoken = "i-r-m", language = "fr"))
        phone.sync()
        val tablet = device("tablet")
        tablet.data.pronunciation.save(PronunciationEntry(written = "Piper", spoken = "païpeur", language = "fr"))
        tablet.sync()
        // The phone has its own new word, so that its pass has something to write to the folder.
        phone.data.pronunciation.save(PronunciationEntry(written = "Gemma", spoken = "djemma"))

        // While that write is on its way, the person adds one more word, corrects one and removes none.
        remote.beforeWrite = { kind ->
            if (kind == RemoteKind.SETTINGS) {
                remote.beforeWrite = null
                runBlocking {
                    phone.data.pronunciation.save(PronunciationEntry(written = "Kokoro", spoken = "kokoro"))
                    val irm = phone.data.pronunciation.all().first { it.written == "IRM" }
                    phone.data.pronunciation.save(irm.copy(spoken = "irm"))
                }
            }
        }
        phone.sync()
        fun words(device: Device) = runBlocking { device.data.pronunciation.all().associate { it.written to it.spoken } }
        // What came from the tablet is taken, and what the person did meanwhile is exactly as they left it.
        assertEquals(mapOf("IRM" to "irm", "Piper" to "païpeur", "Gemma" to "djemma", "Kokoro" to "kokoro"), words(phone))

        // And it is not forgotten: the next pass sends it, and the tablet ends with the same dictionary.
        phone.sync()
        tablet.sync()
        assertEquals(words(phone), words(tablet))
    }

    @Test
    fun aWordWrittenByHandInTheFolderUnderAnotherKeyIsStillOneWord() = runBlocking {
        val phone = device("phone")
        phone.sync()
        // The dictionary of the folder, edited by hand: spaces around the word, and a key of the editor's own invention.
        val file = remote.settingsFile()!!
        val theirs = SyncJson.decodeFromString(SettingsFile.serializer(), remote.text(file))
        val byHand = JsonObject(mapOf("fr| IRM " to JsonObject(mapOf("written" to JsonPrimitive(" IRM "), "spoken" to JsonPrimitive("i-r-m"), "language" to JsonPrimitive("fr")))))
        remote.overwrite(file, SyncJson.encodeToString(SettingsFile.serializer(), theirs.copy(pronunciation = byHand)).toByteArray())

        phone.sync()
        assertEquals(listOf(Triple("IRM", "i-r-m", "fr")), phone.data.pronunciation.all().map { Triple(it.written, it.spoken, it.language) })
        // The person corrects the word here: the correction holds, here and in the folder, where the word is still one entry.
        val irm = phone.data.pronunciation.all().single()
        phone.data.pronunciation.save(irm.copy(spoken = "irm"))
        phone.sync()
        phone.sync()
        assertEquals(listOf("irm"), phone.data.pronunciation.all().map { it.spoken })
        val after = SyncJson.decodeFromString(SettingsFile.serializer(), remote.text(remote.settingsFile()!!)).pronunciation
        assertEquals(setOf("fr|IRM"), after.keys)
        assertEquals(JsonPrimitive("irm"), after.getValue("fr|IRM").jsonObject["spoken"])
    }

    @Test
    fun aWordThatIsTwiceInTheDictionaryOfADeviceIsRemovedOrCorrectedAsOne() = runBlocking {
        val phone = device("phone")
        // Nothing forbids the same word twice on a device, said two ways.
        phone.data.pronunciation.save(PronunciationEntry(written = "Piper", spoken = "piper", language = "fr"))
        phone.data.pronunciation.save(PronunciationEntry(written = "Piper", spoken = "païpeur", language = "fr"))
        phone.data.pronunciation.save(PronunciationEntry(written = "IRM", spoken = "i-r-m", language = "fr"))
        phone.data.pronunciation.save(PronunciationEntry(written = "IRM", spoken = "hi-r-m", language = "fr"))
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()

        // The tablet removes one word and corrects the other.
        tablet.data.pronunciation.delete(tablet.data.pronunciation.all().single { it.written == "Piper" }.id)
        val irm = tablet.data.pronunciation.all().single { it.written == "IRM" }
        tablet.data.pronunciation.save(irm.copy(spoken = "irm"))
        tablet.sync()
        phone.sync()
        assertEquals(listOf("IRM" to "irm"), phone.data.pronunciation.all().map { it.written to it.spoken })

        // And the removal does not come back from the row that was left: nothing more is written, and the tablet keeps its own.
        phone.sync()
        tablet.sync()
        remote.writes.clear()
        phone.sync()
        tablet.sync()
        assertEquals(emptyList<String>(), remote.writes)
        assertEquals(listOf("IRM" to "irm"), tablet.data.pronunciation.all().map { it.written to it.spoken })
    }

    @Test
    fun aSettingsFileFromANewerFormatIsLeftAlone() = runBlocking {
        val phone = device("phone")
        phone.sync()
        val file = remote.settingsFile()!!
        val newer = """{"format":99,"settings":{"theme":"DARK"},"pronunciation":{}}"""
        remote.overwrite(file, newer.toByteArray())

        phone.data.settings.update { it.copy(wordsPerMinute = 280) }
        val report = phone.sync()
        assertTrue(report.newerVersionSeen)
        assertEquals(newer, remote.text(remote.settingsFile()!!))
        assertEquals(ThemeMode.SYSTEM, phone.data.settings.current().theme)
    }

    @Test
    fun thePronunciationDictionaryIsTheSameEverywhere() = runBlocking {
        val phone = device("phone")
        phone.data.pronunciation.save(PronunciationEntry(written = "IRM", spoken = "i-r-m", language = "fr"))
        phone.data.pronunciation.save(PronunciationEntry(written = "Dunlosky", spoken = "Dun-los-ki"))
        phone.sync()
        val tablet = device("tablet")
        tablet.data.pronunciation.save(PronunciationEntry(written = "Piper", spoken = "païpeur", language = "fr"))
        tablet.sync()
        phone.sync()

        fun words(device: Device) = runBlocking { device.data.pronunciation.all().map { Triple(it.written, it.spoken, it.language) }.toSet() }
        val all = setOf(Triple("IRM", "i-r-m", "fr"), Triple("Dunlosky", "Dun-los-ki", null), Triple("Piper", "païpeur", "fr"))
        assertEquals(all, words(phone))
        assertEquals(all, words(tablet))

        // An entry corrected on one device and one removed on the other.
        val irm = tablet.data.pronunciation.all().first { it.written == "IRM" }
        tablet.data.pronunciation.save(irm.copy(spoken = "irm"))
        phone.data.pronunciation.delete(phone.data.pronunciation.all().first { it.written == "Piper" }.id)
        tablet.sync()
        phone.sync()
        tablet.sync()
        val after = setOf(Triple("IRM", "irm", "fr"), Triple("Dunlosky", "Dun-los-ki", null))
        assertEquals(after, words(phone))
        assertEquals(after, words(tablet))
    }

    // ---- Network and failures ------------------------------------------------------------------------------------------------

    @Test
    fun onAMeteredNetworkTheBooksWaitAndTheReadingPositionsDoNot() = runBlocking {
        val phone = device("phone")
        val first = phone.add("Premier", blocks = 20)
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()

        phone.unmetered = false
        phone.add("Second")
        phone.data.documents.setPosition(first.id, 9)
        val report = phone.sync(wifiOnly = true)
        assertEquals(0, report.sent)
        assertEquals(1, report.waitingForWifi)
        assertEquals(1, remote.all().count { it.kind == RemoteKind.BOOK })

        // The tablet, on the mobile network too, gets the position and waits for the book.
        tablet.unmetered = false
        val there = tablet.sync(wifiOnly = true)
        assertEquals(9, tablet.data.documents.get(first.id)!!.lastBlock)
        assertEquals(0, there.received)

        // Back on Wi-Fi, or with the choice turned off, the book goes.
        assertEquals(1, phone.sync(wifiOnly = false).sent)
        tablet.unmetered = true
        assertEquals(1, tablet.sync(wifiOnly = true).received)
    }

    @Test
    fun aDamagedBookIsCountedAndDoesNotStopTheOthers() = runBlocking {
        val phone = device("phone")
        val good = phone.add("Bon")
        val bad = phone.add("Abîmé")
        phone.sync()
        remote.overwrite(remote.bookOf(bad.id)!!, "ceci n'est pas une archive".toByteArray())

        val tablet = device("tablet")
        val report = tablet.sync()
        assertEquals(1, report.received)
        assertEquals(1, report.failed)
        assertEquals(listOf(good.id), tablet.library().map { it.id })
        // Nothing of the damaged book is left behind.
        assertFalse(File(tablet.directory, "documents/${bad.id}").exists())
        assertEquals(emptyList<String>(), File(tablet.directory, "backup-staging").list().orEmpty().toList())
    }

    @Test
    fun aBookThatCannotBeUnpackedDoesNotStopTheOthers() = runBlocking {
        val phone = device("phone")
        val good = phone.add("Bon")
        val bad = phone.add("Impossible")
        phone.sync()
        // The book's own archive, with two entries that cannot both exist: a file, and a file inside that file.
        val archive = File(folder.newFolder(), "livre.zip")
        phone.data.sync.exportBook(bad.id, archive)
        val twisted = File(folder.newFolder(), "tordu.zip")
        java.util.zip.ZipFile(archive).use { source ->
            java.util.zip.ZipOutputStream(twisted.outputStream()).use { zip ->
                for (entry in source.entries()) {
                    zip.putNextEntry(java.util.zip.ZipEntry(entry.name))
                    zip.write(source.getInputStream(entry).readBytes())
                    zip.closeEntry()
                }
                for (name in listOf("files/images/a", "files/images/a/b")) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(byteArrayOf(1, 2, 3))
                    zip.closeEntry()
                }
            }
        }
        remote.overwrite(remote.bookOf(bad.id)!!, twisted.readBytes())

        val tablet = device("tablet")
        val report = tablet.sync()
        assertEquals(1, report.received)
        assertEquals(1, report.failed)
        assertEquals(listOf(good.id), tablet.library().map { it.id })
        assertFalse(File(tablet.directory, "documents/${bad.id}").exists())
    }

    @Test
    fun anArchiveThatHoldsAnotherBookIsRefused() = runBlocking {
        val phone = device("phone")
        val one = phone.add("Un")
        val other = phone.add("Autre")
        phone.sync()
        // The archive of one book under the mark of the other.
        val archive = File(folder.newFolder(), "un.zip")
        phone.data.sync.exportBook(one.id, archive)
        remote.overwrite(remote.bookOf(other.id)!!, archive.readBytes())

        val tablet = device("tablet")
        val report = tablet.sync()
        assertEquals(1, report.failed)
        assertEquals(listOf(one.id), tablet.library().map { it.id })
    }

    @Test
    fun aPassCutByTheNetworkLosesNothingAndTheNextOneCarriesOn() = runBlocking {
        val phone = device("phone")
        phone.add("Premier")
        phone.add("Second")
        var books = 0
        remote.beforeBook = { if (++books == 2) throw RemoteException(RemoteFailure.OFFLINE, "plus de réseau") }
        try {
            phone.sync()
            fail("the pass should have stopped")
        } catch (e: RemoteException) {
            assertEquals(RemoteFailure.OFFLINE, e.failure)
        }
        assertEquals(1, remote.all().count { it.kind == RemoteKind.BOOK })

        remote.beforeBook = null
        val report = phone.sync()
        assertEquals(1, report.sent)
        assertEquals(2, remote.all().count { it.kind == RemoteKind.BOOK })
        assertEquals(2, phone.library().size)
        // The work directory never keeps an archive.
        assertEquals(emptyList<String>(), File(phone.directory, "sync-work").list().orEmpty().toList())
    }

    @Test
    fun aStateFileFromANewerFormatIsLeftAlone() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre", blocks = 20)
        phone.sync()
        val newer = """{"format":99,"title":"Venu du futur","lastBlock":3}"""
        remote.overwrite(remote.stateOf(book.id)!!, newer.toByteArray())

        phone.data.documents.setPosition(book.id, 12)
        val report = phone.sync()
        assertTrue(report.newerVersionSeen)
        assertEquals(newer, remote.text(remote.stateOf(book.id)!!))
        assertEquals("Un livre", phone.data.documents.get(book.id)!!.title)
        assertEquals(12, phone.data.documents.get(book.id)!!.lastBlock)
    }

    @Test
    fun aFileThatNamesADocumentInAWayNoDocumentIsNamedIsLeftAlone() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre")
        phone.sync()
        // Somebody wrote into the folder a book and a state whose "document" would lead out of the app's directories.
        val archive = File(folder.newFolder(), "livre.zip")
        phone.data.sync.exportBook(book.id, archive)
        val hostile = "../../ailleurs"
        remote.create("x", "$hostile.json", RemoteKind.STATE, hostile, """{"title":"Piège"}""".toByteArray())
        remote.upload("x", "piege.zip", hostile, archive)

        val tablet = device("tablet")
        val report = tablet.sync()
        assertEquals(1, report.received)
        assertEquals(0, report.failed)
        assertEquals(listOf(book.id), tablet.library().map { it.id })
        assertFalse(File(tablet.directory, "ailleurs.zip").exists())
        assertFalse(File(tablet.directory.parentFile, "ailleurs.zip").exists())
    }

    @Test
    fun theFolderThisDeviceUsedLastIsToldToTheStoreButNotThatOfAnotherAccount() = runBlocking {
        val phone = device("phone")
        phone.sync()
        phone.sync()
        assertEquals(null, remote.knownFolders[0])
        assertEquals(phone.ledgers.load().folder, remote.knownFolders[1])

        val otherRemote = FakeRemote(io.github.benidrissa.lectio.model.SyncAccount("autre@example.org"))
        Device("phone-again", phone.data, phone.directory, otherRemote) { now }.sync()
        assertEquals(listOf<String?>(null), otherRemote.knownFolders)
    }

    @Test
    fun theProgressNamesTheBookInHand() = runBlocking {
        val phone = device("phone")
        phone.add("Le seul livre")
        val steps = ArrayList<SyncProgress>()
        phone.engine.run(wifiOnly = false) { steps += it }
        assertEquals(SyncStep.PREPARING, steps.first().step)
        assertTrue(steps.any { it.step == SyncStep.SETTINGS })
        assertEquals(SyncProgress(SyncStep.SENDING, 0, 1, "Le seul livre"), steps.last())
    }

    @Test
    fun theBookInDriveCarriesANameThePersonCanRecognise() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Les Misérables : tome 1 / édition « poche »")
        phone.sync()
        assertEquals("Les Misérables tome 1 édition poche (${book.id.take(8)}).lectio.zip", remote.bookOf(book.id)!!.name)
    }

    @Test
    fun anotherAccountStartsFromNothingKnown() = runBlocking {
        val phone = device("phone")
        val book = phone.add("Un livre")
        phone.sync()
        // The person links another account: its folder is empty, and it has never heard of this book.
        val otherRemote = FakeRemote(io.github.benidrissa.lectio.model.SyncAccount("autre@example.org"))
        val sameStorage = Device("phone-again", phone.data, phone.directory, otherRemote) { now }
        val report = sameStorage.sync()
        assertEquals(0, report.removed)
        assertEquals(1, report.sent)
        assertEquals(listOf(book.id), phone.library().map { it.id })
        assertNotNull(otherRemote.bookOf(book.id))
    }
}
