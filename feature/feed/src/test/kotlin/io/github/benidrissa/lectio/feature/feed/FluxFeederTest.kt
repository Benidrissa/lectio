package io.github.benidrissa.lectio.feature.feed

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.QuestionService
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class FluxFeederTest {
    private val graph = FakeGraph()

    private class Call(val documentId: String, val plan: ReadingPlan, val max: Int)

    /** The fake service, which records each call to generate and can be told to write nothing or to fail. */
    private inner class Spy(
        private val inner: QuestionService = graph.questions,
        private val onGenerate: (String) -> Flow<GenerationProgress>? = { null },
    ) : QuestionService by inner {
        val calls = mutableListOf<Call>()
        var providerCalls = 0

        override fun generate(documentId: String, plan: ReadingPlan, maxQuestions: Int): Flow<GenerationProgress> {
            calls += Call(documentId, plan, maxQuestions)
            return onGenerate(documentId) ?: inner.generate(documentId, plan.focus, maxQuestions)
        }

        override fun generate(documentId: String, focus: PlanFocus, maxQuestions: Int): Flow<GenerationProgress> =
            generate(documentId, ReadingPlan(focus = focus), maxQuestions)
    }

    private fun feeder(spy: Spy, scope: kotlinx.coroutines.test.TestScope): FluxFeeder =
        FluxFeeder(graph.documents, { spy.providerCalls++; spy }, UnconfinedTestDispatcher(scope.testScheduler))

    private fun read(id: String, vararg blocks: Int) {
        graph.documents.seen[id] = blocks.toMutableSet()
    }

    @Test
    fun aLibraryWhereNothingWasReadHasNothingToOffer() =
        runTest {
            val spy = Spy()
            val feeder = feeder(spy, this)
            feeder.refresh()
            assertEquals(FeederState.NothingToOffer, feeder.state.value)
        }

    @Test
    fun oneReadDocumentIsReadyWithItsTitleAndTheEngine() =
        runTest {
            graph.questions.currentEngine = AiEngineKind.LOCAL_MODEL
            read(Samples.NOVEL_ID, 3, 4)
            val spy = Spy()
            val feeder = feeder(spy, this)
            feeder.refresh()
            assertEquals(FeederState.Ready(Samples.novel().title, AiEngineKind.LOCAL_MODEL), feeder.state.value)
            assertTrue(spy.calls.isEmpty())
        }

    @Test
    fun nothingIsGeneratedWithoutAPress() =
        runTest {
            read(Samples.ARTICLE_ID, 1)
            val spy = Spy()
            val feeder = feeder(spy, this)
            feeder.refresh()
            assertTrue(spy.calls.isEmpty())
            assertTrue(graph.questions.all.value.isEmpty())
        }

    @Test
    fun aPressGeneratesOnceWithThePlanOfTheSeenBlocksAndTwelve() =
        runTest {
            read(Samples.ARTICLE_ID, 7, 3, 5)
            val spy = Spy()
            val feeder = feeder(spy, this)
            feeder.refresh()
            feeder.press()
            assertEquals(1, spy.calls.size)
            val call = spy.calls.single()
            assertEquals(Samples.ARTICLE_ID, call.documentId)
            assertEquals(3, call.plan.firstBlock)
            assertEquals(7, call.plan.lastBlock)
            assertEquals(12, call.max)
            val done = feeder.state.value as FeederState.Done
            assertEquals(Samples.article().title, done.title)
            assertTrue(done.created > 0)
            assertTrue(graph.questions.all.value.any { it.documentId == Samples.ARTICLE_ID })
        }

    @Test
    fun aSecondPressTakesTheNextReadDocument() =
        runTest {
            read(Samples.ARTICLE_ID, 1)
            read(Samples.NOVEL_ID, 2)
            val spy = Spy()
            val feeder = feeder(spy, this)
            feeder.refresh()
            feeder.press()
            feeder.press()
            assertEquals(listOf(Samples.ARTICLE_ID, Samples.NOVEL_ID), spy.calls.map { it.documentId })
        }

    @Test
    fun anEngineThatCreatesNothingSaysNothingNewAndOffersTheNextDocument() =
        runTest {
            read(Samples.ARTICLE_ID, 1)
            read(Samples.NOVEL_ID, 2)
            val spy = Spy(onGenerate = { flow { emit(GenerationProgress.Done(0, 0, AiEngineKind.RULES)) } })
            val feeder = feeder(spy, this)
            feeder.refresh()
            feeder.press()
            val now = feeder.state.value as FeederState.NothingNew
            assertEquals(Samples.novel().title, now.nextTitle)
            feeder.press()
            assertEquals(Samples.NOVEL_ID, spy.calls.last().documentId)
            assertNull((feeder.state.value as FeederState.NothingNew).nextTitle)
        }

    @Test
    fun aFailingEngineEndsInFailedAndTheSameDocumentStaysForTheNextPress() =
        runTest {
            read(Samples.ARTICLE_ID, 1)
            var fail = true
            val spy = Spy(onGenerate = { if (fail) flow { throw IOException("down") } else null })
            val feeder = feeder(spy, this)
            feeder.refresh()
            feeder.press()
            assertEquals(FeederState.Failed(Samples.article().title, AiEngineKind.RULES), feeder.state.value)
            fail = false
            feeder.press()
            assertEquals(Samples.ARTICLE_ID, spy.calls.last().documentId)
            assertTrue(feeder.state.value is FeederState.Done)
        }

    @Test
    fun aFailedVerdictAndAFailingProviderBothEndInFailed() =
        runTest {
            read(Samples.ARTICLE_ID, 1)
            val failed = Spy(onGenerate = { flow { emit(GenerationProgress.Failed("no")) } })
            val first = feeder(failed, this)
            first.refresh()
            first.press()
            assertTrue(first.state.value is FeederState.Failed)

            var calls = 0
            val second = FluxFeeder(graph.documents, { if (calls++ > 0) throw IllegalStateException("no stack") else failed }, UnconfinedTestDispatcher(testScheduler))
            second.refresh()
            second.press()
            assertTrue(second.state.value is FeederState.Failed)
        }

    @Test
    fun aDocumentWithNoTextIsSetAsideAndTheNextOneIsOffered() =
        runTest {
            read(Samples.ARTICLE_ID, 1)
            read(Samples.NOVEL_ID, 2)
            val spy = Spy(onGenerate = { flow { emit(GenerationProgress.Failed(FluxFeederReasons.NO_TEXT)) } })
            val feeder = feeder(spy, this)
            feeder.refresh()
            feeder.press()
            val now = feeder.state.value as FeederState.Unusable
            assertEquals(FeederState.Why.NO_TEXT, now.why)
            assertEquals(Samples.novel().title, now.nextTitle)
            feeder.press()
            assertEquals(listOf(Samples.ARTICLE_ID, Samples.NOVEL_ID), spy.calls.map { it.documentId })
            assertNull((feeder.state.value as FeederState.Unusable).nextTitle)
        }

    @Test
    fun aMissingDocumentIsSetAsideForGood() =
        runTest {
            read(Samples.ARTICLE_ID, 1)
            val spy = Spy(onGenerate = { flow { emit(GenerationProgress.Failed(FluxFeederReasons.MISSING_DOCUMENT)) } })
            val feeder = feeder(spy, this)
            feeder.refresh()
            feeder.press()
            assertEquals(FeederState.Why.MISSING, (feeder.state.value as FeederState.Unusable).why)
            feeder.press()
            assertEquals(1, spy.calls.size)
        }

    @Test
    fun aPassingFailureKeepsTheSameDocumentForTheNextPress() =
        runTest {
            read(Samples.ARTICLE_ID, 1)
            read(Samples.NOVEL_ID, 2)
            val spy = Spy(onGenerate = { flow { emit(GenerationProgress.Failed("Les questions n'ont pas pu être préparées.")) } })
            val feeder = feeder(spy, this)
            feeder.refresh()
            feeder.press()
            assertTrue(feeder.state.value is FeederState.Failed)
            feeder.press()
            assertEquals(listOf(Samples.ARTICLE_ID, Samples.ARTICLE_ID), spy.calls.map { it.documentId })
        }

    @Test
    fun theCloudAsksBeforeAnythingIsSent() =
        runTest {
            graph.questions.currentEngine = AiEngineKind.CLOUD
            read(Samples.ARTICLE_ID, 1)
            val spy = Spy()
            val feeder = feeder(spy, this)
            feeder.refresh()
            feeder.press()
            assertEquals(FeederState.Ready(Samples.article().title, AiEngineKind.CLOUD, confirming = true), feeder.state.value)
            assertTrue(spy.calls.isEmpty())

            feeder.cancel()
            assertEquals(FeederState.Ready(Samples.article().title, AiEngineKind.CLOUD), feeder.state.value)
            assertTrue(spy.calls.isEmpty())

            feeder.press()
            feeder.confirm()
            assertEquals(1, spy.calls.size)
            assertTrue(feeder.state.value is FeederState.Done)
        }

    @Test
    fun theQuestionServiceIsOnlyAskedForToReadTheEngineAfterTheScreenIsShown() =
        runTest {
            read(Samples.ARTICLE_ID, 1)
            val spy = Spy()
            val feeder = feeder(spy, this)
            assertEquals(0, spy.providerCalls)
            feeder.refresh()
            assertEquals(1, spy.providerCalls)
        }
}
