package io.github.benidrissa.lectio.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.NewDocument
import io.github.benidrissa.lectio.model.Passage
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.SourceKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone

/** A clock that only moves when a test says so. */
class FakeClock(var now: Long = 1_700_000_000_000L) {
    operator fun invoke(): Long = now

    fun advance(millis: Long) {
        now += millis
    }
}

const val DAY = 24L * 60 * 60 * 1000

/** Shared set-up: an application context, a temporary directory per test and every storage created through [open] closed afterwards. */
abstract class DataTestBase {
    @get:Rule val folder = TemporaryFolder()

    protected val context: Context = ApplicationProvider.getApplicationContext()
    protected val clock = FakeClock()
    private val opened = mutableListOf<LectioData>()

    /** The directory of the main storage of the test. */
    protected val root: File by lazy { folder.newFolder("main") }

    protected val data: LectioData by lazy { open(root) }

    protected fun open(
        directory: File,
        clock: FakeClock = this.clock,
        zone: TimeZone = TimeZone.getTimeZone("UTC"),
        iterations: Int = 5_000,
        sweepOrphans: Boolean = false,
    ): LectioData = LectioData.createForTest(context, directory, clock::invoke, { zone }, iterations, sweepOrphans).also { opened += it }

    /** A second, independent storage, as on another phone. */
    protected fun anotherPhone(name: String = "other"): Pair<LectioData, File> {
        val directory = folder.newFolder(name)
        return open(directory) to directory
    }

    @After
    fun closeStorages() {
        runBlocking { opened.forEach { runCatching { it.close() } } }
        File(context.cacheDir, "audio").deleteRecursively()
    }

    protected fun documentDirectory(id: String, from: File = root): File = File(from, "documents/$id")

    protected fun newDocument(
        title: String = "Un article",
        blocks: Int = 10,
        withImages: Boolean = false,
        withOriginal: Boolean = false,
        content: DocumentContent = sampleContent(blocks, image = if (withImages) "pic1.png" else null),
        stats: DocStats = DocStats(wordCount = 120, sectionCount = 2, headingCount = 2, paragraphCount = 8, hasAbstract = true),
    ): NewDocument {
        val work = folder.newFolder()
        val images =
            if (withImages) {
                File(work, "images").apply {
                    mkdirs()
                    File(this, "pic1.png").writeBytes(byteArrayOf(1, 2, 3, 4, 5))
                    File(this, "cover.jpg").writeBytes(byteArrayOf(9, 8, 7))
                    File(this, "sub").mkdirs()
                    File(this, "sub/deep.png").writeBytes(byteArrayOf(6, 6, 6))
                }
            } else {
                null
            }
        val original = if (withOriginal) File(work, "source.pdf").apply { writeBytes("%PDF-1.4 fake original".toByteArray()) } else null
        return NewDocument(
            title = title,
            author = "Marie Curie",
            language = "fr",
            format = if (withOriginal) DocFormat.PDF else DocFormat.EPUB,
            source = SourceKind.FILE,
            sourceLabel = "$title.pdf",
            detectedType = DocType.SCIENTIFIC_ARTICLE,
            stats = stats,
            pageCount = if (withOriginal) 12 else null,
            content = content,
            warnings = emptySet(),
            imagesDir = images,
            cover = if (withImages) "cover.jpg" else null,
            original = original,
        )
    }

    protected suspend fun addDocument(title: String = "Un article", blocks: Int = 10, withImages: Boolean = false, withOriginal: Boolean = false): DocumentInfo =
        data.documents.add(newDocument(title, blocks, withImages, withOriginal))

    protected fun question(documentId: String, text: String = "Quelle est l'idée principale ?", block: Int = 1, flagged: Boolean = false): Question =
        Question(
            documentId = documentId,
            section = 0,
            kind = QuestionKind.CONCEPTUAL,
            origin = AiEngineKind.RULES,
            text = text,
            answer = "Le survol aide à retenir l'essentiel.",
            passage = Passage(block, 0, 25),
            quote = "Le survol aide à retenir",
            flagged = flagged,
        )
}

/** A small document in French: one heading, then paragraphs. */
fun sampleContent(blocks: Int = 10, image: String? = null): DocumentContent {
    val list =
        List(blocks) { index ->
            when {
                index == 0 -> Block(index, BlockKind.HEADING, "Titre du document", listOf(0), level = 1)
                image != null && index == 2 -> Block(index, BlockKind.IMAGE, "Schéma", listOf(0), image = image)
                else -> Block(index, BlockKind.PARAGRAPH, "Paragraphe numéro $index. Il contient deux phrases, dont une avec des accents : été, œuvre, « guillemets ».", listOf(0, 24))
            }
        }
    return DocumentContent(
        blocks = list,
        sections = listOf(Section(0, "Titre du document", 1, SectionRole.BODY, 0, (blocks - 1).coerceAtLeast(0), blocks * 12)),
    )
}
