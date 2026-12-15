package io.github.benidrissa.lectio.feature.tutor

import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.ChapterPages
import io.github.benidrissa.lectio.model.CloudFiles
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.SocraticPages
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.tutor.SocraticLimits
import io.github.benidrissa.lectio.tutor.SocraticTutor
import io.github.benidrissa.lectio.tutor.SocraticUnit
import io.github.benidrissa.lectio.tutor.SocraticUnits
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The service as a place that keeps files: what was deposited, what it still holds, and a failure when the test asks for one. */
internal class FakeFiles : CloudFiles {
    /** Each deposit: the name it was given, how long it is kept, and whether the file was there to be read. */
    val deposits = ArrayList<Triple<String, Int, Boolean>>()

    /** What each deposit was said to be: a PDF, a picture. */
    val types = ArrayList<String>()
    val held = HashSet<String>()
    val asked = ArrayList<String>()
    var failure: LlmException? = null

    /** When set, a deposit waits for it. */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun deposit(file: File, name: String, keepDays: Int, type: String): String {
        gate?.await()
        failure?.let { throw it }
        deposits.add(Triple(name, keepDays, file.isFile && file.length() > 0))
        types.add(type)
        return "file_${deposits.size}".also { held.add(it) }
    }

    override suspend fun holds(fileId: String): Boolean {
        asked.add(fileId)
        failure?.let { throw it }
        return fileId in held
    }
}

/** Cuts nothing: it writes a small file where the pages would be, and remembers what it was asked. */
internal class FakeChapterPages(private val directory: File) : ChapterPages {
    val cuts = ArrayList<Triple<String, Int, Int>>()
    val files = ArrayList<File>()
    var impossible = false

    /** When set, a cut waits for it: a large book takes its time. */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun cut(originalPath: String, first: Int, last: Int): File? {
        cuts.add(Triple(originalPath, first, last))
        val number = cuts.size
        gate?.await()
        if (impossible) return null
        return File(directory, "pages-$number.pdf").apply { writeText("%PDF-1.4") }.also { files.add(it) }
    }
}

/** The Socratic tutor given the original pages of a chapter: offered, deposited once, named ever after, and never sent by surprise. */
@OptIn(ExperimentalCoroutinesApi::class)
class SocraticPagesTest {
    @get:Rule val temp = TemporaryFolder()

    private val graph = FakeGraph()
    private val ai = ScriptedAi(graph.ai)
    private val files = FakeFiles()
    private lateinit var cutter: FakeChapterPages
    private val replies = ArrayDeque<String>()
    private var clock = 1_000L

    /** The chapter that holds a formula, and one that is plain text. */
    private lateinit var figures: SocraticUnit
    private lateinit var plain: SocraticUnit

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        cutter = FakeChapterPages(temp.root)
        graph.ai.set(CloudReady)
        ai.answer = { replies.removeFirstOrNull() ?: "Poursuivons.\n[idée 1/3]" }
        // The sample article as a PDF of ten pages that kept its original: three blocks to a page, and a formula in its first chapter.
        val sample = kotlinx.coroutines.runBlocking { graph.documents.content(ArticleId) }
        val units = SocraticUnits.of(sample, FineCut)
        val formula = (units[0].firstBlock..units[0].lastBlock).first { sample.blocks[it].kind == BlockKind.PARAGRAPH }
        graph.documents.contents[ArticleId] =
            sample.copy(blocks = sample.blocks.map { block -> block.copy(page = 1 + block.index / 3, kind = if (block.index == formula) BlockKind.FORMULA else block.kind) })
        book(onThisPhone = true)
        val content = graph.documents.contents.getValue(ArticleId)
        val cut = SocraticUnits.of(content, FineCut)
        figures = cut[0]
        plain = cut.first { !SocraticUnits.needsPages(content, it) }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** Whether the original PDF of the book is on this phone. */
    private fun book(onThisPhone: Boolean) {
        graph.documents.all.value = graph.documents.all.value.map { if (it.id == ArticleId) it.copy(originalPath = if (onThisPhone) "/books/article.pdf" else null, pageCount = 10) else it }
    }

