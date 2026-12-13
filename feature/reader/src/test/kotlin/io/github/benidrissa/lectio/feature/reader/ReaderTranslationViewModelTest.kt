package io.github.benidrissa.lectio.feature.reader

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AiManager
import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.LookupRequest
import io.github.benidrissa.lectio.model.Translator
import io.github.benidrissa.lectio.model.WordMeaning
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import io.github.benidrissa.lectio.model.TranslationAvailability
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationException
import io.github.benidrissa.lectio.model.TranslationFailure
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationHint
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The translation side of the reader's view model, against `FakeTranslator`: nothing here touches a network or needs a key. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderTranslationViewModelTest {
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

    private inner class Harness(
        testScope: TestScope,
        val graph: FakeGraph = FakeGraph(),
        documentId: String = Samples.ARTICLE_ID,
        translatorOverride: Translator? = null,
        aiOverride: AiManager? = null,
        /** The person has already said yes to the cloud for translation (the first-use confirmation); false for a person who only agreed for questions. */
        noteSeen: Boolean = true,
    ) {
        private val scheduler = testScope.testScheduler
        private val dispatcher = StandardTestDispatcher(scheduler)
        val vm: ReaderViewModel
        val translator get() = graph.translator

        init {
            if (noteSeen) graph.settings.state.value = graph.settings.state.value.copy(hintsSeen = graph.settings.state.value.hintsSeen + AppSettings.HINT_TRANSLATION_NOTE)
            val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes.add(it) }
            vm =
                ReaderViewModel(
                    documentId, null, null,
                    graph.documents, graph.coach, graph.sessions, graph.questions, graph.audio, graph.voices, graph.pronunciation, graph.settings,
                    translator = translatorOverride ?: graph.translator, ai = aiOverride ?: graph.ai,
                    scopeOverride = scope, compute = dispatcher,
                )
            run()
            vm.setInFront(true)
            run()
        }

        val state: ReaderState get() = vm.state.value

        fun run(millis: Long = 0) {
            scheduler.advanceTimeBy(millis)
            scheduler.runCurrent()
        }

        fun calls(): List<String> = translator.calls.toList()

        fun display(documentId: String = Samples.ARTICLE_ID): TranslationDisplay = runBlocking { translator.document(documentId).first().display }
    }

    private val id = Samples.ARTICLE_ID

    @Test
    fun openingTheReaderInTheOriginalTouchesNothing() =
        vmTest {
            val h = Harness(this)
            h.vm.onViewport(0, 5)
            h.run(5_000)
            assertEquals(emptyList<String>(), h.calls())
            assertNull(h.state.translation.engine)
        }

    @Test
    fun theDisplayIsStoredPerDocument() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.BOTH)
            h.run()
            assertEquals(TranslationDisplay.BOTH, h.display())
            assertEquals(TranslationDisplay.BOTH, h.state.translation.doc.display)
            assertEquals(TranslationDisplay.ORIGINAL, h.display(Samples.NOVEL_ID))
            assertTrue("setDisplay $id BOTH" in h.calls())
        }

    @Test
    fun theSessionOpensWithTheDirectionOfTheDocumentLanguage() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            assertTrue("open $id FR_TO_EN" in h.calls())
            assertEquals(1, h.translator.sessions.size)
        }

    @Test
    fun followIsCalledOnlyWhileATranslationIsShown() =
        vmTest {
            val h = Harness(this)
            h.vm.onViewport(2, 5)
            h.run()
            assertTrue(h.calls().none { it.startsWith("follow") })

            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            // Showing a translation at once tells the session what is on screen.
            assertTrue("follow $id 2 5" in h.calls())
            h.vm.onViewport(4, 7)
            h.run()
            assertTrue("follow $id 4 7" in h.calls())

            h.vm.setTranslationDisplay(TranslationDisplay.BOTH)
            h.run()
            h.vm.onViewport(6, 9)
            h.run()
            assertTrue("follow $id 6 9" in h.calls())

            h.vm.setTranslationDisplay(TranslationDisplay.ORIGINAL)
            h.run()
            val before = h.calls().count { it.startsWith("follow") }
            h.vm.onViewport(8, 11)
            h.run()
            assertEquals(before, h.calls().count { it.startsWith("follow") })
            // The original costs nothing: the session is closed.
            assertTrue(h.translator.sessions.last().closed)
            assertNull(h.state.translation.engine)
        }

    @Test
    fun followIsNotCalledWhileTheSearchIsOpen() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.onViewport(0, 3)
            h.run()
            h.vm.openSearch()
            h.vm.onViewport(4, 8)
            h.run()
            assertFalse("follow $id 4 8" in h.calls())
            h.vm.closeSearch()
            h.run()
            assertTrue("follow $id 4 8" in h.calls())
        }

    @Test
    fun followIsNotCalledWhileThePlayerOrTheOriginalPagesCoverTheText() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.showPlayer(true)
            h.vm.onViewport(3, 6)
            h.run()
            assertFalse("follow $id 3 6" in h.calls())
            h.vm.showPlayer(false)
            h.run()
            assertTrue("follow $id 3 6" in h.calls())
            h.vm.showOriginal(true)
            h.vm.onViewport(5, 8)
            h.run()
            assertFalse("follow $id 5 8" in h.calls())
        }

    @Test
    fun theSessionIsClosedWhenTheScreenIsLeftAndOpenedAgainWhenItIsBack() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            val first = h.translator.sessions.single()
            assertFalse(first.closed)
            h.vm.setInFront(false)
            h.vm.leave()
            h.run()
            assertTrue(first.closed)
            h.vm.setInFront(true)
            h.run()
            assertEquals(2, h.translator.sessions.size)
            assertFalse(h.translator.sessions.last().closed)
            // Coming back never resumes a stop on its own.
            assertTrue(h.calls().none { it.startsWith("resume") })
        }

    @Test
    fun aCorrectedLanguageReopensTheSessionInTheOtherDirection() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.setDocumentLanguage("en")
            h.run()
            assertTrue("setSourceLanguage $id en" in h.calls())
            assertEquals(2, h.translator.sessions.size)
            assertTrue(h.translator.sessions.first().closed)
            assertEquals(TranslationDirection.EN_TO_FR, h.translator.sessions.last().direction)
            assertEquals(TranslationDirection.EN_TO_FR, h.state.direction)
        }

    @Test
    fun aDocumentInAnotherLanguageAsksForTheLanguageBeforeAnythingIsSent() =
        vmTest {
            val graph = FakeGraph()
            graph.documents.all.value = graph.documents.all.value.map { if (it.id == id) it.copy(language = "de") else it }
            val h = Harness(this, graph)
            assertNull(h.state.direction)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            assertEquals(ReaderSheet.Translation, h.state.sheet)
            assertTrue(h.calls().none { it.startsWith("open") || it.startsWith("setDisplay") })
            h.vm.setDocumentLanguage("fr")
            h.run()
            assertEquals(TranslationDirection.FR_TO_EN, h.state.direction)
        }

    @Test
    fun theLanguageSaidForTheTranslationIsKeptWithADocumentWhoseLanguageWasUnknownAndNeverReplacesAKnownOne() =
        vmTest {
            val unknown = FakeGraph()
            unknown.documents.all.value = unknown.documents.all.value.map { if (it.id == id) it.copy(language = "und") else it }
            val h = Harness(this, unknown)
            h.vm.setDocumentLanguage("en")
            h.run()
            assertEquals("en", unknown.documents.get(id)?.language)
            assertEquals(TranslationDirection.EN_TO_FR, h.state.direction)

            // A language the import recognised stays as it is: the correction is for the translation only.
            val known = FakeGraph()
            val before = known.documents.get(id)?.language
            val k = Harness(this, known)
            k.vm.setDocumentLanguage(if (before == "fr") "en" else "fr")
            k.run()
            assertEquals(before, known.documents.get(id)?.language)
        }

    // ---- first use ----------------------------------------------------------------------------------------------------------

    private fun noCloud(h: Harness, localReady: Boolean = false) {
        h.translator.availability = TranslationAvailability(if (localReady) AiEngineKind.LOCAL_MODEL else null, cloudReady = false, localReady = localReady, hint = TranslationHint.ADD_CLOUD_KEY)
    }

    @Test
    fun withoutAnEngineChoosingATranslationOpensTheFirstUseSheetAndSendsNothing() =
        vmTest {
            val h = Harness(this)
            noCloud(h)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            assertEquals(ReaderSheet.TranslationSetup(AfterSetup(display = TranslationDisplay.TRANSLATION)), h.state.sheet)
            assertEquals(TranslationDisplay.ORIGINAL, h.display())
            assertTrue(h.calls().none { it.startsWith("open") })
        }

    @Test
    fun savingTheKeyAndTheConsentStoresThemThenShowsTheDisplayAsked() =
        vmTest {
            val h = Harness(this)
            noCloud(h)
            h.vm.setTranslationDisplay(TranslationDisplay.BOTH)
            h.run()
            val then = (h.state.sheet as ReaderSheet.TranslationSetup).then
            h.vm.saveCloudForTranslation("sk-ant-test", consent = true, then)
            h.run()
            assertTrue(h.graph.ai.status.value.cloudKeySet)
            assertTrue(h.graph.ai.status.value.cloudConsent)
            assertNull(h.state.sheet)
            assertEquals(TranslationDisplay.BOTH, h.display())
            assertFalse(h.state.settings.translation.phoneOnly)
        }

    @Test
    fun theKeyIsNotStoredWithoutTheConsentOrWithoutAKey() =
        vmTest {
            val h = Harness(this)
            noCloud(h)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            val then = (h.state.sheet as ReaderSheet.TranslationSetup).then
            h.vm.saveCloudForTranslation("sk-ant-test", consent = false, then)
            h.vm.saveCloudForTranslation("   ", consent = true, then)
            h.run()
            assertFalse(h.graph.ai.status.value.cloudKeySet)
            assertFalse(h.graph.ai.status.value.cloudConsent)
            assertTrue(h.state.sheet is ReaderSheet.TranslationSetup)
        }

    @Test
    fun theKeyNeverEntersTheReadersState() =
        vmTest {
            val h = Harness(this)
            noCloud(h)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            val then = (h.state.sheet as ReaderSheet.TranslationSetup).then
            h.vm.saveCloudForTranslation("sk-ant-secret-value", consent = true, then)
            h.run()
            assertFalse(h.state.toString().contains("sk-ant-secret-value"))
        }

    @Test
    fun withoutKeyOrAgreementAModelOnThePhoneTranslatesAtOnceAndNothingIsAsked() =
        vmTest {
            val h = Harness(this)
            noCloud(h, localReady = true)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            assertNull("no first-use sheet", h.state.sheet)
            assertEquals(TranslationDisplay.TRANSLATION, h.display())
            assertTrue("open $id FR_TO_EN" in h.calls())
            assertTrue(h.state.phoneTranslates)
            assertFalse("no agreement was recorded", h.graph.ai.status.value.cloudConsent)
            assertFalse(h.state.settings.translation.phoneOnly)
            // The strip and the sheet offer a key: it opens the first-use sheet.
            h.vm.openTranslationSetup()
            h.run()
            assertTrue(h.state.sheet is ReaderSheet.TranslationSetup)
        }

    @Test
    fun withoutKeyOrAgreementALongPressUsesThePhoneAtOnce() =
        vmTest {
            val h = Harness(this)
            noCloud(h, localReady = true)
            h.vm.onLongPress(4, 5, translated = false)
            h.run()
            assertEquals(ReaderSheet.Peek, h.state.sheet)
            assertTrue(h.calls().any { it.startsWith("translateBlock") })
        }

    @Test
    fun aKeyEnteredInTheFirstUseSheetOfAPhoneReaderHasAgreedByTheSameAct() =
        vmTest {
            val h = Harness(this, noteSeen = false)
            noCloud(h, localReady = true)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.openTranslationSetup()
            h.run()
            h.vm.saveCloudForTranslation("sk-ant-test", true, (h.state.sheet as ReaderSheet.TranslationSetup).then)
            h.run()
            assertTrue(AppSettings.HINT_TRANSLATION_NOTE in h.graph.settings.state.value.hintsSeen)
            assertNull(h.state.sheet)
        }

    // ---- the cloud agreement given before translation existed ---------------------------------------------------------------

    @Test
    fun aStoredKeyAndAgreementDoNotCoverTheFirstTranslationUntilThePersonSaysYes() =
        vmTest {
            val h = Harness(this, noteSeen = false)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run(5_000)
            val sheet = h.state.sheet as ReaderSheet.TranslationSetup
            assertTrue(sheet.confirm)
            assertEquals(TranslationDisplay.ORIGINAL, h.display())
            assertTrue("nothing is sent before the yes: " + h.calls(), h.calls().none { it.startsWith("open") || it.startsWith("follow") || it.startsWith("lookup") || it.startsWith("translateBlock") })
            h.vm.confirmTranslationCloud(sheet.then)
            h.run()
            assertNull(h.state.sheet)
            assertTrue(AppSettings.HINT_TRANSLATION_NOTE in h.graph.settings.state.value.hintsSeen)
            assertEquals(TranslationDisplay.TRANSLATION, h.display())
            assertTrue("open $id FR_TO_EN" in h.calls())
            // It never comes back.
            h.vm.setTranslationDisplay(TranslationDisplay.ORIGINAL)
            h.run()
            h.vm.setTranslationDisplay(TranslationDisplay.BOTH)
            h.run()
            assertNull(h.state.sheet)
            assertEquals(TranslationDisplay.BOTH, h.display())
        }

    @Test
    fun choosingThePhoneOnTheConfirmationSheetTranslatesAtOnceWithoutLeavingTheScreen() =
        vmTest {
            val h = Harness(this, noteSeen = false)
            // The cloud is ready and waits for a yes; a model is installed on the phone too.
            h.translator.availability = h.translator.availability.copy(localReady = true)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run(5_000)
            val sheet = h.state.sheet as ReaderSheet.TranslationSetup
            assertTrue(sheet.confirm)
            // What the fake says once the person has chosen the phone only: the phone's model is the engine.
            h.translator.availability = h.translator.availability.copy(engine = AiEngineKind.LOCAL_MODEL, cloudReady = false)
            h.vm.usePhoneForTranslation(sheet.then)
            h.run(5_000)
            assertNull(h.state.sheet)
            assertTrue(h.graph.settings.state.value.translation.phoneOnly)
            assertFalse("the yes to the cloud was not given", AppSettings.HINT_TRANSLATION_NOTE in h.graph.settings.state.value.hintsSeen)
            assertEquals(TranslationDisplay.TRANSLATION, h.display())
            assertTrue("the translation starts at once: " + h.calls(), "open $id FR_TO_EN" in h.calls())
        }

    @Test
    fun aLongPressBeforeTheConfirmationSendsNothingAndAsksFirst() =
        vmTest {
            val h = Harness(this, noteSeen = false)
            h.vm.onLongPress(4, 5, translated = false)
            h.run(5_000)
            val sheet = h.state.sheet as ReaderSheet.TranslationSetup
            assertTrue(sheet.confirm)
            assertNotNull(sheet.then.peek)
            assertTrue(h.calls().none { it.startsWith("open") || it.startsWith("lookup") || it.startsWith("translateBlock") })
            h.vm.confirmTranslationCloud(sheet.then)
            h.run()
            assertEquals(ReaderSheet.Peek, h.state.sheet)
            assertTrue(h.calls().any { it.startsWith("translateBlock") })
        }

    @Test
    fun aTranslationStoredAsShownDoesNotReachTheCloudBeforeTheConfirmation() =
        vmTest {
            val graph = FakeGraph()
            runBlocking { graph.translator.setDisplay(Samples.ARTICLE_ID, TranslationDisplay.TRANSLATION) }
            val h = Harness(this, graph, noteSeen = false)
            h.vm.onViewport(0, 4)
            h.run(5_000)
            assertTrue("no session reads the document: " + h.calls(), h.calls().none { it.startsWith("open") || it.startsWith("follow") })
            assertTrue((h.state.sheet as ReaderSheet.TranslationSetup).confirm)
            assertEquals(TranslationDisplay.ORIGINAL, h.display())
        }

    @Test
    fun withNeitherAKeyNorAModelTheFirstUseSheetOffersBothWays() =
        vmTest {
            val h = Harness(this, noteSeen = false)
            noCloud(h, localReady = false)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            val sheet = h.state.sheet as ReaderSheet.TranslationSetup
            assertFalse(sheet.confirm)
            assertFalse(sheet.agreementOnly)
            assertTrue(h.calls().none { it.startsWith("open") })
        }

    // ---- problems -----------------------------------------------------------------------------------------------------------

    @Test
    fun everyProblemIsOneCardWithOneOrTwoActionsAndTheFirstIsNeverEmpty() {
        for (problem in TranslationProblem.entries) {
            for (phone in listOf(false, true)) {
                val actions = problemActions(problem, phone)
                assertTrue("$problem", actions.size in 1..2)
                assertEquals("$problem", actions.distinct(), actions)
            }
        }
        assertEquals(listOf(ProblemAction.CONFIGURE, ProblemAction.ORIGINAL), problemActions(TranslationProblem.NO_ENGINE, true))
        assertEquals(listOf(ProblemAction.CONFIGURE, ProblemAction.ORIGINAL), problemActions(TranslationProblem.CONSENT_WITHDRAWN, false))
        assertEquals(ProblemAction.FIX_KEY, problemActions(TranslationProblem.KEY_REFUSED, true).first())
        assertEquals(ProblemAction.RETRY, problemActions(TranslationProblem.BILLING, true).first())
        assertEquals(listOf(ProblemAction.RETRY, ProblemAction.PHONE), problemActions(TranslationProblem.OFFLINE, true))
        assertEquals(listOf(ProblemAction.RETRY, ProblemAction.ORIGINAL), problemActions(TranslationProblem.OFFLINE, false))
        assertEquals(listOf(ProblemAction.RETRY, ProblemAction.PHONE), problemActions(TranslationProblem.SERVICE_BUSY, true))
        assertEquals(listOf(ProblemAction.RETRY, ProblemAction.PHONE), problemActions(TranslationProblem.RATE_LIMITED, true))
        assertEquals(listOf(ProblemAction.CONTINUE, ProblemAction.ORIGINAL), problemActions(TranslationProblem.SPENDING_PAUSE, true))
        assertEquals(listOf(ProblemAction.CHANGE_LANGUAGE, ProblemAction.ORIGINAL), problemActions(TranslationProblem.SAME_LANGUAGE, true))
        assertEquals(listOf(ProblemAction.RETRY, ProblemAction.ORIGINAL), problemActions(TranslationProblem.QUALITY, true))
    }

    @Test
    fun theSessionsProblemReachesTheStateAndGoesWithIt() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            val session = h.translator.sessions.single()
            session.set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.OFFLINE)
            h.run()
            assertEquals(TranslationProblem.OFFLINE, h.state.translation.engine?.problem)
            session.set(phase = TranslationPhase.IDLE, problem = null)
            h.run()
            assertNull(h.state.translation.engine?.problem)
        }

    @Test
    fun aSpendingPauseWaitsForTheButtonAndNothingResumesItOnItsOwn() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.translator.sessions.single().set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.SPENDING_PAUSE, spentUsd = 2.03)
            h.run()
            // Time passes, the person scrolls, turns the phone, leaves and comes back: no resume.
            h.vm.onViewport(3, 6)
            h.run(60_000)
            h.vm.setInFront(false)
            h.vm.leave()
            h.vm.setInFront(true)
            h.run(60_000)
            assertTrue(h.calls().none { it.startsWith("resume") })
            h.translator.sessions.last().set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.SPENDING_PAUSE)
            h.run()
            h.vm.onTranslationProblemAction(ProblemAction.CONTINUE, TranslationProblem.SPENDING_PAUSE)
            h.run()
            assertEquals(1, h.calls().count { it.startsWith("resume") })
        }

    @Test
    fun aTouchOnACardThatShowedAnotherProblemDoesNothing() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            val session = h.translator.sessions.single()
            session.set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.OFFLINE)
            h.run()
            // The person is about to touch « Réessayer » of the OFFLINE card; the spending pause arrives first.
            session.set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.SPENDING_PAUSE, spentUsd = 2.0)
            h.vm.onTranslationProblemAction(ProblemAction.RETRY, TranslationProblem.OFFLINE)
            h.vm.onTranslationProblemAction(ProblemAction.PHONE, TranslationProblem.OFFLINE)
            h.run()
            assertTrue("nothing was accepted: " + h.calls(), h.calls().none { it.startsWith("resume") || it.startsWith("continueOnPhone") })
            assertEquals(TranslationProblem.SPENDING_PAUSE, h.state.translation.engine?.problem)
            // The card for the pause itself does accept it.
            h.vm.onTranslationProblemAction(ProblemAction.CONTINUE, TranslationProblem.SPENDING_PAUSE)
            h.run()
            assertEquals(1, h.calls().count { it.startsWith("resume") })
        }

    @Test
    fun continuingOnThePhoneIsOnlyDoneByTheButton() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.translator.sessions.single().set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.OFFLINE)
            h.run()
            assertTrue(h.calls().none { it.startsWith("continueOnPhone") })
            h.vm.onTranslationProblemAction(ProblemAction.PHONE, TranslationProblem.OFFLINE)
            assertEquals(1, h.calls().count { it.startsWith("continueOnPhone") })
        }

    @Test
    fun aNewKeyAfterARefusalResumesTheStoppedSession() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.translator.sessions.single().set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.KEY_REFUSED)
            h.run()
            h.vm.openTranslationSetup()
            h.run()
            h.vm.saveCloudForTranslation("sk-ant-new", true, AfterSetup())
            h.run()
            assertEquals(1, h.calls().count { it.startsWith("resume") })
            assertNull(h.state.sheet)
        }

    @Test
    fun retranslatingABlockGoesToTheSession() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.retranslate(4)
            assertTrue(h.calls().any { it.startsWith("retranslate") && it.endsWith(" 4") })
        }

    // ---- long press ---------------------------------------------------------------------------------------------------------

    @Test
    fun aLongPressInTheOriginalTranslatesOneBlockAndLooksTheWordUpAndNothingElse() =
        vmTest {
            val h = Harness(this)
            val block = h.state.content!!.blocks[4]
            val offset = block.text.indexOf("revues") + 2
            h.vm.onLongPress(4, offset, translated = false)
            h.run()
            assertEquals(listOf("open $id FR_TO_EN", "translateBlock $id 4", "lookup revues"), h.calls())
            assertEquals(ReaderSheet.Peek, h.state.sheet)
            val peek = h.state.peek!!
            assertEquals(4, peek.block)
            assertEquals("revues", peek.word)
            assertEquals(2, peek.sourceSentence)
            assertTrue(peek.meaning is MeaningState.Done)
            // The display is still the original, and nothing was stored.
            assertEquals(TranslationDisplay.ORIGINAL, h.display())
            assertNotNull(h.state.translation.engine?.view?.get(4))
        }

    @Test
    fun closingThePeekClosesTheSessionWhenTheOriginalIsShown() =
        vmTest {
            val h = Harness(this)
            h.vm.onLongPress(4, 5, translated = false)
            h.run()
            val session = h.translator.sessions.single()
            assertFalse(session.closed)
            h.vm.closeSheet()
            h.run()
            assertTrue(session.closed)
            assertNull(h.state.peek)
            assertNull(h.state.translation.engine)
        }

    @Test
    fun aBlockAlreadyTranslatedIsNotAskedForAgainByALongPress() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.onViewport(3, 5)
            h.run()
            h.vm.onLongPress(4, 5, translated = true)
            h.run()
            assertTrue(h.calls().none { it.startsWith("translateBlock") })
            // On the translation, the word is looked up the other way.
            assertTrue(h.calls().any { it.startsWith("lookup") })
        }

    @Test
    fun aLongPressWithoutAnEngineAsksForOneInTheReaderAndThenShowsThePeek() =
        vmTest {
            val h = Harness(this)
            noCloud(h)
            h.vm.onLongPress(4, 5, translated = false)
            h.run()
            val sheet = h.state.sheet as ReaderSheet.TranslationSetup
            assertNotNull(sheet.then.peek)
            assertTrue(h.calls().none { it.startsWith("open") || it.startsWith("lookup") })
            h.vm.saveCloudForTranslation("sk-ant-test", true, sheet.then)
            h.run()
            assertEquals(ReaderSheet.Peek, h.state.sheet)
            assertTrue(h.calls().any { it.startsWith("translateBlock") })
        }

    @Test
    fun translatingFromHereSetsTheTranslationAndClosesThePeek() =
        vmTest {
            val h = Harness(this)
            h.vm.onLongPress(4, 5, translated = false)
            h.run()
            h.vm.translateFromHere()
            h.run()
            assertEquals(TranslationDisplay.TRANSLATION, h.display())
            assertNull(h.state.sheet)
            assertNull(h.state.peek)
            assertFalse(h.translator.sessions.last().closed)
        }

    @Test
    fun theStripBringsBackTheDisplayLastShown() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.BOTH)
            h.run()
            h.vm.toggleTranslationStrip()
            h.run()
            assertEquals(TranslationDisplay.ORIGINAL, h.display())
            assertTrue(h.state.translation.usedHere)
            h.vm.toggleTranslationStrip()
            h.run()
            assertEquals(TranslationDisplay.BOTH, h.display())
        }

    @Test
    fun theViewModelClosesItsSessionWhenItIsCleared() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            val session = h.translator.sessions.single()
            val clear = ReaderViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }
            clear.invoke(h.vm)
            assertTrue(session.closed)
        }

    // ---- the text is covered ------------------------------------------------------------------------------------------------

    private fun restCount(h: Harness) = h.calls().count { it == "rest $id" }

    @Test
    fun theSessionRestsWhileTheSearchCoversTheTextAndIsToldAgainWhenItIsBack() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.onViewport(0, 3)
            h.run()
            assertEquals(0, restCount(h))
            h.vm.openSearch()
            h.run()
            assertEquals(1, restCount(h))
            // Scrolling under the search does not ask again, and tells the session nothing.
            h.vm.onViewport(4, 8)
            h.vm.onViewport(5, 9)
            h.run()
            assertEquals(1, restCount(h))
            assertFalse("follow $id 4 8" in h.calls())
            h.vm.closeSearch()
            h.run()
            assertTrue("follow $id 5 9" in h.calls())
            h.vm.openSearch()
            h.run()
            assertEquals(2, restCount(h))
            // Never a pause: that is for the spending step, which only the person lifts.
            assertTrue(h.calls().none { it.startsWith("pause") || it.startsWith("resume") })
        }

    @Test
    fun theSessionRestsWhileThePlayerOrTheOriginalPagesCoverTheText() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.onViewport(0, 3)
            h.run()
            h.vm.showPlayer(true)
            h.run()
            assertEquals(1, restCount(h))
            h.vm.showPlayer(false)
            h.run()
            h.vm.showOriginal(true)
            h.run()
            assertEquals(2, restCount(h))
            h.vm.showOriginal(false)
            h.run()
            assertTrue(h.calls().last { it.startsWith("follow") }.startsWith("follow $id 0 3"))
        }

    @Test
    fun theOriginalNeverRestsNorFollows() =
        vmTest {
            val h = Harness(this)
            h.vm.onViewport(0, 3)
            h.vm.openSearch()
            h.vm.showPlayer(true)
            h.run()
            assertTrue(h.calls().isEmpty())
        }

    @Test
    fun leavingTheScreenRestsTheSessionBeforeClosingIt() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.setInFront(false)
            h.vm.leave()
            h.run()
            val calls = h.calls()
            assertTrue(calls.indexOf("rest $id") in 0 until calls.indexOf("close $id"))
        }

    // ---- setup: what it cures, what it asks -----------------------------------------------------------------------------------

    @Test
    fun theFirstUseSheetNeverAcceptsASpendingPause() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.translator.sessions.single().set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.SPENDING_PAUSE, spentUsd = 2.0)
            h.run()
            h.vm.openTranslationSetup()
            h.run()
            h.vm.saveCloudForTranslation("sk-ant-new", true, AfterSetup())
            h.run()
            assertNull(h.state.sheet)
            assertTrue(h.calls().none { it.startsWith("resume") })
            assertEquals(TranslationProblem.SPENDING_PAUSE, h.state.translation.engine?.problem)
        }

    @Test
    fun aWithdrawnAgreementWithAStoredKeyAsksForTheAgreementOnly() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            runBlocking {
                h.graph.ai.setCloudKey("sk-ant-stored")
                h.graph.ai.setCloudConsent(false)
            }
            h.translator.sessions.single().set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.CONSENT_WITHDRAWN)
            h.run()
            h.vm.openTranslationSetup()
            h.run()
            val sheet = h.state.sheet as ReaderSheet.TranslationSetup
            assertTrue(sheet.agreementOnly)
            h.vm.saveCloudForTranslation("", true, sheet.then)
            h.run()
            assertTrue(h.graph.ai.status.value.cloudConsent)
            assertTrue(h.graph.ai.status.value.cloudKeySet)
            assertNull(h.state.sheet)
            assertEquals(1, h.calls().count { it.startsWith("resume") })
        }

    @Test
    fun aRefusedKeyIsAskedForAgainEvenThoughTheAgreementIsGiven() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            runBlocking {
                h.graph.ai.setCloudKey("sk-ant-refused")
                h.graph.ai.setCloudConsent(true)
            }
            h.translator.sessions.single().set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.KEY_REFUSED)
            h.run()
            h.vm.openTranslationSetup()
            h.run()
            val sheet = h.state.sheet as ReaderSheet.TranslationSetup
            assertFalse(sheet.agreementOnly)
            h.vm.saveCloudForTranslation("", true, sheet.then)
            h.run()
            assertTrue("a blank key saves nothing", h.state.sheet is ReaderSheet.TranslationSetup)
        }

    /** An AI manager whose key store does not work: [setCloudKey] throws, or only reports in [AiStatus.lastError] as the real one does. */
    private class BrokenKeyStore(private val inner: AiManager, private val throwing: Boolean) : AiManager by inner {
        private val own = MutableStateFlow(AiStatus())
        override val status: StateFlow<AiStatus> = if (throwing) inner.status else own

        override suspend fun setCloudKey(key: String?) {
            if (throwing) error("keystore") else own.value = own.value.copy(lastError = "La clé n'a pas pu être enregistrée.")
        }
    }

    @Test
    fun whenTheKeyCannotBeSavedTheSheetStaysOpenSaysSoAndNoAgreementIsRecorded() =
        vmTest {
            for (throwing in listOf(true, false)) {
                val graph = FakeGraph()
                val h = Harness(this, graph, aiOverride = BrokenKeyStore(graph.ai, throwing))
                noCloud(h)
                h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
                h.run()
                val then = (h.state.sheet as ReaderSheet.TranslationSetup).then
                h.vm.saveCloudForTranslation("sk-ant-test", true, then)
                h.run()
                val sheet = h.state.sheet as ReaderSheet.TranslationSetup
                assertTrue("throwing=$throwing", sheet.saveFailed)
                assertFalse("throwing=$throwing", graph.ai.status.value.cloudConsent)
                assertEquals("throwing=$throwing", TranslationDisplay.ORIGINAL, h.display())
            }
        }

    // ---- a peek across a stop of the screen -----------------------------------------------------------------------------------

    /** A translator whose word lookup takes a while, so that a test can stop the screen while the meaning is awaited. */
    private class SlowLookup(private val inner: Translator) : Translator by inner {
        val requests = ArrayList<LookupRequest>()

        override suspend fun lookup(request: LookupRequest): Result<WordMeaning> {
            delay(5_000)
            requests.add(request)
            return inner.lookup(request)
        }
    }

    @Test
    fun aPeekOpenWhileTheScreenStopsAndStartsGetsItsMeaningAndItsTranslation() =
        vmTest {
            val graph = FakeGraph()
            val slow = SlowLookup(graph.translator)
            val h = Harness(this, graph, translatorOverride = slow)
            val block = h.state.content!!.blocks[4]
            h.vm.onLongPress(4, block.text.indexOf("revues") + 2, translated = false)
            h.run(100)
            assertTrue(h.state.peek!!.meaning is MeaningState.Loading)
            // Rotation, or the screen locks: stop, then start.
            h.vm.setInFront(false)
            h.vm.leave()
            h.run(100)
            h.vm.setInFront(true)
            h.run(10_000)
            assertEquals(ReaderSheet.Peek, h.state.sheet)
            assertTrue(h.state.peek!!.meaning is MeaningState.Done)
            // The new session was asked for the block again; the lookup was not cancelled, so it was not asked a second time.
            assertEquals(2, h.calls().count { it == "translateBlock $id 4" })
            assertEquals(1, slow.requests.size)
            assertEquals(id, slow.requests.single().documentId)
        }

    @Test
    fun aMeaningAlreadyFoundIsNotLookedUpAgainWhenTheScreenComesBack() =
        vmTest {
            val graph = FakeGraph()
            val h = Harness(this, graph)
            h.vm.onLongPress(4, h.state.content!!.blocks[4].text.indexOf("revues") + 2, translated = false)
            h.run()
            assertTrue(h.state.peek!!.meaning is MeaningState.Done)
            h.vm.setInFront(false)
            h.vm.leave()
            h.run()
            h.vm.setInFront(true)
            h.run()
            assertEquals(1, h.calls().count { it == "lookup revues" })
        }

    @Test
    fun aLongPressPassesTheDocumentToTheLookupSoThatItsCostIsCounted() =
        vmTest {
            val graph = FakeGraph()
            val slow = SlowLookup(graph.translator)
            val h = Harness(this, graph, translatorOverride = slow)
            h.vm.onLongPress(4, 5, translated = false)
            h.run(6_000)
            assertEquals(id, slow.requests.single().documentId)
        }

    @Test
    fun aStoredTranslationWithoutADirectionShowsTheOriginalNotAFadedText() =
        vmTest {
            val graph = FakeGraph()
            graph.documents.all.value = graph.documents.all.value.map { if (it.id == id) it.copy(language = "de") else it }
            runBlocking { graph.translator.setDisplay(id, TranslationDisplay.TRANSLATION) }
            val h = Harness(this, graph)
            h.run()
            assertNull(h.state.direction)
            assertEquals(TranslationDisplay.TRANSLATION, h.state.display)
            assertEquals(TranslationDisplay.ORIGINAL, h.state.shownDisplay)
        }

    // ---- the long press belongs to people who translate ---------------------------------------------------------------------

    private fun hints(h: Harness) = h.graph.settings.state.value.hintsSeen

    @Test
    fun theHintOfUseIsRecordedTheFirstTimeATranslationIsChosenAndNotBefore() =
        vmTest {
            val h = Harness(this)
            assertFalse(AppSettings.HINT_TRANSLATION_USED in h.state.settings.hintsSeen)
            h.vm.setTranslationDisplay(TranslationDisplay.ORIGINAL)
            h.vm.openTranslationSheet()
            h.run()
            assertFalse("the original and the sheet are not a use", AppSettings.HINT_TRANSLATION_USED in hints(h))
            h.vm.setTranslationDisplay(TranslationDisplay.BOTH)
            h.run()
            assertTrue(AppSettings.HINT_TRANSLATION_USED in hints(h))
            assertTrue(AppSettings.HINT_TRANSLATION_USED in h.state.settings.hintsSeen)
        }

    @Test
    fun theHintOfUseIsRecordedByTheConfirmationOfTheFirstCloudTranslation() =
        vmTest {
            val h = Harness(this, noteSeen = false)
            h.vm.onLongPress(4, 5, translated = false)
            h.run(5_000)
            val sheet = h.state.sheet as ReaderSheet.TranslationSetup
            assertTrue(sheet.confirm)
            assertFalse("asking is not using", AppSettings.HINT_TRANSLATION_USED in hints(h))
            h.vm.confirmTranslationCloud(sheet.then)
            h.run()
            assertTrue(AppSettings.HINT_TRANSLATION_USED in hints(h))
        }

    @Test
    fun theHintOfUseIsRecordedWhenAKeyIsSavedFromTheReader() =
        vmTest {
            val h = Harness(this, noteSeen = false)
            noCloud(h)
            h.vm.openTranslationSetup()
            h.run()
            h.vm.saveCloudForTranslation("sk-ant-test", true, (h.state.sheet as ReaderSheet.TranslationSetup).then)
            h.run()
            assertTrue(AppSettings.HINT_TRANSLATION_USED in hints(h))
        }

    @Test
    fun aTranslationStoredAsShownCountsAsUsed() =
        vmTest {
            val graph = FakeGraph()
            runBlocking { graph.translator.setDisplay(id, TranslationDisplay.TRANSLATION) }
            val h = Harness(this, graph)
            h.run()
            assertTrue(AppSettings.HINT_TRANSLATION_USED in hints(h))
        }

    // ---- the cloud becomes ready after the phone began to translate ---------------------------------------------------------

    private fun cloudAppears(h: Harness) {
        h.translator.availability = TranslationAvailability(AiEngineKind.CLOUD, cloudReady = true, localReady = true, hint = TranslationHint.NONE)
        h.graph.ai.set(h.graph.ai.status.value.copy(cloudKeySet = true, cloudConsent = true))
    }

    private fun phoneTranslating(h: Harness) {
        noCloud(h, localReady = true)
        h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
        h.run()
        h.vm.onViewport(2, 5)
        h.run(1_000)
        assertTrue("the phone translates", h.calls().any { it.startsWith("follow") })
    }

    @Test
    fun aKeyAndAnAgreementThatAppearWhileThePhoneTranslatesStopTheWorkKeepTheTextAndAsk() =
        vmTest {
            val h = Harness(this, noteSeen = false)
            phoneTranslating(h)
            assertNotNull(h.state.translation.engine?.view?.get(2))
            cloudAppears(h)
            h.run()
            val sheet = h.state.sheet as ReaderSheet.TranslationSetup
            assertTrue("the confirmation is asked", sheet.confirm)
            assertEquals(TranslationDisplay.TRANSLATION, sheet.then.display)
            assertTrue("the session rests: " + h.calls(), "rest $id" in h.calls())
            assertEquals("what the phone translated stays", TranslationDisplay.TRANSLATION, h.display())
            assertNotNull(h.state.translation.engine?.view?.get(2))
            // Scrolling on asks for nothing.
            val before = h.calls().count { it.startsWith("follow") }
            h.vm.onViewport(8, 11)
            h.run(3_000)
            assertEquals("nothing more is asked while the yes is missing: " + h.calls(), before, h.calls().count { it.startsWith("follow") })
            // The yes lets it go on.
            h.vm.confirmTranslationCloud(sheet.then)
            h.run(1_000)
            assertTrue(AppSettings.HINT_TRANSLATION_NOTE in hints(h))
            assertTrue("it follows again", h.calls().count { it.startsWith("follow") } > before)
        }

    @Test
    fun aKeyAndAnAgreementGivenElsewhereWhileTheScreenWasLeftAreAskedAboutOnReturn() =
        vmTest {
            val h = Harness(this, noteSeen = false)
            phoneTranslating(h)
            h.vm.setInFront(false)
            h.vm.leave()
            h.run()
            cloudAppears(h)
            val opens = h.calls().count { it.startsWith("open") }
            val follows = h.calls().count { it.startsWith("follow") }
            h.vm.setInFront(true)
            h.run(5_000)
            val sheet = h.state.sheet as ReaderSheet.TranslationSetup
            assertTrue(sheet.confirm)
            assertEquals("no session was opened for the cloud", opens, h.calls().count { it.startsWith("open") })
            assertEquals("and nothing was asked", follows, h.calls().count { it.startsWith("follow") })
            assertTrue(h.calls().none { it.startsWith("lookup") || it.startsWith("translateBlock") })
        }

    @Test
    fun aPeekOnThePhoneIsReplacedByTheConfirmationWhenTheCloudAppears() =
        vmTest {
            val graph = FakeGraph()
            val slow = SlowLookup(graph.translator)
            val h = Harness(this, graph, translatorOverride = slow, noteSeen = false)
            noCloud(h, localReady = true)
            h.vm.onLongPress(4, h.state.content!!.blocks[4].text.indexOf("revues") + 2, translated = false)
            h.run(100)
            assertEquals(ReaderSheet.Peek, h.state.sheet)
            cloudAppears(h)
            h.run(100)
            val sheet = h.state.sheet as ReaderSheet.TranslationSetup
            assertTrue(sheet.confirm)
            assertNotNull("it goes back to the peek after the yes", sheet.then.peek)
            assertTrue("rest $id" in h.calls())
        }

    // ---- a word is not asked again, and a spending pause stops it ---------------------------------------------------------------

    /** Counts the lookups that were started (not only those that finished). */
    private class CountingLookup(private val inner: Translator) : Translator by inner {
        var started = 0

        override suspend fun lookup(request: LookupRequest): Result<WordMeaning> {
            started++
            delay(5_000)
            return inner.lookup(request)
        }
    }

    @Test
    fun aLookupOnItsWayIsNotCancelledNorAskedAgainWhenTheScreenGoesAndComesBack() =
        vmTest {
            val graph = FakeGraph()
            val counting = CountingLookup(graph.translator)
            val h = Harness(this, graph, translatorOverride = counting)
            h.vm.onLongPress(4, h.state.content!!.blocks[4].text.indexOf("revues") + 2, translated = false)
            h.run(100)
            h.vm.setInFront(false)
            h.vm.leave()
            h.run(100)
            h.vm.setInFront(true)
            h.run(100)
            // Turned again, still waiting.
            h.vm.setInFront(false)
            h.vm.leave()
            h.vm.setInFront(true)
            h.run(10_000)
            assertEquals(1, counting.started)
            assertTrue(h.state.peek!!.meaning is MeaningState.Done)
        }

    @Test
    fun theSameWordInTheSameSentenceIsNotAskedTwiceWhileTheScreenLives() =
        vmTest {
            val h = Harness(this)
            val offset = h.state.content!!.blocks[4].text.indexOf("revues") + 2
            h.vm.onLongPress(4, offset, translated = false)
            h.run()
            h.vm.closeSheet()
            h.run()
            h.vm.onLongPress(4, offset, translated = false)
            h.run()
            assertTrue(h.state.peek!!.meaning is MeaningState.Done)
            assertEquals(1, h.calls().count { it == "lookup revues" })
        }

    private fun paused(h: Harness) {
        h.translator.lookupResult = { Result.failure(TranslationException(TranslationProblem.SPENDING_PAUSE)) }
    }

    @Test
    fun aLookupRefusedByTheSpendingPauseSaysSoAndIsNotAskedAgainByItself() =
        vmTest {
            val h = Harness(this)
            paused(h)
            val offset = h.state.content!!.blocks[4].text.indexOf("revues") + 2
            h.vm.onLongPress(4, offset, translated = false)
            h.run()
            assertEquals(MeaningState.Paused, h.state.peek!!.meaning)
            h.vm.setInFront(false)
            h.vm.leave()
            h.run()
            h.vm.setInFront(true)
            h.run(10_000)
            assertEquals(MeaningState.Paused, h.state.peek!!.meaning)
            assertEquals("never again without the person's word", 1, h.calls().count { it == "lookup revues" })
            assertTrue("resume was not called by itself", h.calls().none { it.startsWith("resume") })
        }

    @Test
    fun theButtonOfThePausedPeekAcceptsTheStepAndAsksOnceMore() =
        vmTest {
            val h = Harness(this)
            paused(h)
            h.vm.onLongPress(4, h.state.content!!.blocks[4].text.indexOf("revues") + 2, translated = false)
            h.run()
            assertEquals(MeaningState.Paused, h.state.peek!!.meaning)
            h.translator.lookupResult = { request -> Result.success(WordMeaning("revues", null, emptyList(), AiEngineKind.CLOUD, "fake")) }
            h.vm.continuePeek()
            h.run(5_000)
            assertEquals(1, h.calls().count { it == "resume $id" })
            assertTrue(h.state.peek!!.meaning is MeaningState.Done)
            assertEquals(2, h.calls().count { it == "lookup revues" })
        }

    // ---- a failed passage is asked again by its button only ------------------------------------------------------------------

    @Test
    fun aFailedPassageIsAskedAgainByItsButtonAndByNothingElse() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.onViewport(3, 5)
            h.run(1_000)
            h.translator.translateOnFollow = false
            h.translator.sessions.single().fail(4, TranslationFailure.CHECKS_FAILED)
            h.run()
            // Scrolling, a peek on it, leaving and coming back: nothing asks for it.
            h.vm.onViewport(4, 7)
            h.run(2_000)
            h.vm.onLongPress(4, 5, translated = false)
            h.run()
            h.vm.setInFront(false)
            h.vm.leave()
            h.run()
            h.vm.setInFront(true)
            h.run(2_000)
            assertTrue("no request for the failed block: " + h.calls(), h.calls().none { it == "translateBlock $id 4" || it.startsWith("retranslate") })
            // Its button does.
            h.vm.retranslate(4)
            assertEquals(1, h.calls().count { it == "retranslate $id 4" })
        }

    // ---- the table of contents reads in the language shown -------------------------------------------------------------------

    private val headings = tocEntries(Samples.articleContent()).map { it.firstBlock }

    private fun titlesCall(blocks: List<Int>) = "followTitles $id ${blocks.joinToString(",")}"

    @Test
    fun theTitlesTheTableShowsAreAskedForWhileATranslationIsDisplayedAndOnlyThen() =
        vmTest {
            val h = Harness(this)
            // The original is shown: the table asks for nothing, and no session is opened for it.
            h.vm.openToc()
            h.vm.showTocTitles(headings)
            h.run(1_000)
            assertEquals(emptyList<String>(), h.calls())
            h.vm.closeSheet()
            h.run()

            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            assertTrue("no title is asked for while the table is closed: " + h.calls(), h.calls().none { it.startsWith("followTitles") })
            h.vm.openToc()
            h.vm.showTocTitles(headings.take(3))
            h.run()
            assertEquals(titlesCall(headings.take(3)), h.calls().last())
            // The table reads them where the text reads its translations.
            val view = h.state.translation.engine!!.view
            assertEquals("[T] Introduction", view[headings[2]]!!.text)
            assertNull("a title the table does not show is not translated", view[headings[5]])
            // The list moved.
            h.vm.showTocTitles(headings.drop(2).take(3))
            h.run()
            assertEquals(titlesCall(headings.drop(2).take(3)), h.calls().last())
            // Closing the table says so, once.
            h.vm.closeSheet()
            h.run()
            assertEquals(1, h.calls().count { it == titlesCall(emptyList()) })
            h.vm.showTocTitles(emptyList())
            h.vm.onViewport(2, 6)
            h.run(1_000)
            assertEquals(1, h.calls().count { it == titlesCall(emptyList()) })
        }

    @Test
    fun jumpingFromTheTableClosesItForTheTranslatorToo() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.BOTH)
            h.run()
            h.vm.openToc()
            h.vm.showTocTitles(headings.take(4))
            h.run()
            assertEquals(titlesCall(headings.take(4)), h.calls().last())
            h.vm.jumpTo(headings[3])
            h.run()
            assertNull(h.state.sheet)
            assertEquals(titlesCall(emptyList()), h.calls().last())
        }

    @Test
    fun aTableLeftOpenAsksForItsTitlesAgainWhenTheScreenComesBack() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.openToc()
            h.vm.showTocTitles(headings.take(3))
            h.run()
            h.vm.setInFront(false)
            h.vm.leave()
            h.run()
            h.vm.setInFront(true)
            h.run(1_000)
            // The session went with the screen; the new one is told what the table still shows.
            assertEquals(2, h.translator.sessions.size)
            assertEquals(2, h.calls().count { it == titlesCall(headings.take(3)) })
            assertEquals(titlesCall(headings.take(3)), h.calls().last { it.startsWith("followTitles") })
        }

    @Test
    fun whileTheSearchShowsTheOriginalTheTableAsksForNothing() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.onViewport(2, 5)
            h.run(1_000)
            // The search works on the original text, which it shows: the table opened over it is the document's own.
            h.vm.openSearch()
            h.run()
            h.vm.openToc()
            h.vm.showTocTitles(headings.take(3))
            h.run(1_000)
            assertTrue("the original is shown: " + h.calls(), h.calls().none { it.startsWith("followTitles") })
        }

    @Test
    fun theTableStillGetsItsTitlesWhenTheTextBehindItIsCovered() =
        vmTest {
            val h = Harness(this)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            h.vm.onViewport(2, 5)
            h.run(1_000)
            h.vm.openToc()
            h.vm.showTocTitles(headings.take(3))
            h.run()
            // The player covers the text: the session rests, which drops the titles with the text, and the table asks for its own again.
            h.vm.showPlayer(true)
            h.run()
            val calls = h.calls()
            val rest = calls.lastIndexOf("rest $id")
            assertTrue("the text rests: $calls", rest >= 0)
            assertEquals(listOf(titlesCall(headings.take(3))), calls.drop(rest + 1).filter { it.startsWith("followTitles") })
        }

    @Test
    fun aCloudThatBecomesReadyWhileTheTableIsOpenStopsItsTitlesUntilThePersonSaysYes() =
        vmTest {
            val h = Harness(this, noteSeen = false)
            phoneTranslating(h)
            h.vm.openToc()
            h.vm.showTocTitles(headings.take(3))
            h.run()
            assertEquals("the phone translates the titles", titlesCall(headings.take(3)), h.calls().last())
            cloudAppears(h)
            h.run()
            // The session rests, titles included, and the question takes the place of the table.
            assertTrue("the session rests: " + h.calls(), "rest $id" in h.calls())
            assertTrue((h.state.sheet as ReaderSheet.TranslationSetup).confirm)
            // The person opens the table again instead of answering: its titles do not go to the cloud.
            h.vm.openToc()
            h.vm.showTocTitles(headings.take(5))
            h.run(2_000)
            val since = h.calls().drop(h.calls().lastIndexOf("rest $id") + 1)
            assertTrue("no title leaves while the yes is missing: $since", since.none { it.startsWith("followTitles") && it != titlesCall(emptyList()) })
            // The yes, then the table: they go.
            h.vm.confirmTranslationCloud(AfterSetup(display = TranslationDisplay.TRANSLATION))
            h.run(1_000)
            h.vm.openToc()
            h.vm.showTocTitles(headings.take(5))
            h.run()
            assertEquals(titlesCall(headings.take(5)), h.calls().last { it.startsWith("followTitles") })
        }

    @Test
    fun theTableSendsNothingBeforeThePersonHasSaidYesToTheCloud() =
        vmTest {
            val h = Harness(this, noteSeen = false)
            h.vm.setTranslationDisplay(TranslationDisplay.TRANSLATION)
            h.run()
            // The confirmation is asked; the person opens the table instead of answering.
            h.vm.openToc()
            h.vm.showTocTitles(headings)
            h.run(1_000)
            assertTrue("nothing leaves before the yes: " + h.calls(), h.calls().none { it.startsWith("followTitles") || it.startsWith("open") })
        }
}
