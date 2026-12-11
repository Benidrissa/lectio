package io.github.benidrissa.lectio.data

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.BackupReport
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.LibraryLayout
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.RecallIdea
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.SessionRating
import io.github.benidrissa.lectio.model.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.util.Random

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class BackupTest : DataTestBase() {
    private val password = "un mot de passe solide".toCharArray()
    private val random = Random(7)
    private lateinit var bigPicture: ByteArray

    private fun uri(file: File): String = Uri.fromFile(file).toString()

    private fun backupFile(name: String = "lectio-sauvegarde.lectio") = File(folder.root, name)

    /** Two documents (one with pictures, a cover, an original PDF and 200 KB of data so that the backup has several chunks), and everything around them. */
    private suspend fun populate(storage: LectioData): Pair<String, String> {
        bigPicture = ByteArray(200_000).also(random::nextBytes)
        val draft = newDocument("Article « important »", blocks = 12, withImages = true, withOriginal = true)
        File(draft.imagesDir!!, "big.bin").writeBytes(bigPicture)
        val article = storage.documents.add(draft)
        val novel = storage.documents.add(newDocument("Roman", blocks = 6))

        storage.documents.setPosition(article.id, 5)
        storage.documents.markSeen(article.id, listOf(0, 1, 2, 3))
        storage.documents.setDocType(novel.id, DocType.NARRATIVE)
        storage.documents.setFinished(novel.id, true)

        val session = storage.sessions.start(article.id, DocType.SCIENTIFIC_ARTICLE, Goal.RETAIN, 30, ReadingPlan(prequestions = true, recall = true), "article-retain")
        storage.sessions.addActiveSeconds(session.id, 300)
        storage.sessions.setQuiz(session.id, 1, 2)
        storage.sessions.setRecall(session.id, 1, 2)
        storage.sessions.rate(session.id, SessionRating.USEFUL)
        storage.sessions.finish(session.id)

        val questions = storage.questionStore.insert(listOf(question(article.id, "Première ?", block = 1), question(article.id, "Seconde ?", block = 2)))
        storage.questionStore.update(questions[1].copy(guess = "ma réponse", guessMode = AnswerMode.TYPED, revealed = true))
        storage.recallStore.insert(
            RecallResult(
                documentId = article.id,
                sessionId = session.id,
                text = "Ce que j'ai retenu",
                mode = AnswerMode.DICTATED,
                ideas = listOf(RecallIdea("Une idée", Passage(2, 0, 10), true), RecallIdea("Une autre", Passage(3, 4, 9), false)),
                engine = AiEngineKind.LOCAL_MODEL,
            ),
        )
        storage.reviews.createForDocument(article.id, clock.now)
        storage.reviews.review(storage.reviews.observeAll().first().first().id, ReviewGrade.GOOD, clock.now + DAY)
        storage.pronunciation.save(PronunciationEntry(written = "IRM", spoken = "i-r-m", language = "fr"))
        storage.pronunciation.save(PronunciationEntry(written = "Dunlosky", spoken = "Dun-los-ki"))
        storage.settings.update { it.copy(theme = ThemeMode.DARK, wordsPerMinute = 300, selectedVoices = mapOf("fr" to "voice-a"), validatedVoices = setOf("voice-a"), hintsSeen = setOf(AppSettings.HINT_READER_ZOOM, AppSettings.HINT_TRANSLATION_NOTE)) }
        storage.flush()
        return article.id to novel.id
    }

    /** Where each chunk of an encrypted backup starts. */
    private fun chunkStarts(bytes: ByteArray): List<Int> {
        val starts = mutableListOf<Int>()
        var position = 58
        while (position < bytes.size) {
            starts += position
            position += 4 + (ByteBuffer.wrap(bytes, position, 4).int and 0x7FFFFFFF)
        }
        assertEquals(bytes.size, position)
        return starts
    }

    private fun failureOf(result: Result<BackupReport>): BackupException {
        assertTrue("expected a failure but got ${result.getOrNull()}", result.isFailure)
        return result.exceptionOrNull() as BackupException
    }

    @Test
    fun aFullRoundTripBetweenTwoPhonesKeepsEverything() = runBlocking {
        val (articleId, novelId) = populate(data)
        val file = backupFile()

        val exported = data.backup.export(uri(file), password).getOrThrow()
        assertEquals(BackupReport(documents = 2, cards = 2), exported)
        assertTrue(file.length() > 200_000)

        val (other, otherRoot) = anotherPhone()
        val imported = other.backup.import(uri(file), password).getOrThrow()
        assertEquals(exported, imported)

        // Documents: same ids, same figures, same reading state.
        fun normalized(documents: List<DocumentInfo>) = documents.map { it.copy(coverPath = null, originalPath = null) }.sortedBy { it.id }
        assertEquals(normalized(data.documents.observeAll().first()), normalized(other.documents.observeAll().first()))
        val article = other.documents.get(articleId)!!
        assertEquals(5, article.lastBlock)
        assertEquals(4f / 12f, article.coverage, 0.0001f)
        assertEquals(DocType.NARRATIVE, other.documents.get(novelId)!!.docType)
        assertTrue(other.documents.get(novelId)!!.finishedAt != null)
        assertEquals(setOf(0, 1, 2, 3), other.documents.seenBlocks(articleId))

        // Files: text, pictures, cover, original.
        assertEquals(data.documents.content(articleId), other.documents.content(articleId))
        assertEquals(data.documents.content(novelId), other.documents.content(novelId))
        val directory = documentDirectory(articleId, otherRoot)
        assertArrayEquals(bigPicture, directory.resolve("images/big.bin").readBytes())
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5), directory.resolve("images/pic1.png").readBytes().toList())
        assertEquals(listOf<Byte>(6, 6, 6), directory.resolve("images/sub/deep.png").readBytes().toList())
        assertEquals(directory.resolve("cover.jpg").absolutePath, article.coverPath)
        assertEquals(listOf<Byte>(9, 8, 7), File(article.coverPath!!).readBytes().toList())
        assertEquals("%PDF-1.4 fake original", File(article.originalPath!!).readText())

        // Rows, with their links remapped to the ids of the new phone.
        val sessions = other.sessions.history()
        assertEquals(data.sessions.history().map { it.copy(id = 0) }, sessions.map { it.copy(id = 0) })
        val questions = other.questionStore.list(articleId)
        assertEquals(data.questionStore.list(articleId).map { it.copy(id = 0) }, questions.map { it.copy(id = 0) })
        assertEquals("ma réponse", questions[1].guess)
        val recall = other.recallStore.latest(articleId)!!
        assertEquals(data.recallStore.latest(articleId)!!.copy(id = 0, sessionId = null), recall.copy(id = 0, sessionId = null))
        assertEquals("the recall still points at the session", sessions.single().id, recall.sessionId)
        val cards = other.reviews.observeAll().first()
        assertEquals(data.reviews.observeAll().first().map { it.copy(id = 0, questionId = 0) }, cards.map { it.copy(id = 0, questionId = 0) })
        assertEquals("each card points at its question on the new phone", questions.map { it.id }.toSet(), cards.map { it.questionId }.toSet())
        assertEquals(data.progress.observe().first(), other.progress.observe().first())
        assertEquals(data.pronunciation.all().map { it.copy(id = 0) }.toSet(), other.pronunciation.all().map { it.copy(id = 0) }.toSet())

        // Settings come along on a phone that was still on defaults, but not the voices of the other phone.
        val settings = other.settings.current()
        assertEquals(ThemeMode.DARK, settings.theme)
        assertEquals(300, settings.wordsPerMinute)
        assertEquals(emptyMap<String, String>(), settings.selectedVoices)
        assertEquals(emptySet<String>(), settings.validatedVoices)

        // The confirmation to send passages to the cloud is given on each phone: the backup does not bring it, the other hints come.
        assertEquals(setOf(AppSettings.HINT_READER_ZOOM), settings.hintsSeen)

        // Nothing is left over from the unpacking.
        assertTrue(File(otherRoot, "backup-staging").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aBackupCarriesTheCoverThePersonChose() = runBlocking {
        val (articleId, _) = populate(data)
        val picked = folder.newFile("picked.jpg").apply { writeBytes(byteArrayOf(4, 4, 4, 4)) }
        assertTrue(data.documents.setCover(articleId, picked))
        val file = backupFile()
        data.backup.export(uri(file), password).getOrThrow()

        val (other, _) = anotherPhone()
        other.backup.import(uri(file), password).getOrThrow()
        val there = other.documents.get(articleId)!!
        assertTrue(there.coverChosen)
        assertArrayEquals(byteArrayOf(4, 4, 4, 4), File(there.coverPath!!).readBytes())
        // The cover of the import is in the backup too: it can be put back on the new phone.
        other.documents.resetCover(articleId)
        assertEquals(listOf<Byte>(9, 8, 7), File(other.documents.get(articleId)!!.coverPath!!).readBytes().toList())
    }

    @Test
    fun theLayoutOfTheLibraryStaysTheOneOfEachPhone() = runBlocking {
        populate(data)
        // The backup is made on a device where the list was chosen, covers are looked up at each import, and the note on what
        // a search for a cover sends has been read.
        data.settings.update {
            it.copy(libraryLayout = LibraryLayout.LIST, coverLookup = true, hintsSeen = it.hintsSeen + AppSettings.HINT_COVER_SEARCH)
        }
        val file = backupFile()
        data.backup.export(uri(file), password).getOrThrow()

        // A new phone takes the settings of the backup, and keeps its covers.
        val (fresh, _) = anotherPhone("fresh")
        fresh.backup.import(uri(file), password).getOrThrow()
        assertEquals(ThemeMode.DARK, fresh.settings.current().theme)
        assertEquals(LibraryLayout.GRID, fresh.settings.current().libraryLayout)
        // Nothing leaves the new phone by itself, and what a search sends is said there again.
        assertFalse(fresh.settings.current().coverLookup)
        assertFalse(AppSettings.HINT_COVER_SEARCH in fresh.settings.current().hintsSeen)
        assertTrue("the other notes come along", AppSettings.HINT_READER_ZOOM in fresh.settings.current().hintsSeen)

        // Having only chosen a layout is not having set the phone up: the settings of the backup still come, the layout stays.
        data.settings.update { it.copy(libraryLayout = LibraryLayout.GRID) }
        val second = backupFile("lectio-seconde.lectio")
        data.backup.export(uri(second), password).getOrThrow()
        val (listed, _) = anotherPhone("listed")
        listed.settings.update { it.copy(libraryLayout = LibraryLayout.LIST) }
        listed.backup.import(uri(second), password).getOrThrow()
        assertEquals(ThemeMode.DARK, listed.settings.current().theme)
        assertEquals(LibraryLayout.LIST, listed.settings.current().libraryLayout)
    }

    @Test
    fun importingMergesAndSkipsWhatTheLibraryAlreadyHas() = runBlocking {
        val (articleId, novelId) = populate(data)
        val file = backupFile()
        data.backup.export(uri(file), password).getOrThrow()

        val (other, _) = anotherPhone()
        val local = other.documents.add(newDocument("Déjà là"))
        other.settings.update { it.copy(theme = ThemeMode.SEPIA) }

        val first = other.backup.import(uri(file), password).getOrThrow()
        assertEquals(BackupReport(documents = 2, cards = 2), first)
        assertEquals(setOf(articleId, novelId, local.id), other.documents.observeAll().first().map { it.id }.toSet())
        assertEquals("a phone that was set up keeps its own settings", ThemeMode.SEPIA, other.settings.current().theme)

        // The same file again adds nothing, and duplicates nothing.
        val second = other.backup.import(uri(file), password).getOrThrow()
        assertEquals(BackupReport(documents = 0, cards = 0), second)
        assertEquals(3, other.documents.observeAll().first().size)
        assertEquals(2, other.questionStore.list(articleId).size)
        assertEquals(2, other.reviews.observeAll().first().size)
        assertEquals(1, other.sessions.history().size)
        assertEquals(2, other.pronunciation.all().size)

        // Importing into the phone it came from changes nothing either.
        val before = data.documents.observeAll().first()
        assertEquals(BackupReport(0, 0), data.backup.import(uri(file), password).getOrThrow())
        assertEquals(before, data.documents.observeAll().first())
    }

    @Test
    fun aWrongPasswordIsRefusedInFrenchAndChangesNothing() = runBlocking {
        populate(data)
        val file = backupFile()
        data.backup.export(uri(file), password).getOrThrow()
        val (other, otherRoot) = anotherPhone()

        val failure = failureOf(other.backup.import(uri(file), "pas le bon".toCharArray()))

        assertEquals(BackupFailure.WRONG_PASSWORD, failure.failure)
        assertTrue(failure.message, failure.message!!.contains("Mot de passe incorrect"))
        assertEquals(emptyList<Any>(), other.documents.observeAll().first())
        assertEquals(emptyList<Any>(), other.pronunciation.all())
        assertTrue(File(otherRoot, "documents").listFiles().orEmpty().isEmpty())
        assertTrue(File(otherRoot, "backup-staging").listFiles().orEmpty().isEmpty())
        assertEquals("the settings are untouched too", AppSettings(), other.settings.current())
    }

    @Test
    fun aTruncatedFileIsRefusedAndChangesNothing() = runBlocking {
        populate(data)
        val file = backupFile()
        data.backup.export(uri(file), password).getOrThrow()
        val bytes = file.readBytes()
        val (other, otherRoot) = anotherPhone()

        // Chunks follow the 58-byte header: [length with a top bit on the last one][ciphertext].
        val starts = chunkStarts(bytes)
        assertTrue("the backup must have several chunks: $starts", starts.size >= 4)
        val cuts =
            mapOf(
                "the middle of the file" to bytes.size / 2,
                "inside the header" to 30,
                "exactly between two chunks" to starts[1],
                "just before the last chunk" to starts.last(),
                "the last byte" to bytes.size - 1,
            )
        for ((label, size) in cuts) {
            val cut = backupFile("cut.lectio").apply { writeBytes(bytes.copyOf(size)) }
            val failure = failureOf(other.backup.import(uri(cut), password))
            assertEquals(label, BackupFailure.TRUNCATED, failure.failure)
            assertTrue(label, failure.message!!.contains("incomplet"))
        }
        assertEquals(emptyList<Any>(), other.documents.observeAll().first())
        assertTrue(File(otherRoot, "documents").listFiles().orEmpty().isEmpty())
        assertTrue(File(otherRoot, "backup-staging").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aModifiedFileOrAForeignFileIsRefused() = runBlocking {
        populate(data)
        val file = backupFile()
        data.backup.export(uri(file), password).getOrThrow()
        val bytes = file.readBytes()
        val (other, otherRoot) = anotherPhone()

        val tampered = bytes.copyOf().also { it[bytes.size / 2] = (it[bytes.size / 2].toInt() xor 0x01).toByte() }
        assertEquals(BackupFailure.CORRUPTED, failureOf(other.backup.import(uri(backupFile("t.lectio").apply { writeBytes(tampered) }), password)).failure)

        val otherSalt = bytes.copyOf().also { it[20] = (it[20].toInt() xor 0x01).toByte() }
        assertEquals(BackupFailure.WRONG_PASSWORD, failureOf(other.backup.import(uri(backupFile("s.lectio").apply { writeBytes(otherSalt) }), password)).failure)

        val newer = bytes.copyOf().also { it[8] = 9 }
        val tooNew = failureOf(other.backup.import(uri(backupFile("n.lectio").apply { writeBytes(newer) }), password))
        assertEquals(BackupFailure.TOO_NEW, tooNew.failure)
        assertTrue(tooNew.message!!.contains("version plus récente"))

        val text = backupFile("notes.txt").apply { writeText("Ceci est un simple fichier texte, pas une sauvegarde.") }
        val notBackup = failureOf(other.backup.import(uri(text), password))
        assertEquals(BackupFailure.NOT_A_BACKUP, notBackup.failure)
        assertTrue(notBackup.message!!.contains("n'est pas une sauvegarde Lectio"))
        assertEquals(BackupFailure.NOT_A_BACKUP, failureOf(other.backup.import(uri(backupFile("empty.lectio").apply { writeBytes(ByteArray(0)) }), password)).failure)

        assertEquals(emptyList<Any>(), other.documents.observeAll().first())
        assertTrue(File(otherRoot, "backup-staging").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun theFileIsEncryptedAndUsesAStrongKeyDerivation() = runBlocking {
        // The public factory uses the real parameters.
        val real = LectioData.createForTest(context, folder.newFolder("real"))
        try {
            real.documents.add(newDocument("Titre secret de laboratoire"))
            val file = backupFile()
            real.backup.export(uri(file), password).getOrThrow()
            val bytes = file.readBytes()

            assertEquals("LECTIOBK", String(bytes, 0, 8, Charsets.US_ASCII))
            assertEquals(1, bytes[8].toInt())
            val iterations = ByteBuffer.wrap(bytes, 10, 4).int
            assertTrue("PBKDF2 iterations: $iterations", iterations >= 210_000)
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains("Titre secret"))
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains("Paragraphe"))
            assertFalse("not even a ZIP header", bytes.toList().windowed(4).any { it == listOf<Byte>(0x50, 0x4B, 0x03, 0x04) })

            // Two exports of the same library differ (random salt and nonces).
            val again = backupFile("again.lectio")
            real.backup.export(uri(again), password).getOrThrow()
            assertNotEquals(bytes.toList().subList(14, 60), again.readBytes().toList().subList(14, 60))
        } finally {
            real.close()
        }
    }

    @Test
    fun theSamePasswordTypedWithDecomposedAccentsStillOpensTheFile() = runBlocking {
        data.documents.add(newDocument("Unicode"))
        val file = backupFile()
        data.backup.export(uri(file), "café été".toCharArray()).getOrThrow()
        val (other, _) = anotherPhone()
        assertEquals(1, other.backup.import(uri(file), "café été".toCharArray()).getOrThrow().documents)
    }

    @Test
    fun anEmptyPasswordAndUnusableLocationsFailGracefully() = runBlocking {
        data.documents.add(newDocument())
        val file = backupFile()

        assertEquals(BackupFailure.EMPTY_PASSWORD, failureOf(data.backup.export(uri(file), CharArray(0))).failure)
        assertEquals(BackupFailure.EMPTY_PASSWORD, failureOf(data.backup.import(uri(file), CharArray(0))).failure)
        assertTrue(failureOf(data.backup.export(uri(file), CharArray(0))).message!!.contains("mot de passe"))

        val unwritable = failureOf(data.backup.export(uri(File("/nonexistent-lectio-dir/out.lectio")), password))
        assertEquals(BackupFailure.CANNOT_WRITE, unwritable.failure)
        assertTrue(unwritable.message!!.isNotBlank())

        val missing = failureOf(data.backup.import(uri(File(folder.root, "absent.lectio")), password))
        assertEquals(BackupFailure.CANNOT_READ, missing.failure)

        val garbage = failureOf(data.backup.import("content://no.such.provider/file", password))
        assertTrue(garbage.failure == BackupFailure.CANNOT_READ || garbage.failure == BackupFailure.FAILED)
        assertEquals(1, data.documents.observeAll().first().size)
    }

    @Test
    fun anExportOfAnEmptyLibraryWorksAndImportsAsNothing() = runBlocking {
        val file = backupFile()
        assertEquals(BackupReport(0, 0), data.backup.export(uri(file), password).getOrThrow())
        val (other, _) = anotherPhone()
        assertEquals(BackupReport(0, 0), other.backup.import(uri(file), password).getOrThrow())
    }

    @Test
    fun exportingCapturesTheReadingStateStillWaitingToBeWritten() = runBlocking {
        val doc = addDocument(blocks = 10)
        data.documents.setPosition(doc.id, 6)
        data.documents.markSeen(doc.id, listOf(1, 2, 3))
        val file = backupFile()
        data.backup.export(uri(file), password).getOrThrow() // no flush before

        val (other, _) = anotherPhone()
        other.backup.import(uri(file), password).getOrThrow()
        assertEquals(6, other.documents.get(doc.id)!!.lastBlock)
        assertEquals(setOf(1, 2, 3), other.documents.seenBlocks(doc.id))
    }
}
