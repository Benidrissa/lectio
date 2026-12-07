package io.github.benidrissa.lectio.feature.document

import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentRepository
import kotlinx.coroutines.CompletableDeferred
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRepository
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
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
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DocumentViewModelTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModelOf(
        graph: FakeGraph,
        documentId: String = Samples.ARTICLE_ID,
        sessions: SessionRepository = graph.sessions,
        documents: DocumentRepository = graph.documents,
    ): DocumentViewModel {
        val viewModel =
            DocumentViewModel(documentId, documents, graph.coach, sessions, graph.settings, graph.reviews, kotlin.coroutines.EmptyCoroutineContext)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { } }
        return viewModel
    }

    private fun DocumentViewModel.ready(): DocumentUiState.Ready = state.value as DocumentUiState.Ready

    @Test
    fun `opens with the goal and time used last and the suggestion already computed`() =
        runTest {
            val graph = FakeGraph()
            graph.useLast(Goal.RETAIN, 30)
            val ready = viewModelOf(graph).ready()
            assertEquals(Goal.RETAIN, ready.goal)
            assertEquals(30, ready.minutes)
            assertEquals("retain-routine", ready.suggestion.ruleId)
            assertEquals(ready.suggestion.plan, ready.plan)
            assertFalse(ready.modified)
            assertEquals("retain-routine", ready.ruleId)
        }

    @Test
    fun `a time saved by another screen lands on a stop of the slider`() =
        runTest {
            val graph = FakeGraph()
            graph.useLast(Goal.TRIAGE, 20)
            assertEquals(15, viewModelOf(graph).ready().minutes)
        }

    @Test
    fun `a missing document is reported as missing`() =
        runTest {
            val viewModel = viewModelOf(FakeGraph(), documentId = "inconnu")
            assertEquals(DocumentUiState.Missing, viewModel.state.value)
        }

    @Test
    fun `changing the goal or the time recomputes the suggestion at once`() =
        runTest {
            val viewModel = viewModelOf(FakeGraph())
            assertEquals("understand-prequestions", viewModel.ready().suggestion.ruleId)
            viewModel.setGoal(Goal.TRIAGE)
            assertEquals("triage-skim", viewModel.ready().suggestion.ruleId)
            assertEquals(ReadingMode.SKIM, viewModel.ready().plan.reading)
            viewModel.setMinutes(5)
            assertEquals(5, viewModel.ready().minutes)
            assertEquals(5, viewModel.ready().estimatedMinutes)
            viewModel.setMinutes(7)
            assertEquals("snapped to a stop", 5, viewModel.ready().minutes)
        }

    @Test
    fun `changing the type goes to the repository and recomputes, and the detected type is restored with null`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)
            viewModel.setDocType(DocType.NARRATIVE)
            assertEquals(DocType.NARRATIVE, graph.documents.all.value.first { it.id == Samples.ARTICLE_ID }.docType)
            assertEquals("narrative", viewModel.ready().suggestion.ruleId)
            assertTrue(viewModel.ready().plan.isPlainReading)

            viewModel.setDocType(DocType.SCIENTIFIC_ARTICLE)
            val back = graph.documents.all.value.first { it.id == Samples.ARTICLE_ID }
            assertEquals(DocType.SCIENTIFIC_ARTICLE, back.docType)
            assertEquals(back.detectedType, back.docType)
        }

    @Test
    fun `the person's edits are the plan, reviews follow the pre-questions, and the rule is no longer claimed`() =
        runTest {
            val graph = FakeGraph()
            graph.useLast(Goal.RETAIN, 30)
            val viewModel = viewModelOf(graph)
            assertTrue(viewModel.ready().plan.spacedReviews)

            viewModel.setPrequestions(false)
            val edited = viewModel.ready()
            assertFalse(edited.plan.prequestions)
            assertFalse("reviews cannot outlive the pre-questions", edited.plan.spacedReviews)
            assertTrue(edited.modified)
            assertNull(edited.ruleId)
            assertTrue(edited.estimatedMinutes > 0)

            viewModel.setSpacedReviews(true)
            assertFalse("refused while pre-questions are off", viewModel.ready().plan.spacedReviews)

            viewModel.revertToSuggestion()
            assertFalse(viewModel.ready().modified)
            assertEquals("retain-routine", viewModel.ready().ruleId)
        }

    @Test
    fun `editing the plan back to the suggestion's own means following the suggestion again`() =
        runTest {
            val viewModel = viewModelOf(FakeGraph())
            viewModel.setGoal(Goal.TRIAGE)
            assertEquals(ReadingMode.SKIM, viewModel.ready().plan.reading)
            viewModel.setReading(ReadingMode.FULL)
            assertTrue(viewModel.ready().modified)
            viewModel.setReading(ReadingMode.SKIM)
            assertFalse(viewModel.ready().modified)
        }

    @Test
    fun `a new goal drops the edits made to the previous plan`() =
        runTest {
            val viewModel = viewModelOf(FakeGraph())
            viewModel.setListen(true)
            assertTrue(viewModel.ready().plan.listen)
            viewModel.setGoal(Goal.RETAIN)
            assertFalse(viewModel.ready().plan.listen)
            assertFalse(viewModel.ready().modified)
        }

    @Test
    fun `starting keeps the choice as the new default and starts the session with the chosen plan`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)
            viewModel.setGoal(Goal.RETAIN)
            viewModel.setMinutes(60)
            viewModel.setRecall(false)
            var started: Long? = null
            viewModel.start { started = it }

            val session = graph.sessions.all.value.single()
            assertEquals(session.id, started)
            assertEquals(Samples.ARTICLE_ID, session.documentId)
            assertEquals(DocType.SCIENTIFIC_ARTICLE, session.docType)
            assertEquals(Goal.RETAIN, session.goal)
            assertEquals(60, session.minutes)
            assertFalse(session.plan.recall)
            assertTrue(session.plan.prequestions)
            assertNull("the plan was changed, so no rule is claimed", session.ruleId)
            assertEquals(Goal.RETAIN, graph.settings.current().lastGoal)
            assertEquals(60, graph.settings.current().lastMinutes)
            assertFalse(viewModel.ready().starting)
        }

    @Test
    fun `an unchanged suggestion is started under its own rule`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)
            viewModel.start { }
            assertEquals("understand-prequestions", graph.sessions.all.value.single().ruleId)
        }

    @Test
    fun `the type in use, not the detected one, is what the session records`() =
        runTest {
            val graph = FakeGraph()
            val viewModel = viewModelOf(graph)
            viewModel.setDocType(DocType.REPORT)
            viewModel.start { }
            assertEquals(DocType.REPORT, graph.sessions.all.value.single().docType)
        }

    @Test
    fun `an unfinished session is offered, resumed as it was, or closed when starting again`() =
        runTest {
            val graph = FakeGraph()
            val left = graph.leaveUnfinishedSession(Samples.ARTICLE_ID)
            val viewModel = viewModelOf(graph)
            assertEquals(left.id, viewModel.ready().unfinished?.id)

            var resumed: Long? = null
            viewModel.resume { resumed = it }
            assertEquals(left.id, resumed)
            assertEquals("resuming starts nothing", 1, graph.sessions.all.value.size)

            var restarted: Long? = null
            viewModel.start { restarted = it }
            assertEquals(2, graph.sessions.all.value.size)
            assertTrue("the old session is closed", graph.sessions.all.value.first { it.id == left.id }.endedAt != null)
            assertEquals(graph.sessions.all.value.last().id, restarted)
            assertNull(viewModel.ready().unfinished?.takeIf { it.id == left.id })
        }

    @Test
    fun `a session that cannot be created is reported once and starts nothing`() =
        runTest {
            val graph = FakeGraph()
            val failing =
                object : SessionRepository by graph.sessions {
                    override suspend fun start(
                        documentId: String,
                        docType: DocType,
                        goal: Goal,
                        minutes: Int,
                        plan: ReadingPlan,
                        ruleId: String?,
                    ) = throw IllegalStateException("base verrouillée")
                }
            val viewModel = viewModelOf(graph, sessions = failing)
            var started = false
            viewModel.start { started = true }
            assertFalse(started)
            assertTrue(viewModel.ready().startFailed)
            assertFalse("the button works again", viewModel.ready().starting)
            viewModel.startFailureShown()
            assertFalse(viewModel.ready().startFailed)
        }

    @Test
    fun `counts the review cards of this document only`() =
        runTest {
            val graph = FakeGraph()
            graph.reviews.seed()
            assertEquals(3, viewModelOf(graph).ready().cardCount)
            assertEquals(0, viewModelOf(graph, Samples.NOVEL_ID).ready().cardCount)
        }

    @Test
    fun `the evidence of every technique is at hand for the badges`() =
        runTest {
            val ready = viewModelOf(FakeGraph()).ready()
            assertEquals(io.github.benidrissa.lectio.model.Technique.entries.toSet(), ready.evidence.keys)
        }

    // A textbook of 10 chapters of 4 550 words, each with three sections of 1 500 words. Chapter c starts at block 8 (c - 1).
    private fun blockOfSection(chapter: Int, section: Int) = 8 * (chapter - 1) + 2 * section

    @Test
    fun `a short document offers no part and is taken whole`() =
        runTest {
            val ready = viewModelOf(FakeGraph()).ready()
            assertNull(ready.part)
            assertNull(ready.outline)
            assertFalse(ready.partsLoading)
            assertFalse(ready.plan.hasPart)
        }

    @Test
    fun `a long textbook opens on a part chosen for the time, and the suggestion is for that part`() =
        runTest {
            val graph = FakeGraph()
            val book = graph.withTextbook(lastBlock = blockOfSection(5, 2))
            val viewModel = viewModelOf(graph, book.id)
            val ready = viewModel.ready()
            assertNotNull(ready.outline)
            assertEquals("Chapitre 5", ready.part?.title)
            assertFalse(ready.partPicked)
            assertEquals(ready.part?.firstBlock, ready.plan.firstBlock)
            assertEquals(ready.part?.lastBlock, ready.plan.lastBlock)

            // Less time: a part that can still be skimmed in 5 minutes is the section, not the chapter.
            viewModel.setMinutes(5)
            assertEquals("Section 5.2", viewModel.ready().part?.title)
            assertEquals(viewModel.ready().part?.firstBlock, viewModel.ready().plan.firstBlock)
            viewModel.setMinutes(60)
            assertEquals("Chapitre 5", viewModel.ready().part?.title)
        }

    @Test
    fun `a part chosen by the person stays when the time changes, and can be given up`() =
        runTest {
            val graph = FakeGraph()
            val book = graph.withTextbook(lastBlock = blockOfSection(5, 2))
            val viewModel = viewModelOf(graph, book.id)
            val chapter2 = viewModel.ready().outline!!.rows.first { it.title == "Chapitre 2" }
            viewModel.choosePart(chapter2.section)
            viewModel.setMinutes(5)
            assertEquals("Chapitre 2", viewModel.ready().part?.title)
            assertTrue(viewModel.ready().partPicked)

            viewModel.choosePart(null)
            assertNull(viewModel.ready().part)
            assertFalse(viewModel.ready().plan.hasPart)
            assertTrue(viewModel.ready().partPicked)

            viewModel.followProposedPart()
            assertEquals("Section 5.2", viewModel.ready().part?.title)
            assertFalse(viewModel.ready().partPicked)
        }

    @Test
    fun `starting carries the part, also in a plan the person edited`() =
        runTest {
            val graph = FakeGraph()
            val book = graph.withTextbook(lastBlock = blockOfSection(3, 1))
            val viewModel = viewModelOf(graph, book.id)
            viewModel.setListen(true)
            val part = viewModel.ready().part!!
            viewModel.start { }
            val plan = graph.sessions.all.value.single().plan
            assertTrue(plan.listen)
            assertEquals(part.firstBlock, plan.firstBlock)
            assertEquals(part.lastBlock, plan.lastBlock)
        }

    @Test
    fun `an unfinished session is resumed only when it is about the same part`() =
        runTest {
            val graph = FakeGraph()
            val book = graph.withTextbook(lastBlock = blockOfSection(5, 2))
            val viewModel = viewModelOf(graph, book.id)
            val part = viewModel.ready().part!!
            val elsewhere =
                graph.sessions.start(book.id, DocType.TEXTBOOK, Goal.UNDERSTAND, 15, ReadingPlan(firstBlock = 0, lastBlock = 7), null)
            assertNull("a session on another chapter is not offered", viewModel.ready().unfinished)
            val same =
                graph.sessions.start(book.id, DocType.TEXTBOOK, Goal.UNDERSTAND, 15, ReadingPlan(firstBlock = part.firstBlock, lastBlock = part.lastBlock), null)
            assertEquals(same.id, viewModel.ready().unfinished?.id)

            viewModel.choosePart(null)
            assertNull(viewModel.ready().unfinished)
            viewModel.start { }
            assertEquals("restarting on another part closes nothing", null, graph.sessions.all.value.first { it.id == same.id }.endedAt)
            assertNull(graph.sessions.all.value.first { it.id == elsewhere.id }.endedAt)
        }

    @Test
    fun `starting while the structure of a long book is still being read waits for it`() =
        runTest {
            val graph = FakeGraph()
            val book = graph.withTextbook(lastBlock = blockOfSection(5, 2))
            val gate = CompletableDeferred<Unit>()
            val slow =
                object : DocumentRepository by graph.documents {
                    override suspend fun content(id: String) = gate.await().let { graph.documents.content(id) }
                }
            val viewModel = viewModelOf(graph, book.id, documents = slow)
            assertTrue(viewModel.ready().partsLoading)
            var started: Long? = null
            viewModel.start { started = it }
            assertNull("nothing started while the book is read", started)
            assertTrue(graph.sessions.all.value.isEmpty())

            gate.complete(Unit)
            assertNotNull(started)
            val plan = graph.sessions.all.value.single().plan
            assertTrue("the session is on the part, not on the whole book", plan.hasPart)
        }

    @Test
    fun `a book that cannot be read is taken whole instead of blocking the sheet`() =
        runTest {
            val graph = FakeGraph()
            val book = graph.withTextbook()
            val broken =
                object : DocumentRepository by graph.documents {
                    override suspend fun content(id: String) = throw IllegalStateException("fichier illisible")
                }
            val ready = viewModelOf(graph, book.id, documents = broken).ready()
            assertFalse(ready.partsLoading)
            assertNull(ready.part)
            assertNull(ready.outline)
        }
}