    private fun TestScope.viewModelOf(): SocraticViewModel {
        val tutor = SocraticTutor(ai, SocraticLimits(), phoneOnly = { graph.ai.status.value.preference == AiPreference.LOCAL_ONLY })
        val viewModel =
            SocraticViewModel(
                ArticleId,
                graph.documents,
                ai,
                graph.socratic,
                tutor,
                now = { clock++ },
                cut = FineCut,
                chapterPages = cutter,
                files = files,
                sizeOf = { 2_000_000 },
            )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { } }
        return viewModel
    }

    private fun pagesOf(unit: SocraticUnit): IntRange = SocraticUnits.pages(graph.documents.contents.getValue(ArticleId), unit)!!

    private suspend fun kept(unit: SocraticUnit) = graph.socratic.read(ArticleId).chapters[unit.key]

    @Test
    fun `a chapter with a formula is offered with its pages, a chapter of plain text without them unless the person asks`() =
        runTest {
            val viewModel = viewModelOf()
            viewModel.open(figures.key)
            val offer = viewModel.state.value.open?.pages
            assertNotNull(offer)
            offer!!
            assertEquals(pagesOf(figures), offer.first..offer.last)
            assertTrue("proposed where the text alone would leave the tutor blind", offer.chosen)
            // A tenth of the book for each page: about what will be sent.
            assertEquals(200_000L * offer.count, offer.bytes)

            viewModel.open(plain.key)
            assertFalse(viewModel.state.value.open!!.pages!!.chosen)
            viewModel.choosePages(true)
            assertTrue(viewModel.state.value.open!!.pages!!.chosen)
            // The choice holds while the person looks elsewhere.
            viewModel.open(figures.key)
            viewModel.choosePages(false)
            viewModel.close()
            viewModel.open(plain.key)
            assertTrue(viewModel.state.value.open!!.pages!!.chosen)
            viewModel.open(figures.key)
            assertFalse(viewModel.state.value.open!!.pages!!.chosen)

            // Looking and choosing cut nothing, deposit nothing, ask nothing.
            assertTrue(cutter.cuts.isEmpty())
            assertTrue(files.deposits.isEmpty())
            assertTrue(files.asked.isEmpty())
            assertTrue(ai.requests.isEmpty())
        }

    @Test
    fun `a document that did not keep its original, or has no pages, offers none`() =
        runTest {
            book(onThisPhone = false)
            val without = viewModelOf()
            without.open(figures.key)
            assertNull(without.state.value.open!!.pages)

            book(onThisPhone = true)
            val sample = graph.documents.contents.getValue(ArticleId)
            graph.documents.contents[ArticleId] = sample.copy(blocks = sample.blocks.map { it.copy(page = null) })
            val unpaged = viewModelOf()
            unpaged.open(figures.key)
            assertNull(unpaged.state.value.open!!.pages)
            unpaged.start()
            assertTrue(cutter.cuts.isEmpty())
            assertTrue(ai.requests.single().documents.isEmpty())
        }

    @Test
    fun `starting with the pages cuts them, deposits them once, and every message names the deposit`() =
        runTest {
            replies.add(FirstAnswer)
            val viewModel = viewModelOf()
            viewModel.open(figures.key)
            viewModel.start()

            val range = pagesOf(figures)
            assertEquals(listOf(Triple("/books/article.pdf", range.first, range.last)), cutter.cuts)
            // Kept thirty days at the service, under a name that says nothing of the book; the file was there to be read, and is gone.
            assertEquals(listOf(Triple("pages-${range.first}-${range.last}.pdf", 30, true)), files.deposits)
            assertFalse(cutter.files.single().exists())

            val first = ai.requests.single()
            assertEquals(listOf("file_1"), first.documents.map { it.fileId })
            assertTrue(first.system.orEmpty().contains("Les pages d'origine du chapitre sont jointes"))
            val chapter = kept(figures)!!
            assertEquals(SocraticPages(range.first, range.last, "file_1"), chapter.pages)
            assertEquals(2, chapter.turns.size)
            val open = viewModel.state.value.open!!
            assertEquals(ChapterStatus.STARTED, open.status)
            assertFalse(open.depositing)
            assertNull("a chapter that is started no longer offers the choice", open.pages)

            // The next message sends no page and asks nothing about the deposit: it was seen a moment ago.
            viewModel.onDraft("On gagne du temps")
            viewModel.send()
            assertEquals(1, cutter.cuts.size)
            assertEquals(1, files.deposits.size)
            assertTrue(files.asked.isEmpty())
            assertEquals(first.documents, ai.requests[1].documents)
            assertEquals(first.system, ai.requests[1].system)
            assertEquals(4, kept(figures)!!.turns.size)
        }

    @Test
    fun `the page of the chapter says that the pages are on their way before the tutor is asked anything`() =
        runTest {
            files.gate = CompletableDeferred()
            val viewModel = viewModelOf()
            viewModel.open(figures.key)
            viewModel.start()
            val waiting = viewModel.state.value.open!!
            assertTrue(waiting.waiting)
            assertTrue(waiting.depositing)
            assertTrue(ai.requests.isEmpty())

            files.gate!!.complete(Unit)
            val after = viewModel.state.value.open!!
            assertFalse(after.depositing)
            assertEquals(1, ai.requests.size)
        }

    @Test
    fun `a chapter started on the text alone carries no file, and stays so`() =
        runTest {
            replies.add(FirstAnswer)
            val viewModel = viewModelOf()
            viewModel.open(figures.key)
            viewModel.choosePages(false)
            viewModel.start()
            assertTrue(cutter.cuts.isEmpty())
            assertTrue(files.deposits.isEmpty())
            assertTrue(ai.requests.single().documents.isEmpty())
            assertNull(kept(figures)!!.pages)

            viewModel.onDraft("On gagne du temps")
            viewModel.send()
            assertTrue(ai.requests[1].documents.isEmpty())
            assertTrue(cutter.cuts.isEmpty())
        }

    @Test
    fun `another visit, or another phone, names the deposit it finds and sends nothing again`() =
        runTest {
            replies.add(FirstAnswer)
            val first = viewModelOf()
            first.open(figures.key)
            first.start()
            assertEquals(1, files.deposits.size)

            // The same conversation, come back through the store as it would through the synchronisation, on a phone without the book.
            book(onThisPhone = false)
            val second = viewModelOf()
            second.open(figures.key)
            assertEquals(ChapterStatus.STARTED, second.state.value.open?.status)
            second.onDraft("On gagne du temps")
            second.send()
            // The service is asked once whether it still holds the pages, then no more during the visit.
            assertEquals(listOf("file_1"), files.asked)
            assertEquals(1, cutter.cuts.size)
            assertEquals(1, files.deposits.size)
            assertEquals(listOf("file_1"), ai.requests.last().documents.map { it.fileId })
            assertNull(second.state.value.open?.error)

            second.onDraft("Les idées importantes")
            second.send()
            assertEquals(listOf("file_1"), files.asked)
            assertEquals(listOf("file_1"), ai.requests.last().documents.map { it.fileId })
        }

    @Test
    fun `a deposit the service no longer keeps is made again from the book, and the conversation goes on with the new one`() =
        runTest {
            replies.add(FirstAnswer)
            val first = viewModelOf()
            first.open(figures.key)
            first.start()
            val before = kept(figures)!!

            // Thirty days later the service has erased the pages.
            files.held.clear()
            val second = viewModelOf()
            second.open(figures.key)
            second.onDraft("On gagne du temps")
            second.send()
            assertEquals(listOf("file_1"), files.asked)
            assertEquals(2, cutter.cuts.size)
            assertEquals(2, files.deposits.size)
            assertEquals(listOf("file_2"), ai.requests.last().documents.map { it.fileId })
            val after = kept(figures)!!
            assertEquals("file_2", after.pages?.fileId)
            assertEquals(before.pages?.first, after.pages?.first)
            assertEquals(4, after.turns.size)
            assertTrue("the conversation with the new deposit is the later one", after.updatedAt > before.updatedAt)
            assertFalse(cutter.files.last().exists())
        }

    @Test
    fun `pages that are gone on a phone without the book are said to be, and the message stays in the field`() =
        runTest {
            replies.add(FirstAnswer)
            val first = viewModelOf()
            first.open(figures.key)
            first.start()
            val requests = ai.requests.size

            files.held.clear()
            book(onThisPhone = false)
            val second = viewModelOf()
            second.open(figures.key)
            second.onDraft("On gagne du temps")
            second.send()
            val open = second.state.value.open!!
            assertEquals(PagesTrouble.LOST, open.error?.pages)
            assertTrue(open.error!!.kept)
            assertEquals("On gagne du temps", second.draft)
            // Nothing was sent to the tutor, and the conversation is as it was.
            assertEquals(requests, ai.requests.size)
            assertEquals(2, kept(figures)!!.turns.size)
            assertEquals(ChapterStatus.STARTED, open.status)
        }

    @Test
    fun `pages that are gone and cannot be cut again from a book that is there are said so, and the chapter starts again on the text at once`() =
        runTest {
            replies.add(FirstAnswer)
            val first = viewModelOf()
            first.open(figures.key)
            first.start()

            // The service has erased the pages, and the book's file no longer lets itself be cut (damaged, locked, no room left).
            files.held.clear()
            cutter.impossible = true
            val second = viewModelOf()
            second.open(figures.key)
            second.onDraft("On gagne du temps")
            second.send()
            val open = second.state.value.open!!
            assertEquals(PagesTrouble.LOST, open.error?.pages)
            assertEquals("On gagne du temps", second.draft)
            assertEquals(1, files.deposits.size)
            assertEquals(1, ai.requests.size)

            // Starting again offers the chapter on the text alone, as the screen said: the first try goes through.
            second.restart()
            val again = second.state.value.open!!
            assertEquals(ChapterStatus.NEW, again.status)
            assertFalse(again.pages!!.chosen)
            replies.add(FirstAnswer)
            second.start()
            assertEquals(ChapterStatus.STARTED, second.state.value.open?.status)
            assertTrue(ai.requests.last().documents.isEmpty())
            assertNull(second.state.value.open?.error)
        }

    @Test
    fun `after an answer that failed the service is asked about the deposit again, and a deposit that is gone is made anew`() =
        runTest {
            replies.add(FirstAnswer)
            val viewModel = viewModelOf()
            viewModel.open(figures.key)
            viewModel.start()
            assertTrue(files.asked.isEmpty())

            // The service erased the pages in the middle of the visit: the request that names them fails.
            files.held.clear()
            graph.ai.failure = LlmException(LlmFailure.OTHER, "Le service a refusé la demande.")
            viewModel.onDraft("On gagne du temps")
            viewModel.send()
            assertEquals("Le service a refusé la demande.", viewModel.state.value.open?.error?.message)
            assertEquals("On gagne du temps", viewModel.draft)

            // The next try does not take the deposit for granted.
            graph.ai.failure = null
            viewModel.dismissError()
            viewModel.send()
            assertEquals(listOf("file_1"), files.asked)
            assertEquals(2, files.deposits.size)
            assertEquals(listOf("file_2"), ai.requests.last().documents.map { it.fileId })
            assertEquals("file_2", kept(figures)?.pages?.fileId)
            assertNull(viewModel.state.value.open?.error)
        }

    @Test
    fun `pages that are not the chapter's own are neither named nor sent, whatever a kept conversation says`() =
        runTest {
            replies.add(FirstAnswer)
            val first = viewModelOf()
            first.open(figures.key)
            first.start()
            val requests = ai.requests.size

            // The conversation comes back from another device naming other pages, and a deposit the service does hold.
            files.held.add("file_other")
            val own = pagesOf(figures)
            graph.socratic.update(ArticleId) { all ->
                all.copy(chapters = all.chapters.mapValues { (_, chapter) -> chapter.copy(pages = SocraticPages(own.first, own.last + 3, "file_other")) })
            }
            val second = viewModelOf()
            second.open(figures.key)
            second.onDraft("On gagne du temps")
            second.send()
            assertEquals(PagesTrouble.LOST, second.state.value.open?.error?.pages)
            assertEquals(requests, ai.requests.size)
            assertEquals(1, cutter.cuts.size)
            assertEquals(1, files.deposits.size)
            assertTrue("the service is not even asked about it", files.asked.isEmpty())
        }

    @Test
    fun `a chapter started again while its pages are on their way leaves no file of them on the phone`() =
        runTest {
            files.gate = CompletableDeferred()
            val viewModel = viewModelOf()
            viewModel.open(figures.key)
            viewModel.start()
            val file = cutter.files.single()
            assertTrue(file.exists())

            viewModel.restart()
            assertFalse(file.exists())
            assertTrue(files.deposits.isEmpty())
            assertTrue(ai.requests.isEmpty())
            val open = viewModel.state.value.open!!
            assertEquals(ChapterStatus.NEW, open.status)
            assertFalse(open.depositing)
            assertFalse(open.waiting)
        }

    @Test
    fun `a chapter started again while its pages are being cut is not told afterwards that they could not be`() =
        runTest {
            cutter.gate = CompletableDeferred()
            cutter.impossible = true
            val viewModel = viewModelOf()
            viewModel.open(figures.key)
            viewModel.start()
            assertTrue(viewModel.state.value.open!!.depositing)

            // The person starts the chapter again; the cut, which cannot be stopped half-way, ends after that, on a failure.
            viewModel.restart()
            cutter.gate!!.complete(Unit)
            val open = viewModel.state.value.open!!
            assertNull("the failure of a cut nobody waits for is not news", open.error)
            assertEquals(ChapterStatus.NEW, open.status)
            assertFalse(open.depositing)
            assertTrue("the person's choice is as they left it", open.pages!!.chosen)
            assertTrue(files.deposits.isEmpty())
            assertTrue(ai.requests.isEmpty())
        }

    @Test
    fun `a deposit given up does not hide the one that follows it`() =
        runTest {
            cutter.gate = CompletableDeferred()
            val viewModel = viewModelOf()
            viewModel.open(figures.key)
            viewModel.start()
            viewModel.restart()

            // A second start while the first cut is still ending: its pages are on their way, and the screen keeps saying so.
            val first = cutter.gate!!
            cutter.gate = CompletableDeferred()
            files.gate = CompletableDeferred()
            viewModel.start()
            assertTrue(viewModel.state.value.open!!.depositing)
            first.complete(Unit)
            assertTrue("the earlier cut ending does not clear the later one's state", viewModel.state.value.open!!.depositing)
            assertFalse("what the cut given up left is deleted", cutter.files.first().exists())

            cutter.gate!!.complete(Unit)
            replies.add(FirstAnswer)
            files.gate!!.complete(Unit)
            val open = viewModel.state.value.open!!
            assertFalse(open.depositing)
            assertEquals(1, files.deposits.size)
            assertEquals(ChapterStatus.STARTED, open.status)
        }

    @Test
    fun `when the pages cannot be cut nothing is sent, and the chapter can start on the text alone`() =
        runTest {
            cutter.impossible = true
            val viewModel = viewModelOf()
            viewModel.open(figures.key)
            viewModel.start()
            val open = viewModel.state.value.open!!
            assertEquals(PagesTrouble.NOT_CUT, open.error?.pages)
            assertEquals(ChapterStatus.NEW, open.status)
            assertFalse(open.waiting)
            assertTrue(files.deposits.isEmpty())
            assertTrue(ai.requests.isEmpty())
            assertNull(kept(figures))
            // The choice is turned off for the person to see; starting again is theirs to do.
            assertFalse(open.pages!!.chosen)

            replies.add(FirstAnswer)
            viewModel.start()
            assertTrue(ai.requests.single().documents.isEmpty())
            assertNull(kept(figures)!!.pages)
            assertEquals(ChapterStatus.STARTED, viewModel.state.value.open?.status)
        }

    @Test
    fun `a deposit that fails asks the tutor nothing, and one that succeeded is not paid a second time when the answer fails`() =
        runTest {
            files.failure = LlmException(LlmFailure.NETWORK, "Pas de réseau.")
            val viewModel = viewModelOf()
            viewModel.open(figures.key)
            viewModel.start()
            var open = viewModel.state.value.open!!
            assertEquals("Pas de réseau.", open.error?.message)
            assertNull(open.error?.pages)
            assertEquals(ChapterStatus.NEW, open.status)
            assertTrue(ai.requests.isEmpty())
            assertTrue(files.deposits.isEmpty())
            assertFalse("what was cut does not stay on the phone", cutter.files.single().exists())
            assertNull(kept(figures))
            // The person's choice stands: the network failed, not the pages.
            assertTrue(open.pages!!.chosen)

            // The pages go through, then the tutor does not answer.
            files.failure = null
            graph.ai.failure = LlmException(LlmFailure.NETWORK, "Pas de réseau.")
            viewModel.dismissError()
            viewModel.start()
            open = viewModel.state.value.open!!
            assertEquals(ChapterStatus.NEW, open.status)
            assertEquals(1, files.deposits.size)
            // The name of the deposit is kept though the conversation has not begun.
            assertEquals("file_1", kept(figures)?.pages?.fileId)
            assertTrue(kept(figures)!!.turns.isEmpty())

            graph.ai.failure = null
            replies.add(FirstAnswer)
            viewModel.dismissError()
            viewModel.start()
            assertEquals(1, files.deposits.size)
            assertEquals(2, cutter.cuts.size)
            assertEquals(listOf("file_1"), ai.requests.last().documents.map { it.fileId })
            assertEquals(ChapterStatus.STARTED, viewModel.state.value.open?.status)
            assertEquals("file_1", kept(figures)?.pages?.fileId)
        }

    @Test
    fun `a chapter started again keeps its deposit for the next conversation`() =
        runTest {
            replies.add(FirstAnswer)
            val viewModel = viewModelOf()
            viewModel.open(figures.key)
            viewModel.start()
            viewModel.restart()
            val emptied = kept(figures)!!
            assertTrue(emptied.turns.isEmpty())
            assertEquals("file_1", emptied.pages?.fileId)
            val open = viewModel.state.value.open!!
            assertEquals(ChapterStatus.NEW, open.status)
            assertTrue(open.pages!!.chosen)

            replies.add(FirstAnswer)
            viewModel.start()
            assertEquals(1, cutter.cuts.size)
            assertEquals(1, files.deposits.size)
            assertEquals(listOf("file_1"), ai.requests.last().documents.map { it.fileId })

            // Started again on the text alone, the deposit is no longer the conversation's.
            viewModel.restart()
            viewModel.choosePages(false)
            replies.add(FirstAnswer)
            viewModel.start()
            assertTrue(ai.requests.last().documents.isEmpty())
            assertNull(kept(figures)!!.pages)
        }

    @Test
    fun `a person who chose the phone alone sends no page`() =
        runTest {
            val viewModel = viewModelOf()
            viewModel.open(figures.key)
            graph.ai.set(CloudReady.copy(preference = AiPreference.LOCAL_ONLY))
            viewModel.start()
            assertTrue(cutter.cuts.isEmpty())
            assertTrue(files.deposits.isEmpty())
            assertTrue(files.asked.isEmpty())
            assertTrue(ai.requests.isEmpty())
        }
}
