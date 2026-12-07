package io.github.benidrissa.lectio.importer

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocumentParseException
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.SourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class UriImportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val authority = "com.example.files"
    private val driveAuthority = "com.google.android.apps.docs.storage"

    @get:Rule
    val temp = TemporaryFolder()

    @Before
    fun registerProviders() {
        TestProvider.reset()
        Robolectric.setupContentProvider(TestProvider::class.java, authority)
        Robolectric.setupContentProvider(TestProvider::class.java, driveAuthority)
    }

    private fun offer(path: String, name: String?, bytes: ByteArray, mime: String? = null, reportSize: Boolean = true) {
        val file = temp.newFile()
        file.writeBytes(bytes)
        TestProvider.entries[path] = TestProvider.Entry(file, name, mime, reportSize)
    }

    private fun offer(path: String, name: String?, text: String, mime: String? = "text/plain") = offer(path, name, text.toByteArray(), mime)

    private fun uri(path: String, host: String = authority) = "content://$host$path"

    private val prose = "Le premier paragraphe du document explique pourquoi la lecture active aide la mémoire."

    @Test
    fun aTextFileFromThePickerIsImported() {
        offer("/doc/1", "notes_de_cours.txt", "$prose\n\nLe second paragraphe donne un exemple.")
        val harness = Harness(context)
        val events = harness.run(harness.importer.importUri(uri("/doc/1")))

        val info = events.done()
        assertEquals(DocFormat.TEXT, info.format)
        assertEquals(SourceKind.FILE, info.source)
        assertEquals("notes_de_cours.txt", info.sourceLabel)
        assertEquals("Notes de cours", info.title)
        assertEquals("fr", info.language)
        assertEquals(1, harness.documents.added.size)
        assertEquals(2, harness.documents.added[0].content.blocks.size)
        assertEquals(listOf("notes_de_cours.txt"), harness.parsers.sniffCalls.map { it.second })
        assertEquals(listOf("text/plain"), harness.parsers.sniffCalls.map { it.third })
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun theStagesComeInOrderAndTheTerminalEventComesLast() {
        offer("/doc/2", "a.txt", prose)
        val harness = Harness(context)
        val events = harness.run(harness.importer.importUri(uri("/doc/2")))
        events.done()
        val stages = events.workingStages().distinct()
        assertEquals(listOf(ImportStage.READING, ImportStage.ANALYZING, ImportStage.SAVING), stages)
    }

    @Test
    fun theTitleOfTheFileWinsOverItsName() {
        offer("/doc/3", "whatever.txt", "# Le vrai titre\n\n$prose")
        val harness = Harness(context)
        assertEquals("Le vrai titre", harness.run(harness.importer.importUri(uri("/doc/3"))).done().title)
    }

    @Test
    fun aFileWithoutAnyNameIsNamedAfterItsAddress() {
        offer("/doc/4", null, prose)
        val harness = Harness(context)
        val info = harness.run(harness.importer.importUri(uri("/doc/4"))).done()
        // The last part of the address ("4") is all that is left to name it.
        assertEquals("4", info.sourceLabel)
        assertTrue(info.title.isNotBlank())
    }

    @Test
    fun filesPickedFromGoogleDriveAreRecordedAsDrive() {
        offer("/doc/5", "cours.txt", prose)
        val harness = Harness(context)
        assertEquals(SourceKind.DRIVE, harness.run(harness.importer.importUri(uri("/doc/5", driveAuthority), SourceKind.FILE)).done().source)
        assertEquals(SourceKind.SHARED, harness.run(harness.importer.importUri(uri("/doc/5", driveAuthority), SourceKind.SHARED)).done().source)
        assertEquals(SourceKind.FILE, harness.run(harness.importer.importUri(uri("/doc/5", authority), SourceKind.FILE)).done().source)
        assertEquals("cours.txt", harness.documents.added.first().sourceLabel)
    }

    @Test
    fun aRevokedPermissionIsNotFound() {
        offer("/doc/6", "secret.txt", prose)
        TestProvider.denied.add("/doc/6")
        val harness = Harness(context)
        assertEquals(ImportError.NOT_FOUND, harness.run(harness.importer.importUri(uri("/doc/6"))).failed().error)
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun aMissingDocumentIsNotFound() {
        val harness = Harness(context)
        assertEquals(ImportError.NOT_FOUND, harness.run(harness.importer.importUri(uri("/doc/none"))).failed().error)
        assertEquals(ImportError.NOT_FOUND, harness.run(harness.importer.importUri("")).failed().error)
    }

    @Test
    fun otherSchemesAreNotSupported() {
        val harness = Harness(context)
        assertEquals(ImportError.UNSUPPORTED_FORMAT, harness.run(harness.importer.importUri("ftp://example.org/a.pdf")).failed().error)
    }

    @Test
    fun lockedBooksAreRefusedClearly() {
        offer("/doc/7", "livre.epub", "ADEPT-LOCK encrypted rights".toByteArray(), "application/epub+zip")
        val harness = Harness(context)
        assertEquals(ImportError.DRM_PROTECTED, harness.run(harness.importer.importUri(uri("/doc/7"))).failed().error)
        assertTrue(harness.documents.added.isEmpty())
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun anUnknownFormatIsUnsupported() {
        offer("/doc/8", "archive.bin", byteArrayOf(0, 1, 2, 3, 0x7F, 0, 9, 0, 0, 1), "application/octet-stream")
        val harness = Harness(context)
        assertEquals(ImportError.UNSUPPORTED_FORMAT, harness.run(harness.importer.importUri(uri("/doc/8"))).failed().error)
    }

    @Test
    fun anEmptyFileHasNoText() {
        offer("/doc/9", "vide.txt", ByteArray(0))
        offer("/doc/10", "blanc.txt", "   \n\n   \n")
        val harness = Harness(context)
        assertEquals(ImportError.EMPTY_DOCUMENT, harness.run(harness.importer.importUri(uri("/doc/9"))).failed().error)
        assertEquals(ImportError.EMPTY_DOCUMENT, harness.run(harness.importer.importUri(uri("/doc/10"))).failed().error)
    }

    @Test
    fun aDocumentWithOnlyHeadingsHasNoRunningText() {
        offer("/doc/11", "plan.txt", "Plan")
        val harness = Harness(context)
        harness.parsers.text = { _, _ -> ParsedDocument("Plan", null, "fr", DocFormat.TEXT, listOf(RawBlock(BlockKind.HEADING, "Introduction", level = 1))) }
        assertEquals(ImportError.EMPTY_DOCUMENT, harness.run(harness.importer.importUri(uri("/doc/11"))).failed().error)
    }

    @Test
    fun aFileLargerThanTheCapIsTooLarge() {
        offer("/doc/12", "gros.txt", ByteArray(500) { 'a'.code.toByte() })
        offer("/doc/13", "gros-sans-taille.txt", ByteArray(500) { 'a'.code.toByte() }, "text/plain", reportSize = false)
        val harness = Harness(context, ImporterConfig(maxFileBytes = 100))
        assertEquals(ImportError.TOO_LARGE, harness.run(harness.importer.importUri(uri("/doc/12"))).failed().error)
        // When the provider does not say how big the file is, the cap is enforced while copying.
        assertEquals(ImportError.TOO_LARGE, harness.run(harness.importer.importUri(uri("/doc/13"))).failed().error)
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun notEnoughFreeSpaceIsReportedBeforeCopying() {
        offer("/doc/14", "a.txt", prose)
        val harness = Harness(context, ImporterConfig(freeSpace = { 10L }))
        assertEquals(ImportError.STORAGE_FULL, harness.run(harness.importer.importUri(uri("/doc/14"))).failed().error)
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun aParserThatRefusesTheFileGivesItsError() {
        offer("/doc/15", "a.txt", prose)
        val harness = Harness(context)
        harness.parsers.text = { _, _ -> throw DocumentParseException(ImportError.CORRUPTED, "Le fichier est abîmé.") }
        val failed = harness.run(harness.importer.importUri(uri("/doc/15"))).failed()
        assertEquals(ImportError.CORRUPTED, failed.error)
        assertEquals("Le fichier est abîmé.", failed.detail)
    }

    @Test
    fun aParserThatCrashesMakesACorruptedFileNotACrash() {
        offer("/doc/16", "a.txt", prose)
        val harness = Harness(context)
        harness.parsers.text = { _, _ -> throw IllegalStateException("bug in a parser") }
        val failed = harness.run(harness.importer.importUri(uri("/doc/16"))).failed()
        assertEquals(ImportError.CORRUPTED, failed.error)
        assertNotNull(failed.detail)
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun aLibraryThatIsFullIsReported() {
        offer("/doc/17", "a.txt", prose)
        val harness = Harness(context)
        harness.documents.failure = IOException("write failed: No space left on device")
        assertEquals(ImportError.STORAGE_FULL, harness.run(harness.importer.importUri(uri("/doc/17"))).failed().error)
        harness.documents.failure = IllegalStateException("database locked")
        val other = harness.run(harness.importer.importUri(uri("/doc/17"))).failed()
        assertEquals(ImportError.UNKNOWN, other.error)
        assertNotNull(other.detail)
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun anEpubKeepsItsCoverAndItsPictures() {
        offer("/doc/18", "livre.epub", byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 0, 0, 0, 0), "application/epub+zip")
        val harness = Harness(context)
        harness.parsers.epub = { _, images ->
            images.mkdirs()
            File(images, "cover.jpg").writeBytes(fakeImage(JPEG_MAGIC))
            ParsedDocument("Un livre", "Une autrice", "fr-FR", DocFormat.EPUB, listOf(RawBlock(BlockKind.PARAGRAPH, prose)), cover = "cover.jpg", pageCount = 120)
        }
        val info = harness.run(harness.importer.importUri(uri("/doc/18"))).done()
        assertEquals(DocFormat.EPUB, info.format)
        assertEquals("Un livre", info.title)
        assertEquals("Une autrice", info.author)
        assertEquals("fr", info.language)
        assertEquals(120, info.pageCount)
        val added = harness.documents.added.single()
        assertEquals("cover.jpg", added.cover)
        assertEquals(listOf(listOf("cover.jpg")), harness.documents.imageNames.toList())
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun aCoverThatDoesNotExistOrLeavesTheDirectoryIsIgnored() {
        offer("/doc/19", "livre.epub", byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 0, 0, 0, 0), "application/epub+zip")
        val harness = Harness(context)
        harness.parsers.epub = { _, images ->
            images.mkdirs()
            File(images.parentFile, "outside.jpg").writeBytes(fakeImage(JPEG_MAGIC))
            File(images, "other.jpg").writeBytes(fakeImage(JPEG_MAGIC))
            ParsedDocument("Un livre", null, "fr", DocFormat.EPUB, listOf(RawBlock(BlockKind.PARAGRAPH, prose)), cover = "../outside.jpg")
        }
        harness.run(harness.importer.importUri(uri("/doc/19"))).done()
        assertNull(harness.documents.added.single().cover)
        harness.parsers.epub = { _, _ -> ParsedDocument("Un livre", null, "fr", DocFormat.EPUB, listOf(RawBlock(BlockKind.PARAGRAPH, prose)), cover = "missing.jpg") }
        harness.run(harness.importer.importUri(uri("/doc/19"))).done()
        assertNull(harness.documents.added.last().cover)
    }

    @Test
    fun theLanguageIsTheFilesOwnElseGuessedFromTheText() {
        offer("/doc/20", "a.txt", "$prose\n\nEt voici encore une phrase pour que la détection soit sûre de son fait dans cette langue.")
        offer("/doc/21", "b.txt", "The first paragraph of the document explains why active reading helps the memory of the reader.\n\nAnd here is another sentence that the detection can use for the English language.")
        offer("/doc/22", "c.txt", "xqz wvk plm trb dgh nzx")
        val harness = Harness(context)
        assertEquals("fr", harness.run(harness.importer.importUri(uri("/doc/20"))).done().language)
        assertEquals("en", harness.run(harness.importer.importUri(uri("/doc/21"))).done().language)
        assertEquals("und", harness.run(harness.importer.importUri(uri("/doc/22"))).done().language)
        harness.parsers.text = { text, _ -> ParsedDocument(null, null, "en-GB", DocFormat.TEXT, listOf(RawBlock(BlockKind.PARAGRAPH, text))) }
        assertEquals("en", harness.run(harness.importer.importUri(uri("/doc/20"))).done().language)
    }

    @Test
    fun aFileUriIsReadFromTheFileSystem() {
        val file = temp.newFile("rapport_annuel.txt")
        file.writeText(prose)
        val harness = Harness(context)
        val info = harness.run(harness.importer.importUri(Uri.fromFile(file).toString())).done()
        assertEquals("rapport_annuel.txt", info.sourceLabel)
        assertEquals("Rapport annuel", info.title)
        assertEquals(SourceKind.FILE, info.source)
        assertTrue("the original is still there", file.isFile)
    }

    @Test
    fun aFileUriCannotReachThePrivateDataOfTheApp() {
        val secret = File(context.dataDir, "databases/library.db")
        secret.parentFile?.mkdirs()
        secret.writeText(prose)
        val harness = Harness(context)
        assertEquals(ImportError.NOT_FOUND, harness.run(harness.importer.importUri(Uri.fromFile(secret).toString())).failed().error)
        assertEquals(ImportError.NOT_FOUND, harness.run(harness.importer.importUri(Uri.fromFile(File(temp.root, "missing.txt")).toString())).failed().error)
    }

    @Test
    fun aWebPageSavedOnThePhoneIsAWebDocument() {
        offer(
            "/doc/23",
            "page.html",
            "<html lang=\"fr\"><head><title>Mon article</title></head><body><h1>Mon article</h1><p>$prose</p></body></html>",
            "text/html",
        )
        val harness = Harness(context)
        val info = harness.run(harness.importer.importUri(uri("/doc/23"))).done()
        assertEquals(DocFormat.WEB, info.format)
        assertEquals(SourceKind.FILE, info.source)
        assertEquals("Mon article", info.title)
        assertEquals("fr", info.language)
    }

    @Test
    fun theTemporaryFilesAreGoneWhateverTheOutcome() {
        offer("/doc/24", "a.txt", prose)
        val harness = Harness(context)
        harness.run(harness.importer.importUri(uri("/doc/24"))).done()
        assertTrue(harness.leftovers().isEmpty())
        harness.run(harness.importer.importUri(uri("/doc/missing"))).failed()
        assertTrue(harness.leftovers().isEmpty())
    }

    @Test
    fun oldWorkspacesLeftByADeadProcessAreSweptAway() {
        val base = File(context.cacheDir, "import")
        val stale = File(base, "left-over").also { it.mkdirs() }
        File(stale, "source.bin").writeText("old")
        stale.setLastModified(System.currentTimeMillis() - 24L * 60 * 60 * 1000)
        val fresh = File(base, "running-now").also { it.mkdirs() }
        offer("/doc/25", "a.txt", prose)
        val harness = Harness(context)
        harness.run(harness.importer.importUri(uri("/doc/25"))).done()
        assertTrue(!stale.exists())
        assertTrue("another import in progress is left alone", fresh.exists())
        fresh.deleteRecursively()
    }
}
