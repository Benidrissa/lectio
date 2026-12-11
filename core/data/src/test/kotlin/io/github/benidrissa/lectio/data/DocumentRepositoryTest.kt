package io.github.benidrissa.lectio.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.data.backup.BackupLayout
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.SessionRating
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DocumentRepositoryTest : DataTestBase() {
    @Test
    fun addStoresContentPicturesCoverAndOriginalAndShowsInTheLibrary() = runBlocking {
        val draft = newDocument(title = "  Survoler un texte ", blocks = 12, withImages = true, withOriginal = true)
        val imagesSource = draft.imagesDir!!
        val originalSource = draft.original!!
        clock.now = 5_000L

        val info = data.documents.add(draft)

        assertEquals(info.id, UUID.fromString(info.id).toString())
        assertEquals("Survoler un texte", info.title)
        assertEquals("Marie Curie", info.author)
        assertEquals(DocType.SCIENTIFIC_ARTICLE, info.docType)
        assertEquals(info.detectedType, info.docType)
        assertEquals(draft.stats, info.stats)
        assertEquals(12, info.pageCount ?: 12)
        assertEquals(5_000L, info.addedAt)
        assertNull(info.lastOpenedAt)
        assertEquals(0f, info.progress, 0f)
        assertEquals(0f, info.coverage, 0f)

        // The text round-trips exactly, accents included.
        assertEquals(draft.content, data.documents.content(info.id))
        assertEquals(draft.content, DocumentFiles(root, File(context.cacheDir, "audio")).readContent(info.id)) // the file on disk, not the cache

        // Pictures and the original were moved, not copied.
        assertFalse(imagesSource.exists())
        assertFalse(originalSource.exists())
        val directory = documentDirectory(info.id)
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5), directory.resolve("images/pic1.png").readBytes().toList())
        assertEquals(listOf<Byte>(6, 6, 6), directory.resolve("images/sub/deep.png").readBytes().toList())
        assertEquals("%PDF-1.4 fake original", File(info.originalPath!!).readText())
        assertEquals(directory.resolve("original.pdf").absolutePath, info.originalPath)
        assertEquals(directory.resolve("cover.jpg").absolutePath, info.coverPath)
        assertEquals(listOf<Byte>(9, 8, 7), File(info.coverPath!!).readBytes().toList())

        // imagePath understands both spellings of a picture name.
        assertEquals(directory.resolve("images/pic1.png").absolutePath, data.documents.imagePath(info.id, "pic1.png"))
        assertEquals(directory.resolve("images/pic1.png").absolutePath, data.documents.imagePath(info.id, "images/pic1.png"))

        assertEquals(listOf(info), data.documents.observeAll().first())
        assertEquals(info, data.documents.observe(info.id).first())
        assertEquals(info, data.documents.get(info.id))
        assertNull(data.documents.get("absent"))
        assertNull(data.documents.observe("absent").first())
    }

    @Test
    fun aChosenCoverReplacesTheOneOfTheImportWhichCanBePutBack() = runBlocking {
        val info = data.documents.add(newDocument(withImages = true, withOriginal = true))
        val directory = documentDirectory(info.id)
        fun covers() = directory.listFiles().orEmpty().map { it.name }.filter { it.startsWith("cover") }.sorted()
        val picked = folder.newFile("picked.jpg").apply { writeBytes(byteArrayOf(4, 4, 4, 4)) }
        assertFalse(info.coverChosen)

        assertTrue(data.documents.setCover(info.id, picked))
        val chosen = data.documents.get(info.id)!!
        assertTrue(chosen.coverChosen)
        assertEquals(listOf<Byte>(4, 4, 4, 4), File(chosen.coverPath!!).readBytes().toList())
        assertTrue("the caller keeps its own file", picked.isFile)
        // Another path: the screens know a cover by its path, and that is how they see it changed.
        assertFalse(info.coverPath == chosen.coverPath)
        // A name that a backup and the synchronisation carry.
        assertTrue(BackupLayout.COVER.matches(File(chosen.coverPath!!).name))
        assertTrue(BackupLayout.isDocumentFile(File(chosen.coverPath!!).name))
        // The cover of the import is kept beside it.
        assertEquals(listOf<Byte>(9, 8, 7), directory.resolve("cover.jpg").readBytes().toList())
        assertEquals(2, covers().size)
        // Whoever watches the library is told.
        assertEquals(chosen, data.documents.observeAll().first().single())
        assertEquals(chosen, data.documents.observe(info.id).first())

        // A second choice takes another name and removes the first.
        picked.writeBytes(byteArrayOf(5, 5))
        assertTrue(data.documents.setCover(info.id, picked))
        val again = data.documents.get(info.id)!!
        assertFalse(chosen.coverPath == again.coverPath)
        assertFalse(File(chosen.coverPath!!).exists())
        assertEquals(listOf<Byte>(5, 5), File(again.coverPath!!).readBytes().toList())
        assertEquals(2, covers().size)

        // Back to the cover of the import.
        data.documents.resetCover(info.id)
        val back = data.documents.get(info.id)!!
        assertEquals(info.coverPath, back.coverPath)
        assertFalse(back.coverChosen)
        assertEquals(listOf("cover.jpg"), covers())

        // A cover chosen after that never takes a name that was used: a screen would show the picture it remembers under it.
        assertTrue(data.documents.setCover(info.id, picked))
        val last = data.documents.get(info.id)!!.coverPath
        assertFalse(last == chosen.coverPath || last == again.coverPath)
        // Putting the cover of the import back twice changes nothing more.
        data.documents.resetCover(info.id)
        data.documents.resetCover(info.id)
        assertEquals(info.coverPath, data.documents.get(info.id)!!.coverPath)
    }

    @Test
    fun aDocumentWithoutACoverCanBeGivenOneAndLoseItAgain() = runBlocking {
        val info = addDocument()
        assertNull(info.coverPath)
        val picked = folder.newFile("picked.png").apply { writeBytes(byteArrayOf(1, 1)) }
        assertTrue(data.documents.setCover(info.id, picked))
        val chosen = data.documents.get(info.id)!!
        assertTrue(chosen.coverChosen)
        assertEquals(listOf<Byte>(1, 1), File(chosen.coverPath!!).readBytes().toList())

        data.documents.resetCover(info.id)
        val back = data.documents.get(info.id)!!
        assertNull(back.coverPath)
        assertFalse(back.coverChosen)
        assertFalse(File(chosen.coverPath!!).exists())
    }

    @Test
    fun noCoverIsSetOnADocumentThatIsGoneNorFromAFileThatIsNotThere() = runBlocking {
        val picked = folder.newFile("picked.jpg").apply { writeBytes(byteArrayOf(4)) }
        assertFalse(data.documents.setCover("absent", picked))
        assertFalse(documentDirectory("absent").exists())
        data.documents.resetCover("absent")

        val info = addDocument()
        assertFalse(data.documents.setCover(info.id, File(folder.root, "nothing.jpg")))
        assertNull(data.documents.get(info.id)!!.coverPath)

        data.documents.delete(info.id)
        assertFalse(data.documents.setCover(info.id, picked))
        assertFalse("the directory of a deleted document is not brought back", documentDirectory(info.id).exists())
    }

    @Test
    fun addWithoutPicturesOrOriginalWorks() = runBlocking {
        val info = addDocument()
        assertNull(info.coverPath)
        assertNull(info.originalPath)
        assertEquals(sampleContent(10), data.documents.content(info.id))
    }

    @Test
    fun theWarningsAndTheTitleFallbackAreKept() = runBlocking {
        val draft = newDocument(title = "   ").copy(warnings = setOf(ImportWarning.OCR_USED, ImportWarning.TRUNCATED), author = " ")
        val info = data.documents.add(draft)
        assertEquals("Document sans titre", info.title)
        assertNull(info.author)
        assertEquals(setOf(ImportWarning.OCR_USED, ImportWarning.TRUNCATED), data.documents.get(info.id)!!.warnings)
    }

    @Test
    fun aFailedAddLeavesNothingBehind() = runBlocking {
        val draft = newDocument(withImages = true, withOriginal = true)
        data.documentsImpl.beforeInsert = { throw IOException("disk full") }

        try {
            data.documents.add(draft)
            fail("The add should have failed")
        } catch (expected: IOException) {
            assertEquals("disk full", expected.message)
        }

        assertEquals(emptyList<Any>(), data.documents.observeAll().first())
        assertTrue(File(root, "documents").listFiles().orEmpty().isEmpty())

        // And the storage still works afterwards.
        data.documentsImpl.beforeInsert = null
        assertNotNull(data.documents.add(newDocument()))
    }

    @Test
    fun moveFallsBackToCopyAndDeleteAcrossFileSystems() {
        val source = folder.newFolder("src").apply {
            resolve("a/b").mkdirs()
            resolve("a/b/file.txt").writeText("bonjour")
            resolve("top.txt").writeText("haut")
        }
        val target = File(folder.root, "dst/images")
        // A rename that always refuses, as between two file systems.
        val files = DocumentFiles(folder.newFolder("root"), folder.newFolder("audio"), rename = { _, _ -> false })

        files.move(source, target)

        assertFalse(source.exists())
        assertEquals("bonjour", target.resolve("a/b/file.txt").readText())
        assertEquals("haut", target.resolve("top.txt").readText())

        val single = folder.newFile("single.pdf").apply { writeText("pdf") }
        files.move(single, File(folder.root, "dst/original.pdf"))
        assertFalse(single.exists())
        assertEquals("pdf", File(folder.root, "dst/original.pdf").readText())
    }

    @Test
    fun contentIsCachedAndAMissingOrBrokenDocumentThrowsNoSuchElement() = runBlocking {
        val info = addDocument()
        val first = data.documents.content(info.id)
        assertSame(first, data.documents.content(info.id))

        // Several callers at once (reader, voice, question generator) get the same decoded object.
        val results = coroutineScope { (1..8).map { async { data.documents.content(info.id) } }.awaitAll() }
        results.forEach { assertSame(first, it) }

        try {
            data.documents.content("does-not-exist")
            fail("A missing document must throw")
        } catch (expected: NoSuchElementException) {
            // contract
        }

        val broken = addDocument("Cassé")
        documentDirectory(broken.id).resolve("content.json").writeText("{ not json")
        try {
            data.documents.content(broken.id)
            fail("Damaged content must throw NoSuchElementException, like a missing document")
        } catch (expected: NoSuchElementException) {
            assertNotNull(expected.cause)
        }
    }

    @Test
    fun aLargeDocumentRoundTrips() = runBlocking {
        val content = sampleContent(blocks = 30_000)
        val info = data.documents.add(newDocument(content = content))
        assertEquals(30_000, data.documents.content(info.id).blocks.size)
        assertEquals(content.blocks.last(), data.documents.content(info.id).blocks.last())
    }

    @Test
    fun positionStampsTheOpeningTimeAndComputesProgress() = runBlocking {
        val info = addDocument(blocks = 10)
        clock.now = 50_000L

        data.documents.setPosition(info.id, 4)
        val after = data.documents.get(info.id)!!

        assertEquals(4, after.lastBlock)
        assertEquals(4f / 9f, after.progress, 0.0001f)
        assertEquals(50_000L, after.lastOpenedAt)

        // Out-of-range positions are brought back into the document.
        data.documents.setPosition(info.id, 500)
        assertEquals(9, data.documents.get(info.id)!!.lastBlock)
        assertEquals(1f, data.documents.get(info.id)!!.progress, 0f)
        data.documents.setPosition(info.id, -3)
        assertEquals(0, data.documents.get(info.id)!!.lastBlock)
        assertEquals(0f, data.documents.get(info.id)!!.progress, 0f)

        // Unknown documents are ignored quietly.
        data.documents.setPosition("absent", 3)
        data.documents.markSeen("absent", listOf(1))
        assertEquals(emptySet<Int>(), data.documents.seenBlocks("absent"))
    }

    @Test
    fun aNewCollectorAlwaysStartsFromTheLatestReadingState() = runBlocking {
        val info = addDocument(blocks = 10)
        data.documents.setPosition(info.id, 6)
        data.documents.markSeen(info.id, listOf(1, 2))

        // No wait and no flush: collecting itself writes what is pending first.
        val single = data.documents.observe(info.id).first()!!
        assertEquals(6, single.lastBlock)
        assertEquals(0.2f, single.coverage, 0.0001f)
        data.documents.setPosition(info.id, 8)
        assertEquals(8, data.documents.observeAll().first().single().lastBlock)
    }

    @Test
    fun markSeenKeepsACompactSetAndComputesCoverage() = runBlocking {
        val info = addDocument(blocks = 10)

        data.documents.markSeen(info.id, listOf(0, 1, 2, 2, 99, -1))
        assertEquals(setOf(0, 1, 2), data.documents.seenBlocks(info.id))
        assertEquals(0.3f, data.documents.get(info.id)!!.coverage, 0.0001f)

        data.documents.markSeen(info.id, setOf(2, 3))
        data.documents.markSeen(info.id, emptyList())
        assertEquals(setOf(0, 1, 2, 3), data.documents.seenBlocks(info.id))
        assertEquals(0.4f, data.documents.get(info.id)!!.coverage, 0.0001f)

        val seen = data.documents.seenBlocks(info.id)
        assertTrue(3 in seen)
        assertFalse(4 in seen)
        assertEquals(4, seen.size)

        data.documents.markSeen(info.id, (0..9).toList())
        assertEquals(1f, data.documents.get(info.id)!!.coverage, 0f)
    }

    @Test
    fun readingStateSurvivesAReopenOfTheDatabase() = runBlocking {
        // A real database file this time: positions and seen blocks are written, not just remembered.
        val real = LectioData.create(context)
        try {
            val info = real.documents.add(newDocument(blocks = 20))
            real.documents.setPosition(info.id, 7)
            real.documents.markSeen(info.id, listOf(1, 2, 3, 19))
            real.flush()
            real.close()

            val again = LectioData.create(context)
            try {
                val reloaded = again.documents.get(info.id)!!
                assertEquals(7, reloaded.lastBlock)
                assertEquals(0.2f, reloaded.coverage, 0.0001f)
                assertEquals(setOf(1, 2, 3, 19), again.documents.seenBlocks(info.id))
                again.documents.delete(info.id)
            } finally {
                again.close()
            }
        } finally {
            runCatching { real.close() }
        }
    }

    @Test
    fun aBurstOfPositionAndSeenCallsIsWrittenOnce() = runBlocking {
        val info = addDocument(blocks = 400)
        val emissions = mutableListOf<Int>()
        val watcher = data.documents.observe(info.id).onEach { emissions += it?.lastBlock ?: -1 }.launchIn(this)
        data.documents.get(info.id) // first emission is in
        val before = emissions.size

        for (block in 0 until 400) {
            data.documents.setPosition(info.id, block)
            data.documents.markSeen(info.id, listOf(block))
        }
        data.flush()
        // Let the observer catch up.
        data.documents.observe(info.id).first { it?.lastBlock == 399 }
        watcher.cancel()

        // 800 calls: one transaction, so at most a couple of emissions, never one per call.
        assertTrue("emissions: ${emissions.size - before}", emissions.size - before <= 3)
        assertEquals(399, data.documents.get(info.id)!!.lastBlock)
        assertEquals(1f, data.documents.get(info.id)!!.coverage, 0f)
    }

    @Test
    fun theTypeCanBeCorrectedAndRestored() = runBlocking {
        val info = addDocument()
        data.documents.setDocType(info.id, DocType.TEXTBOOK)
        val corrected = data.documents.get(info.id)!!
        assertEquals(DocType.TEXTBOOK, corrected.docType)
        assertEquals(DocType.SCIENTIFIC_ARTICLE, corrected.detectedType)

        data.documents.setDocType(info.id, null)
        assertEquals(DocType.SCIENTIFIC_ARTICLE, data.documents.get(info.id)!!.docType)
    }

    @Test
    fun finishedCanBeSetAndCleared() = runBlocking {
        val info = addDocument()
        clock.now = 9_000L
        data.documents.setFinished(info.id, true)
        assertEquals(9_000L, data.documents.get(info.id)!!.finishedAt)
        clock.now = 12_000L
        data.documents.setFinished(info.id, true)
        assertEquals("finishing twice keeps the first date", 9_000L, data.documents.get(info.id)!!.finishedAt)
        data.documents.setFinished(info.id, false)
        assertNull(data.documents.get(info.id)!!.finishedAt)
    }

    @Test
    fun renameChangesTheTitleAndTheTitleOnCards() = runBlocking {
        val info = addDocument("Ancien titre")
        data.questionStore.insert(listOf(question(info.id)))
        data.reviews.createForDocument(info.id, clock.now)

        data.documents.rename(info.id, "  Nouveau titre ")
        assertEquals("Nouveau titre", data.documents.get(info.id)!!.title)
        assertEquals("Nouveau titre", data.reviews.observeAll().first().single().documentTitle)

        data.documents.rename(info.id, "   ")
        assertEquals("a blank title is ignored", "Nouveau titre", data.documents.get(info.id)!!.title)
    }

    @Test
    fun theLibraryIsOrderedByMostRecentOpeningOrAddition() = runBlocking {
        clock.now = 1_000
        val a = addDocument("A")
        clock.now = 2_000
        val b = addDocument("B")
        clock.now = 3_000
        val c = addDocument("C")
        assertEquals(listOf(c.id, b.id, a.id), data.documents.observeAll().first().map { it.id })

        clock.now = 4_000
        data.documents.setPosition(a.id, 2)
        data.flush()
        assertEquals(listOf(a.id, c.id, b.id), data.documents.observeAll().first().map { it.id })
    }

    @Test
    fun deleteRemovesTheRowsTheFilesAndTheCachedAudio() = runBlocking {
        val keep = addDocument("À garder", withImages = true)
        val gone = addDocument("À supprimer", withImages = true, withOriginal = true)
        for (info in listOf(keep, gone)) {
            val stored = data.questionStore.insert(listOf(question(info.id), question(info.id, "Autre question ?", block = 3)))
            data.reviews.createForDocument(info.id, clock.now)
            data.reviews.review(data.reviews.observeAll().first().first { it.documentId == info.id }.id, ReviewGrade.GOOD, clock.now + DAY)
            data.recallStore.insert(RecallResult(documentId = info.id, text = "ma mémoire", mode = AnswerMode.TYPED, ideas = emptyList(), engine = AiEngineKind.RULES))
            val session = data.sessions.start(info.id, DocType.TEXTBOOK, Goal.RETAIN, 15, ReadingPlan(), "rule")
            data.sessions.rate(session.id, SessionRating.USEFUL)
            data.documents.markSeen(info.id, listOf(1, 2))
            data.documents.setPosition(info.id, 3)
            assertEquals(2, stored.size)
        }
        data.flush()
        val audio = File(context.cacheDir, "audio/${gone.id}").apply { mkdirs() }
        File(audio, "0001.wav").writeBytes(ByteArray(10))
        val keptAudio = File(context.cacheDir, "audio/${keep.id}").apply { mkdirs() }
        File(keptAudio, "0001.wav").writeBytes(ByteArray(10))
        data.documents.content(gone.id) // fills the cache

        data.documents.delete(gone.id)

        assertEquals(listOf(keep.id), data.documents.observeAll().first().map { it.id })
        assertFalse(documentDirectory(gone.id).exists())
        assertFalse(audio.exists())
        assertTrue(documentDirectory(keep.id).resolve("images/pic1.png").exists())
        assertTrue(keptAudio.exists())
        assertEquals(emptyList<Any>(), data.questionStore.list(gone.id))
        assertNull(data.recallStore.latest(gone.id))
        assertEquals(listOf(keep.id), data.sessions.history().map { it.documentId })
        assertEquals(setOf(keep.id), data.reviews.observeAll().first().map { it.documentId }.toSet())
        assertEquals(1, data.progress.observe().first().reviewsDone)
        assertEquals(emptySet<Int>(), data.documents.seenBlocks(gone.id))
        assertEquals(2, data.questionStore.list(keep.id).size)
        try {
            data.documents.content(gone.id)
            fail("The cache must not keep a deleted document")
        } catch (expected: NoSuchElementException) {
            // contract
        }
    }

    @Test
    fun deletingWithAnUnsafeIdCannotReachOutsideTheDocumentsDirectory() = runBlocking {
        val victim = File(root, "victim").apply { mkdirs() }
        File(victim, "precious.txt").writeText("keep")
        val info = addDocument()

        data.documents.delete("..")
        data.documents.delete("../victim")
        data.documents.delete("")

        assertTrue(File(victim, "precious.txt").exists())
        assertTrue(documentDirectory(info.id).exists())
        assertTrue(root.exists())
        // A picture name cannot lead out of the document either.
        val path = data.documents.imagePath(info.id, "../../victim/precious.txt")
        assertTrue(path, path.startsWith(documentDirectory(info.id).absolutePath))
        assertTrue(data.documents.imagePath("../victim", "precious.txt").startsWith(File(root, "documents").absolutePath))
    }

    @Test
    fun directoriesWithoutARowAreSweptAtStartUp() = runBlocking {
        val orphanId = UUID.randomUUID().toString()
        val orphan = File(root, "documents/$orphanId").apply { mkdirs() }
        File(orphan, "content.json").writeText("{}")
        val foreign = File(root, "documents/not-ours").apply { mkdirs() }
        val staging = File(root, "backup-staging/leftover").apply { mkdirs() }

        // As in the app: the sweep is on. The first add waits for it.
        val swept = open(root, sweepOrphans = true)
        val info = swept.documents.add(newDocument())

        assertFalse(orphan.exists())
        assertFalse(staging.exists())
        assertTrue("only directories named like our own ids are touched", foreign.exists())
        assertTrue(documentDirectory(info.id).exists())
    }

    @Test
    fun theTestStorageNeverTouchesFilesItDoesNotKnow() = runBlocking {
        val other = File(root, "documents/${UUID.randomUUID()}").apply { mkdirs() }
        File(other, "content.json").writeText("{}")
        addDocument() // waits for the start-up task, which does nothing here
        assertTrue(other.exists())
    }

    @Test
    fun concurrentAddsGetDistinctIds() = runBlocking {
        val ids = coroutineScope { (1..6).map { n -> async { data.documents.add(newDocument("Document $n")).id } }.awaitAll() }
        assertEquals(6, ids.toSet().size)
        assertEquals(6, data.documents.observeAll().first().size)
    }
}
