package io.github.benidrissa.lectio.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** What a phone and a 700 000-word textbook ask of the storage: compact and atomic content, odd inputs, cancellation. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class StorageHardeningTest : DataTestBase() {
    private fun textbook(blocks: Int): DocumentContent {
        val words = "la mémoire de travail retient quelques éléments à la fois et le rappel actif les consolide durablement"
        val list =
            List(blocks) { index ->
                if (index % 200 == 0) {
                    Block(index, BlockKind.HEADING, "Chapitre ${index / 200}", listOf(0), level = 1, section = index / 200, page = index / 40 + 1)
                } else {
                    Block(index, BlockKind.PARAGRAPH, "$words $index. $words.", listOf(0, words.length + 5), section = index / 200, page = index / 40 + 1)
                }
            }
        val sections = (0 until (blocks + 199) / 200).map { Section(it, "Chapitre $it", 1, SectionRole.BODY, it * 200, minOf(blocks - 1, it * 200 + 199), 2800) }
        return DocumentContent(list, sections)
    }

    @Test
    fun theContentOfAHugeTextbookIsStoredCompressedAndReadsBackQuickly() = runBlocking {
        val content = textbook(50_000)
        val started = System.nanoTime()
        val info = data.documents.add(newDocument("Manuel", content = content))
        val addMillis = (System.nanoTime() - started) / 1_000_000

        val file = documentDirectory(info.id).resolve("content.json")
        val bytes = file.readBytes()
        assertEquals("gzip magic", listOf(0x1f.toByte(), 0x8b.toByte()), bytes.take(2))
        val plainSize = LectioJson.encodeToString(DocumentContent.serializer(), content).length
        assertTrue("stored ${bytes.size} bytes for $plainSize characters of JSON", bytes.size < plainSize / 4)
        assertEquals("no temporary file is left", listOf("content.json"), documentDirectory(info.id).list().orEmpty().toList())

        // Read through a fresh path, not the cache: this is what the first opening costs.
        val files = DocumentFiles(root, File(context.cacheDir, "audio"))
        val readStarted = System.nanoTime()
        val back = files.readContent(info.id)
        val readMillis = (System.nanoTime() - readStarted) / 1_000_000
        println("50 000 blocks: add $addMillis ms, read $readMillis ms, ${bytes.size / 1024} KiB stored for ${plainSize / 1024} KiB of JSON")
        assertEquals(content, back)
        assertTrue("reading took $readMillis ms", readMillis < 15_000)

        assertEquals(50_000, data.documents.content(info.id).blocks.size)
    }

    @Test
    fun plainJsonContentIsStillRead() = runBlocking {
        val info = addDocument(blocks = 6)
        val plain = LectioJson.encodeToString(DocumentContent.serializer(), sampleContent(6))
        documentDirectory(info.id).resolve("content.json").writeText(plain)

        assertEquals(sampleContent(6), DocumentFiles(root, File(context.cacheDir, "audio")).readContent(info.id))
    }

    @Test
    fun writingTheContentIsAtomic() {
        val directory = folder.newFolder("doc")
        val target = File(directory, "content.json").apply { writeText("ancien contenu") }
        // A rename that fails, as when the disk gives up at the last moment.
        val refusing = DocumentFiles(folder.newFolder("r1"), folder.newFolder("a1"), rename = { _, _ -> false })
        try {
            refusing.writeContent(directory, sampleContent(5))
            fail("The write must report the failure")
        } catch (expected: IOException) {
            // contract: errors are values the caller can see
        }
        assertEquals("the previous file is untouched", "ancien contenu", target.readText())
        assertEquals("nothing else is left", listOf("content.json"), directory.list().orEmpty().toList())

        val working = DocumentFiles(folder.newFolder("r2"), folder.newFolder("a2"))
        val own = working.directory("doc").apply { mkdirs() }
        working.writeContent(own, sampleContent(5))
        assertEquals(listOf("content.json"), own.list().orEmpty().toList())
        assertEquals(sampleContent(5), working.readContent("doc"))
    }

    @Test
    fun aCutOrDamagedCompressedContentIsAMissingDocumentNotACrash() = runBlocking {
        val info = addDocument(blocks = 400)
        val file = documentDirectory(info.id).resolve("content.json")
        val whole = file.readBytes()

        file.writeBytes(whole.copyOf(whole.size / 2)) // a copy that stopped half-way
        try {
            data.documents.content(info.id)
            fail("A cut file must not read")
        } catch (expected: NoSuchElementException) {
            assertTrue(expected.cause != null)
        }

        val another = addDocument("Autre", blocks = 3)
        documentDirectory(another.id).resolve("content.json").writeBytes(byteArrayOf(0x1f, 0x8b.toByte(), 8, 0, 1, 2, 3)) // a header and nothing else
        try {
            data.documents.content(another.id)
            fail("Damaged content must throw NoSuchElementException")
        } catch (expected: NoSuchElementException) {
            assertTrue(expected.cause != null)
        }
        // A failed read is not remembered: once the file is whole again the document opens.
        file.writeBytes(whole)
        assertEquals(400, data.documents.content(info.id).blocks.size)
    }

    @Test
    fun theCoverKeepsASafeExtension() {
        val directory = folder.newFolder("doc2")
        File(directory, "images").mkdirs()
        File(directory, "images/c.é").writeBytes(byteArrayOf(1))
        File(directory, "images/d.PNG").writeBytes(byteArrayOf(2))
        val files = DocumentFiles(folder.newFolder("r3"), folder.newFolder("a4"))

        // Only ASCII letters and digits: the backup recognises exactly these names.
        assertEquals("cover.jpg", files.installCover(directory, "c.é"))
        assertEquals("cover.png", files.installCover(directory, "d.PNG"))
        assertEquals(null, files.installCover(directory, "../outside.png"))
    }

    @Test
    fun theWholePlanOfASessionIsStoredIncludingThePartOfTheDocument() = runBlocking {
        val info = addDocument(blocks = 40)
        val part = ReadingPlan(prequestions = true, reading = ReadingMode.SKIM_THEN_TARGETED, recall = true, focus = PlanFocus.KEY_SECTIONS, firstBlock = 12, lastBlock = 31)
        val started = data.sessions.start(info.id, DocType.TEXTBOOK, Goal.RETAIN, 30, part, "textbook-retain")

        val stored = data.sessions.get(started.id)!!
        assertEquals(part, stored.plan)
        assertTrue(stored.plan.hasPart)
        assertTrue(stored.plan.covers(12) && stored.plan.covers(31) && !stored.plan.covers(32))
        assertEquals(part, data.sessions.history().single().plan)
        assertEquals(part, data.sessions.unfinished(info.id)!!.plan)

        // A whole-document plan stays whole.
        val whole = data.sessions.start(info.id, DocType.TEXTBOOK, Goal.UNDERSTAND, 15, ReadingPlan(), null)
        assertEquals(ReadingPlan(), data.sessions.get(whole.id)!!.plan)
        assertFalse(data.sessions.get(whole.id)!!.plan.hasPart)
    }

    @Test
    fun anAddThatIsCancelledLeavesNeitherFilesNorRow() = runBlocking {
        val draft = newDocument(withImages = true, withOriginal = true)
        lateinit var job: kotlinx.coroutines.Job
        // Cancelled once everything is written, just before the row goes in.
        data.documentsImpl.beforeInsert = { job.cancel() }
        job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { data.documents.add(draft) }
        job.start()
        job.join()
        data.documentsImpl.beforeInsert = null

        assertTrue(job.isCancelled)
        assertEquals(emptyList<Any>(), data.documents.observeAll().first())
        assertTrue(File(root, "documents").listFiles().orEmpty().isEmpty())
        // And the storage is fine afterwards.
        assertEquals(1, addDocumentCount())
    }

    private suspend fun addDocumentCount(): Int {
        addDocument()
        return data.documents.observeAll().first().size
    }

    @Test
    fun anImportAskedForWithoutAPasswordAsksForTheirPassword() = runBlocking {
        val file = File(folder.root, "x.lectio").apply { writeBytes(ByteArray(10)) }
        val uri = android.net.Uri.fromFile(file).toString()

        val importFailure = data.backup.import(uri, CharArray(0)).exceptionOrNull() as BackupException
        assertEquals(BackupFailure.EMPTY_PASSWORD, importFailure.failure)
        assertTrue(importFailure.message, importFailure.message!!.startsWith("Saisissez"))

        val exportFailure = data.backup.export(uri, CharArray(0)).exceptionOrNull() as BackupException
        assertTrue(exportFailure.message, exportFailure.message!!.startsWith("Choisissez"))
    }

    @Test
    fun aFullLargeDocumentSurvivesABackupRoundTrip() = runBlocking {
        val content = textbook(3_000)
        val info = data.documents.add(newDocument("Gros manuel", content = content, withOriginal = true))
        val backup = File(folder.root, "gros.lectio")
        val uri = android.net.Uri.fromFile(backup).toString()
        data.backup.export(uri, "mot de passe".toCharArray()).getOrThrow()

        val (other, _) = anotherPhone()
        assertEquals(1, other.backup.import(uri, "mot de passe".toCharArray()).getOrThrow().documents)
        assertEquals(content, other.documents.content(info.id))
        val duplicate = async { other.backup.import(uri, "mot de passe".toCharArray()).getOrThrow().documents }
        assertEquals(0, duplicate.await())
    }
}
