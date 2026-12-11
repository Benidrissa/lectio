package io.github.benidrissa.lectio.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.data.sync.DamagedBookException
import io.github.benidrissa.lectio.data.sync.DocumentState
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.LibraryLayout
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import java.util.Base64
import java.util.BitSet
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** The library as the synchronisation reads and changes it: the state of a document, a book as one archive, the portable settings. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LibrarySyncTest : DataTestBase() {
    private fun archiveFile(name: String = "livre.zip") = File(folder.root, name)

    private fun seen(vararg blocks: Int): String = Base64.getEncoder().encodeToString(BitSet().apply { blocks.forEach { set(it) } }.toByteArray())

    private fun damaged(block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("expected the archive to be refused")
        } catch (_: DamagedBookException) {
            // expected
        }
    }

    @Test
    fun theStateOfADocumentIsWhatThePersonCanChangeAndWhereTheyAre() = runBlocking {
        val article = addDocument("Un article", blocks = 20)
        val untouched = addDocument("Jamais ouvert")
        data.documents.setPosition(article.id, 7)
        data.documents.markSeen(article.id, listOf(0, 1, 7))
        data.documents.rename(article.id, "Un article renommé")
        data.documents.setDocType(article.id, DocType.NARRATIVE)
        data.documents.setLanguage(article.id, "en")
        data.documents.setFinished(article.id, true)

        // Nothing was flushed by hand: the state is read after what the reader still held in memory was written.
        val states = data.sync.states()
        assertEquals(setOf(article.id, untouched.id), states.keys)
        val state = states.getValue(article.id)
        assertEquals("Un article renommé", state.title)
        assertEquals("en", state.language)
        assertEquals("NARRATIVE", state.docTypeOverride)
        assertEquals(clock.now, state.finishedAt)
        assertEquals(clock.now, state.lastOpenedAt)
        assertEquals(7, state.lastBlock)
        assertEquals(seen(0, 1, 7), state.seen)
        assertFalse(state.deleted)

        assertEquals(DocumentState(title = "Jamais ouvert", language = "fr"), states.getValue(untouched.id))
    }

    @Test
    fun aBookTravelsAsOneArchiveAndArrivesWhole() = runBlocking {
        val book = addDocument("Article « important »", blocks = 12, withImages = true, withOriginal = true)
        data.documents.setPosition(book.id, 5)
        data.documents.markSeen(book.id, listOf(0, 1, 2))
        val archive = archiveFile()
        data.sync.exportBook(book.id, archive)

        // The row first, then the files of the document's directory and nothing else.
        val names = ZipFile(archive).use { zip -> zip.entries().toList().map { it.name } }
        assertEquals("book.json", names.first())
        assertEquals(
            setOf("book.json", "files/content.json", "files/cover.jpg", "files/original.pdf", "files/images/pic1.png", "files/images/cover.jpg", "files/images/sub/deep.png"),
            names.toSet(),
        )

        val (other, otherRoot) = anotherPhone()
        assertTrue(other.sync.importBook(book.id, archive, data.sync.states().getValue(book.id)))
        val here = data.documents.get(book.id)!!
        val there = other.documents.get(book.id)!!
        assertEquals(here.copy(coverPath = null, originalPath = null), there.copy(coverPath = null, originalPath = null))
        assertEquals(data.documents.content(book.id), other.documents.content(book.id))
        assertEquals(setOf(0, 1, 2), other.documents.seenBlocks(book.id))
        for (relative in listOf("content.json", "cover.jpg", "original.pdf", "images/sub/deep.png")) {
            assertArrayEquals(relative, File(documentDirectory(book.id), relative).readBytes(), File(documentDirectory(book.id, otherRoot), relative).readBytes())
        }
        // Nothing is left of the unpacking.
        assertEquals(emptyList<String>(), File(otherRoot, "backup-staging").list().orEmpty().toList())
    }

    @Test
    fun aBookSentWithACoverThePersonChoseArrivesWithIt() = runBlocking {
        val book = addDocument("Un manuel", blocks = 8, withImages = true, withOriginal = true)
        val picked = folder.newFile("picked.jpg").apply { writeBytes(byteArrayOf(4, 4, 4, 4)) }
        assertTrue(data.documents.setCover(book.id, picked))
        val archive = archiveFile()
        data.sync.exportBook(book.id, archive)

        val (other, _) = anotherPhone()
        assertTrue(other.sync.importBook(book.id, archive, data.sync.states().getValue(book.id)))
        val there = other.documents.get(book.id)!!
        assertTrue(there.coverChosen)
        assertArrayEquals(byteArrayOf(4, 4, 4, 4), File(there.coverPath!!).readBytes())
        // The cover of the import came along, so that it can be put back there too.
        other.documents.resetCover(book.id)
        val back = other.documents.get(book.id)!!
        assertFalse(back.coverChosen)
        assertArrayEquals(byteArrayOf(9, 8, 7), File(back.coverPath!!).readBytes())
    }

    @Test
    fun aChosenCoverThatIsGoneWhenItIsToBePackedIsLeftOutAndAnyOtherMissingFileIsAFailure() {
        val directory = folder.newFolder("a-emballer")
        File(directory, "content.json").writeBytes(byteArrayOf(1, 2, 3))
        // There a moment ago when the directory was listed, gone now: the cover the person has just replaced.
        assertNull(DocumentFiles.openToPack(File(directory, "cover.u1a2"), "cover.u1a2"))
        // A file that is there is opened, whatever it is.
        assertArrayEquals(byteArrayOf(1, 2, 3), DocumentFiles.openToPack(File(directory, "content.json"), "content.json")!!.use { it.readBytes() })
        // The cover of the import, the text, a picture: their absence is the document being deleted, and stops the packing.
        for (relative in listOf("cover.jpg", "content.json.absent", "images/pic1.png", "original.pdf")) {
            try {
                DocumentFiles.openToPack(File(directory, "absent-$relative".replace('/', '-')), relative)
                fail("$relative should not be skipped")
            } catch (expected: java.io.FileNotFoundException) {
                // as it must
            }
        }
    }

    @Test
    fun aBookThatArrivesWithARowNamingACoverItDoesNotHaveTakesTheCoverOfTheImport() = runBlocking {
        val book = addDocument("Un manuel", blocks = 8, withImages = true, withOriginal = true)
        val picked = folder.newFile("picked.jpg").apply { writeBytes(byteArrayOf(4, 4, 4, 4)) }
        assertTrue(data.documents.setCover(book.id, picked))
        // What a cover changed during the packing leaves on the other side: a row that names a cover the archive does not hold.
        File(data.documents.get(book.id)!!.coverPath!!).delete()
        val archive = archiveFile()
        data.sync.exportBook(book.id, archive)

        val (other, _) = anotherPhone()
        assertTrue(other.sync.importBook(book.id, archive, data.sync.states().getValue(book.id)))
        val there = other.documents.get(book.id)!!
        assertFalse(there.coverChosen)
        assertArrayEquals("not without a cover: the one of the import", byteArrayOf(9, 8, 7), File(there.coverPath!!).readBytes())
    }

    @Test
    fun theCoverKeptForADocumentThatArrivesIsTheOneItsRowNamesOrElseTheOneOfTheImport() {
        val directory = folder.newFolder("arrivee")
        File(directory, "cover.png").writeBytes(byteArrayOf(1))
        File(directory, "cover.u1a2").writeBytes(byteArrayOf(2))
        assertEquals("cover.u1a2", DocumentFiles.coverIn(directory, "cover.u1a2"))
        assertEquals("cover.png", DocumentFiles.coverIn(directory, "cover.png"))
        // Named and not there, or named in a way no cover is: the cover of the import.
        assertEquals("cover.png", DocumentFiles.coverIn(directory, "cover.u9z9"))
        assertEquals("cover.png", DocumentFiles.coverIn(directory, "../ailleurs.jpg"))
        // A row that names no cover keeps none, whatever lies in the directory.
        assertNull(DocumentFiles.coverIn(directory, null))
        // Nothing to fall back on.
        assertNull(DocumentFiles.coverIn(folder.newFolder("vide"), "cover.jpg"))
    }

    @Test
    fun aBookArrivesInTheStateItIsGivenNotTheOneOfItsArchive() = runBlocking {
        val book = addDocument("Titre de l'archive", blocks = 10)
        val archive = archiveFile()
        data.sync.exportBook(book.id, archive)

        val (other, _) = anotherPhone()
        val state = DocumentState(title = "Titre d'aujourd'hui", language = "en", docTypeOverride = "NARRATIVE", finishedAt = 42, lastOpenedAt = 99, lastBlock = 500, seen = seen(1, 3, 400))
        assertTrue(other.sync.importBook(book.id, archive, state))
        val there = other.documents.get(book.id)!!
        assertEquals("Titre d'aujourd'hui", there.title)
        assertEquals("en", there.language)
        assertEquals(DocType.NARRATIVE, there.docType)
        assertEquals(42L, there.finishedAt)
        assertEquals(99L, there.lastOpenedAt)
        // A position and blocks beyond the end of the book are brought back inside it.
        assertEquals(9, there.lastBlock)
        assertEquals(1f, there.progress, 0.0001f)
        assertEquals(setOf(1, 3), other.documents.seenBlocks(book.id))
        assertEquals(0.2f, there.coverage, 0.0001f)
    }

    @Test
    fun aBookTheLibraryAlreadyHasIsNotAddedTwice() = runBlocking {
        val book = addDocument("Un livre")
        val archive = archiveFile()
        data.sync.exportBook(book.id, archive)
        data.documents.setPosition(book.id, 4)

        assertFalse(data.sync.importBook(book.id, archive, DocumentState(title = "Autre titre")))
        assertEquals("Un livre", data.documents.get(book.id)!!.title)
        assertEquals(4, data.documents.get(book.id)!!.lastBlock)
        assertEquals(1, data.documents.observeAll().first().size)
    }

    @Test
    fun whatIsNotAWholeBookOfThatIdIsRefusedAndLeavesNothing() = runBlocking {
        val book = addDocument("Un livre")
        val archive = archiveFile()
        data.sync.exportBook(book.id, archive)
        val (other, otherRoot) = anotherPhone()
        val state = DocumentState(title = "Un livre")

        // Not an archive at all.
        val garbage = archiveFile("faux.zip").apply { writeText("ceci n'est pas une archive") }
        damaged { other.sync.importBook(book.id, garbage, state) }
        // The archive of another book.
        damaged { other.sync.importBook("00000000-0000-4000-8000-000000000000", archive, state) }
        // An id that could lead out of the documents directory.
        damaged { other.sync.importBook("../ailleurs", archive, state) }
        // A book without its text.
        val empty = archiveFile("vide.zip")
        ZipFile(archive).use { source ->
            ZipOutputStream(empty.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("book.json"))
                zip.write(source.getInputStream(source.getEntry("book.json")).readBytes())
                zip.closeEntry()
            }
        }
        damaged { other.sync.importBook(book.id, empty, state) }
        // Cut short.
        val cut = archiveFile("coupe.zip").apply { writeBytes(archive.readBytes().copyOf((archive.length() / 2).toInt())) }
        damaged { other.sync.importBook(book.id, cut, state) }

        assertEquals(emptyList<Any>(), other.documents.observeAll().first())
        assertEquals(emptyList<String>(), File(otherRoot, "documents").list().orEmpty().toList())
        assertEquals(emptyList<String>(), File(otherRoot, "backup-staging").list().orEmpty().toList())
    }

    @Test
    fun namesThatAreNotFilesOfADocumentAreNeverWritten() = runBlocking {
        val book = addDocument("Un livre")
        val archive = archiveFile()
        data.sync.exportBook(book.id, archive)
        // The same book, with entries that try to land elsewhere.
        val hostile = archiveFile("hostile.zip")
        ZipFile(archive).use { source ->
            ZipOutputStream(hostile.outputStream()).use { zip ->
                for (entry in source.entries()) {
                    zip.putNextEntry(ZipEntry(entry.name))
                    zip.write(source.getInputStream(entry).readBytes())
                    zip.closeEntry()
                }
                for (name in listOf("files/../../evade.txt", "files/images/../../evade.txt", "files/autre.exe", "ailleurs/content.json", "/absolu.txt")) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write("hostile".toByteArray())
                    zip.closeEntry()
                }
            }
        }
        val (other, otherRoot) = anotherPhone()
        assertTrue(other.sync.importBook(book.id, hostile, DocumentState(title = "Un livre")))
        val written = otherRoot.walkTopDown().filter { it.isFile }.map { it.name }.toSet()
        assertFalse(written.toString(), "evade.txt" in written || "autre.exe" in written || "absolu.txt" in written)
        assertFalse(File(folder.root, "evade.txt").exists())
        assertEquals(listOf("content.json"), documentDirectory(book.id, otherRoot).list().orEmpty().toList())
    }

    @Test
    fun aStateFromAnotherDeviceNeverUndoesWhatWasReadHere() = runBlocking {
        val book = addDocument("Un livre", blocks = 40)
        data.documents.setPosition(book.id, 10)
        val seenHere = data.sync.states().getValue(book.id)
        // Since the state was read, the person read on, on this device.
        clock.advance(1_000)
        data.documents.setPosition(book.id, 30)
        data.documents.markSeen(book.id, listOf(29, 30))
        val openedHere = clock.now

        // What comes from elsewhere was worked out before that: its title and the rest are taken, its position is not, and the
        // blocks seen are added.
        data.sync.applyState(book.id, DocumentState(title = "Renommé ailleurs", language = "en", lastOpenedAt = openedHere + 5_000, lastBlock = 3, seen = seen(1, 2)), seenHere)
        val info = data.documents.get(book.id)!!
        assertEquals("Renommé ailleurs", info.title)
        assertEquals("en", info.language)
        assertEquals(30, info.lastBlock)
        assertEquals(openedHere, info.lastOpenedAt)
        assertEquals(setOf(1, 2, 29, 30), data.documents.seenBlocks(book.id))
        assertEquals(4 / 40f, info.coverage, 0.0001f)
        // The reader, still open, carries on from what is now stored.
        data.documents.markSeen(book.id, listOf(36))
        assertEquals(setOf(1, 2, 29, 30, 36), data.documents.seenBlocks(book.id))
    }

    @Test
    fun aPositionThatOnlyAnotherDeviceMovedIsTakenEvenWhenThisOneOpenedTheBookLater() = runBlocking {
        val book = addDocument("Un livre", blocks = 40)
        data.documents.setPosition(book.id, 3)
        val openedHere = clock.now
        val seenHere = data.sync.states().getValue(book.id)

        // The merge chose the other device's position, moved at an earlier time than this device's last opening.
        data.sync.applyState(book.id, seenHere.copy(lastBlock = 35, lastOpenedAt = openedHere - 60_000), seenHere)
        var info = data.documents.get(book.id)!!
        assertEquals(35, info.lastBlock)
        assertEquals(35 / 39f, info.progress, 0.0001f)
        // The book was last opened at the later of the two times: the library keeps its order.
        assertEquals(openedHere, info.lastOpenedAt)

        // Two positions of the very same moment: the one the merge chose is taken, so that two devices end up alike.
        val again = data.sync.states().getValue(book.id)
        data.sync.applyState(book.id, again.copy(lastBlock = 12), again)
        info = data.documents.get(book.id)!!
        assertEquals(12, info.lastBlock)
        assertEquals(openedHere, info.lastOpenedAt)

        // A position beyond the end of the book is brought back inside it.
        data.sync.applyState(book.id, again.copy(lastBlock = 900, lastOpenedAt = openedHere + 1), data.sync.states().getValue(book.id))
        assertEquals(39, data.documents.get(book.id)!!.lastBlock)
    }

    @Test
    fun aTitleOfUnreasonableLengthFromTheFolderIsCut() = runBlocking {
        val book = addDocument("Un livre")
        val seenHere = data.sync.states().getValue(book.id)
        data.sync.applyState(book.id, seenHere.copy(title = "T".repeat(3_000_000), language = "x".repeat(5_000), docTypeOverride = "y".repeat(5_000)), seenHere)
        val state = data.sync.states().getValue(book.id)
        assertEquals(10_000, state.title.length)
        assertEquals(40, state.language.length)
        assertEquals(40, state.docTypeOverride!!.length)
        // The library can still be listed.
        assertEquals(1, data.documents.observeAll().first().size)

        // The same for a book that arrives.
        val archive = archiveFile()
        data.sync.exportBook(book.id, archive)
        val (other, _) = anotherPhone()
        assertTrue(other.sync.importBook(book.id, archive, DocumentState(title = "T".repeat(3_000_000))))
        assertEquals(10_000, other.documents.get(book.id)!!.title.length)

        // A title that is merely long is a title: it is taken whole.
        val long = "Un titre vraiment très long, comme en portent certains rapports. ".repeat(20).trim()
        val again = data.sync.states().getValue(book.id)
        data.sync.applyState(book.id, again.copy(title = long), again)
        assertEquals(long, data.documents.get(book.id)!!.title)
    }

    @Test
    fun aBookWhoseTextIsGoneIsNeverPackedWithoutIt() = runBlocking {
        val book = addDocument("Un livre", withImages = true)
        // The text vanished (the document is being deleted) and the row and the pictures are still there.
        File(documentDirectory(book.id), "content.json").delete()
        val archive = archiveFile()
        try {
            data.sync.exportBook(book.id, archive)
            fail("an archive without its text must not be written")
        } catch (_: NoSuchElementException) {
            // expected
        }
        assertFalse(archive.exists())
    }

    @Test
    fun whatThePersonChangedSinceTheStateWasReadIsKeptFieldByField() = runBlocking {
        val book = addDocument("Titre lu", blocks = 20)
        val seenHere = data.sync.states().getValue(book.id)
        // Since then, on this device: a new title and "finished". The language and the type were not touched.
        data.documents.rename(book.id, "Titre changé depuis")
        data.documents.setFinished(book.id, true)
        val finishedHere = data.documents.get(book.id)!!.finishedAt

        // What comes from another device was worked out from the old title, and wants "not finished", English and a type.
        data.sync.applyState(book.id, DocumentState(title = "Titre d'ailleurs", language = "en", docTypeOverride = "NARRATIVE", finishedAt = null), seenHere)
        val info = data.documents.get(book.id)!!
        assertEquals("Titre changé depuis", info.title)
        assertEquals(finishedHere, info.finishedAt)
        assertEquals("en", info.language)
        assertEquals(DocType.NARRATIVE, info.docType)
        // What was kept is still a change of this device: the state says so, and the next synchronisation sends it.
        assertEquals("Titre changé depuis", data.sync.states().getValue(book.id).title)
    }

    @Test
    fun blocksSeenWhileAStateIsBeingAppliedAreNotLost() = runBlocking {
        val book = addDocument("Un livre", blocks = 30)
        val seenHere = data.sync.states().getValue(book.id)
        // The reader has blocks that are still only in memory when the state arrives.
        data.documents.markSeen(book.id, listOf(4, 5))
        data.sync.applyState(book.id, DocumentState(title = "Un livre", language = "fr", seen = seen(9)), seenHere)
        data.documents.markSeen(book.id, listOf(6))
        assertEquals(setOf(4, 5, 6, 9), data.documents.seenBlocks(book.id))
        assertEquals(4 / 30f, data.documents.get(book.id)!!.coverage, 0.0001f)
    }

    @Test
    fun aRenameFromAnotherDeviceReachesTheReviewCardsToo() = runBlocking {
        val book = addDocument("Ancien titre")
        data.questionStore.insert(listOf(question(book.id)))
        data.reviews.createForDocument(book.id, clock.now)
        val seenHere = data.sync.states().getValue(book.id)
        data.sync.applyState(book.id, DocumentState(title = "Nouveau titre", language = "fr"), seenHere)
        assertEquals("Nouveau titre", data.reviews.observeAll().first().single().documentTitle)
        // The cards and their history are not touched by a state.
        data.reviews.review(data.reviews.observeAll().first().single().id, ReviewGrade.GOOD, clock.now)
        data.sync.applyState(book.id, DocumentState(title = "Nouveau titre", language = "fr"), data.sync.states().getValue(book.id))
        assertEquals(1, data.reviews.observeAll().first().single().reviews)
    }

    @Test
    fun aStateForADocumentThatIsGoneChangesNothing() = runBlocking {
        data.sync.applyState("00000000-0000-4000-8000-000000000000", DocumentState(title = "Fantôme"), DocumentState(title = "Fantôme"))
        assertEquals(emptyMap<String, DocumentState>(), data.sync.states())
    }

    @Test
    fun anArchiveThatCannotBeUnpackedOrThatSwellsIsRefusedAsOneDamagedBook() = runBlocking {
        val book = addDocument("Un livre")
        val archive = archiveFile()
        data.sync.exportBook(book.id, archive)
        val (other, otherRoot) = anotherPhone()
        val state = DocumentState(title = "Un livre")

        fun rebuilt(name: String, extra: (ZipOutputStream) -> Unit): File {
            val target = archiveFile(name)
            ZipFile(archive).use { source ->
                ZipOutputStream(target.outputStream()).use { zip ->
                    for (entry in source.entries()) {
                        zip.putNextEntry(ZipEntry(entry.name))
                        zip.write(source.getInputStream(entry).readBytes())
                        zip.closeEntry()
                    }
                    extra(zip)
                }
            }
            return target
        }

        // Two entries that cannot both exist: a file, and a file inside that file.
        val twisted =
            rebuilt("tordu.zip") { zip ->
                for (name in listOf("files/images/a", "files/images/a/b")) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(byteArrayOf(1, 2, 3))
                    zip.closeEntry()
                }
            }
        damaged { other.sync.importBook(book.id, twisted, state) }

        // A few kilobytes that unpack to tens of megabytes: not a book.
        val bomb =
            rebuilt("gonfle.zip") { zip ->
                zip.putNextEntry(ZipEntry("files/images/vide.bin"))
                val zeros = ByteArray(1024 * 1024)
                repeat(48) { zip.write(zeros) }
                zip.closeEntry()
            }
        assertTrue(bomb.length() < 200_000)
        damaged { other.sync.importBook(book.id, bomb, state) }

        assertEquals(emptyList<Any>(), other.documents.observeAll().first())
        assertEquals(emptyList<String>(), File(otherRoot, "documents").list().orEmpty().toList())
        assertEquals(emptyList<String>(), File(otherRoot, "backup-staging").list().orEmpty().toList())
    }

    @Test
    fun deletingThroughTheSynchronisationRemovesEverythingOfTheDocument() = runBlocking {
        val book = addDocument("Un livre", withImages = true)
        data.questionStore.insert(listOf(question(book.id)))
        data.reviews.createForDocument(book.id, clock.now)
        data.sync.delete(book.id)
        assertNull(data.documents.get(book.id))
        assertFalse(documentDirectory(book.id).exists())
        assertEquals(emptyList<Any>(), data.reviews.observeAll().first())
        assertFalse(data.sync.hasFiles(book.id))
    }

    @Test
    fun theSettingsThatTravelLeaveOutWhatBelongsToOneDevice() = runBlocking {
        data.settings.update {
            it.copy(
                theme = ThemeMode.SEPIA,
                wordsPerMinute = 300,
                onboardingDone = true,
                selectedVoices = mapOf("fr" to "voix"),
                validatedVoices = setOf("voix"),
                hintsSeen = setOf(AppSettings.HINT_TRANSLATION_NOTE, AppSettings.HINT_READER_ZOOM),
                keySentences = it.keySentences.copy(auto = true),
                libraryLayout = LibraryLayout.LIST,
                coverLookup = true,
            )
        }
        val portable = data.sync.portableSettings()
        assertEquals(ThemeMode.SEPIA, portable.theme)
        assertEquals(300, portable.wordsPerMinute)
        assertFalse(portable.onboardingDone)
        assertEquals(emptyMap<String, String>(), portable.selectedVoices)
        assertEquals(emptySet<String>(), portable.validatedVoices)
        assertEquals(emptySet<String>(), portable.hintsSeen)
        assertFalse(portable.keySentences.auto)
        assertEquals(LibraryLayout.GRID, portable.libraryLayout)
        assertFalse("the search for covers at each import is turned on device by device", portable.coverLookup)

        // What comes back keeps this device's own, and is kept inside the range each screen offers.
        val merged = portable.copy(theme = ThemeMode.DARK, audioSpeed = 9f, libraryLayout = LibraryLayout.GRID)
        // What is given back is what this device now holds of what travels: the speed is the one its screen can show.
        val held = data.sync.applyPortableSettings(portable, merged)!!
        assertEquals(ThemeMode.DARK, held.theme)
        assertEquals(2f, held.audioSpeed, 0.0001f)
        assertEquals(emptyMap<String, String>(), held.selectedVoices)
        assertEquals(held, data.sync.portableSettings())
        val now = data.settings.current()
        assertEquals(ThemeMode.DARK, now.theme)
        assertEquals(2f, now.audioSpeed, 0.0001f)
        assertTrue(now.onboardingDone)
        assertEquals(mapOf("fr" to "voix"), now.selectedVoices)
        assertEquals(setOf("voix"), now.validatedVoices)
        assertEquals(setOf(AppSettings.HINT_TRANSLATION_NOTE, AppSettings.HINT_READER_ZOOM), now.hintsSeen)
        assertTrue(now.keySentences.auto)
        // The library stays laid out the way it was chosen on this device.
        assertEquals(LibraryLayout.LIST, now.libraryLayout)
        assertTrue(now.coverLookup)
    }

    @Test
    fun settingsThePersonChangedMeanwhileAreNotOverwritten() = runBlocking {
        val read = data.sync.portableSettings()
        // The person changes a setting while the synchronisation talks to the Drive.
        data.settings.update { it.copy(wordsPerMinute = 410) }
        assertNull(data.sync.applyPortableSettings(read, read.copy(theme = ThemeMode.DARK)))
        assertEquals(410, data.settings.current().wordsPerMinute)
        assertEquals(ThemeMode.SYSTEM, data.settings.current().theme)
        // A change of what belongs to the device alone is no reason to wait.
        val again = data.sync.portableSettings()
        data.settings.update { it.copy(selectedVoices = mapOf("fr" to "autre")) }
        assertNotNull(data.sync.applyPortableSettings(again, again.copy(theme = ThemeMode.DARK)))
        assertEquals(ThemeMode.DARK, data.settings.current().theme)
        assertNotNull(data.settings.current().selectedVoices["fr"])
    }

    @Test
    fun translatingOnThePhoneOnlyNeverTravelsAndIsNeverUndoneFromElsewhere() = runBlocking {
        data.settings.update { it.copy(translation = it.translation.copy(phoneOnly = true, readAhead = false)) }
        val portable = data.sync.portableSettings()
        assertFalse(portable.translation.phoneOnly)
        assertFalse(portable.translation.readAhead)
        // Another device, where it is off, sends its translation settings: the choice made here stays.
        data.sync.applyPortableSettings(portable, portable.copy(translation = portable.translation.copy(phoneOnly = false, readAhead = true)))
        assertTrue(data.settings.current().translation.phoneOnly)
        assertTrue(data.settings.current().translation.readAhead)
    }
}
