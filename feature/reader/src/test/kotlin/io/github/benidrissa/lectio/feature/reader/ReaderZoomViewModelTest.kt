package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The zoom side of the reader's view model: the one-time hint and the picture viewer's state. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderZoomViewModelTest {
    private val scopes = ArrayList<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private fun vmTest(body: suspend TestScope.() -> Unit): TestResult =
        runTest {
            try {
                body()
            } finally {
                scopes.forEach { it.cancel() }
                scopes.clear()
            }
        }

    private inner class Harness(testScope: TestScope, val graph: FakeGraph = FakeGraph()) {
        private val scheduler = testScope.testScheduler
        private val dispatcher = StandardTestDispatcher(scheduler)
        val vm: ReaderViewModel

        init {
            val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes.add(it) }
            vm =
                ReaderViewModel(
                    Samples.ARTICLE_ID, null, null,
                    graph.documents, graph.coach, graph.sessions, graph.questions, graph.audio, graph.voices, graph.pronunciation, graph.settings,
                    translator = graph.translator, ai = graph.ai,
                    scopeOverride = scope, compute = dispatcher, zoomHintDelayMillis = 4000,
                )
            run()
        }

        val state: ReaderState get() = vm.state.value

        fun run(millis: Long = 0) {
            scheduler.advanceTimeBy(millis)
            scheduler.runCurrent()
        }
    }

    @Test
    fun theHintAppearsOnceAfterAFewSecondsAndIsRememberedAsSeen() =
        vmTest {
            val h = Harness(this)
            assertNull("not at once", h.state.notice)
            h.run(3900)
            assertNull(h.state.notice)
            h.run(200)
            assertEquals(ReaderNotice.ZOOM_HINT, h.state.notice)
            assertFalse("not seen while it has not stayed up", AppSettings.HINT_READER_ZOOM in h.graph.settings.state.value.hintsSeen)
            h.vm.clearNotice(h.state.noticeToken)
            h.run()
            assertTrue(AppSettings.HINT_READER_ZOOM in h.graph.settings.state.value.hintsSeen)
        }

    @Test
    fun aSheetOpenAtTheTimeMakesTheHintWaitInsteadOfSpendingIt() =
        vmTest {
            val h = Harness(this)
            h.vm.showMarks(emptyList())
            h.run(4100)
            assertNull("under the sheet it would not be seen", h.state.notice)
            assertFalse(AppSettings.HINT_READER_ZOOM in h.graph.settings.state.value.hintsSeen)
            h.vm.closeSheet()
            h.run(4100)
            assertEquals(ReaderNotice.ZOOM_HINT, h.state.notice)
        }

    @Test
    fun aScreenReaderMeansNoHint() =
        vmTest {
            val h = Harness(this)
            h.vm.onTouchExploration(true)
            h.run(10_000)
            assertNull(h.state.notice)
            assertFalse(AppSettings.HINT_READER_ZOOM in h.graph.settings.state.value.hintsSeen)
        }

    @Test
    fun aHintAlreadySeenIsNotShownAgain() =
        vmTest {
            val graph = FakeGraph()
            graph.settings.state.value = graph.settings.state.value.copy(hintsSeen = setOf(AppSettings.HINT_READER_ZOOM))
            val h = Harness(this, graph)
            h.run(10_000)
            assertNull(h.state.notice)
        }

    @Test
    fun theFirstPinchMarksTheHintAsSeenAndTakesItDown() =
        vmTest {
            val h = Harness(this)
            h.run(4100)
            assertEquals(ReaderNotice.ZOOM_HINT, h.state.notice)
            h.vm.onPinched()
            h.run()
            assertNull(h.state.notice)
            assertTrue(AppSettings.HINT_READER_ZOOM in h.graph.settings.state.value.hintsSeen)
        }

    @Test
    fun aPinchBeforeTheHintMeansTheHintNeverComes() =
        vmTest {
            val h = Harness(this)
            h.vm.onPinched()
            h.run(10_000)
            assertNull(h.state.notice)
            assertTrue(AppSettings.HINT_READER_ZOOM in h.graph.settings.state.value.hintsSeen)
        }

    @Test
    fun theViewerOpensOnABlockAndClosesAgain() =
        vmTest {
            val h = Harness(this)
            assertNull(h.state.viewer)
            h.vm.openViewer(8)
            assertEquals(8, h.state.viewer)
            h.vm.closeViewer()
            assertNull(h.state.viewer)
            assertFalse(h.state.showOriginal)
        }
}
