package io.github.benidrissa.lectio.feature.feed

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.feed.service.FeedSupply
import io.github.benidrissa.lectio.feed.service.FeedSupplySource
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedRun
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.QuestionService
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.FeedSamples
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.testing.typedAttempt
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w410dp-h900dp-xhdpi")
class FluxScreenTest {
    @get:Rule val compose = createComposeRule()

    private var library = 0
    private var settings = 0
    private var reminders by mutableStateOf<FluxReminders?>(null)
    private var accepted = 0
    private var later = 0
    private var fewer = 0
    private var kept = 0
    private val opened = mutableListOf<String>()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)
    private fun plural(id: Int, count: Int, vararg args: Any): String = context.resources.getQuantityString(id, count, *args)

    private val answer = "Pendant le sommeil profond"

    /** A service that cannot give a run, until it is [mended]. */
    private class Broken(val inner: FakeFeedService) : FeedService by inner {
        var mended = false

        override suspend fun nextRun(now: Long, size: Int): FeedRun = if (mended) inner.nextRun(now, size) else throw IOException("no run")
    }

    private fun emptyRun() =
        FeedRun(id = 1, items = emptyList(), reprise = false, exhausted = true, payableCount = 0, nextAppointmentAt = FeedSamples.NOW + FeedSamples.DAY, nextAppointmentCount = 4)

    /** The screen on a view model that works at once, so that a tap and its effect are in the same frame. */
    private fun show(
        service: FeedService,
        supply: FeedSupplySource? = null,
        mode: ThemeMode = ThemeMode.DARK,
        graph: LectioGraph = FakeGraph(),
        fontScale: Float = 1f,
    ) {
        val viewModel = FluxViewModel(feed = service, supply = supply, documents = graph.documents, dictation = { graph.dictation }, workDispatcher = Dispatchers.Unconfined)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph, LocalFeed provides service, LocalFeedSupply provides supply) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    LectioTheme(mode) {
                        FluxRoute(viewModel, onOpenLibrary = { library++ }, onOpenDocument = { opened.add(it) }, onOpenSettings = { settings++ }, reminders = reminders)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /**
     * The empty state words itself only once its feeder has answered, and that feeder works on a background thread:
     * waits for the node that appears only then (the sentence [sentence]).
     */
    private fun waitForFeeder(sentence: Int) {
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithText(text(sentence)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun typeAnswer(value: String = answer) {
        compose.onNodeWithTag(AnswerFieldTag).performTextInput(value)
        compose.waitForIdle()
    }

    private fun answerAndContinue(value: String = "Une réponse de plusieurs mots") {
        typeAnswer(value)
        compose.onNodeWithTag(SureTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(NextTag).performClick()
        compose.waitForIdle()
        dismissGoalMoment()
    }

    /** The goal moment covers the screen when the answer that reached the goal is left behind: « Continuer » closes it. */
    private fun dismissGoalMoment() {
        if (compose.onAllNodesWithTag(GoalContinueTag).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithTag(GoalContinueTag).performClick()
            compose.waitForIdle()
        }
    }

    @Test
    fun anAnsweredCardShowsTheVerdictTheTwoAnswersAndTheSource() {
        show(FakeFeedService())
        compose.onNodeWithTag(FluxScreenTag).assertIsDisplayed()
        compose.onNodeWithText(FeedSamples.item(0).prompt).assertIsDisplayed()
        typeAnswer()
        compose.onNodeWithTag(SureTag).assertIsEnabled().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(VerdictTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_verdict_right)).assertIsDisplayed()
        // The answer typed and the expected answer are the same words here: one under « Votre réponse », one under « Réponse ».
        compose.onAllNodesWithText(answer).assertCountEquals(2)
        compose.onNodeWithText(FeedSamples.fact(0).sentence).assertIsDisplayed()
        compose.onNodeWithTag(PointsTag).assertTextContains(text(R.string.flux_points_gained, 4))

        compose.onNodeWithTag(NextTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(FeedSamples.item(1).prompt).assertIsDisplayed()
    }

    @Test
    fun theRecapComesAfterFiveAnswers() {
        show(FakeFeedService())
        repeat(5) { answerAndContinue() }

        compose.onNodeWithTag(RecapTag).assertIsDisplayed()
        compose.onNodeWithText(plural(R.plurals.flux_recap_title, 20, 20)).assertIsDisplayed()
        compose.onNodeWithTag(MoreTag).assertIsDisplayed().assertTextContains(text(R.string.flux_more))
        compose.onNodeWithTag(FinishTag).assertIsDisplayed().assertTextContains(text(R.string.flux_finish))
        compose.onNodeWithText(text(R.string.flux_when_question)).assertIsDisplayed()
    }

    @Test
    fun anotherRunStartsAgainAtTheFirstCard() {
        val service = FakeFeedService()
        show(service)
        repeat(2) { answerAndContinue() }
        // The run that is asked for in advance (when the last two cards are on screen) is a different one.
        service.run = FeedSamples.run().copy(id = 2, items = List(5) { FeedSamples.item(it + 6, Freshness.NEW) })
        repeat(3) { answerAndContinue() }
        compose.onNodeWithTag(RecapTag).assertIsDisplayed()
        assertEquals(2, service.runsAsked)
        compose.onNodeWithTag(MoreTag).performClick()
        compose.waitForIdle()
        // The run in advance was used: no third question was put to the service.
        assertEquals(2, service.runsAsked)
        compose.onNodeWithTag(RecapTag).assertDoesNotExist()
        compose.onNodeWithText(FeedSamples.item(6).prompt).assertIsDisplayed()
        compose.onNodeWithTag(AnswerFieldTag).assertIsDisplayed()
    }

    @Test
    fun theEmptyStateStatesTheTrueSupply() {
        show(FakeFeedService(run = emptyRun()), supply = FeedSupplySource { FeedSupply(cards = 25, questions = 9, recallIdeas = 4) })
        compose.onNodeWithTag(EmptyTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_end_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_supply, 38, 25, 9, 4)).assertIsDisplayed()
        compose.onNodeWithTag(LibraryTag).assertIsDisplayed().performClick()
        assertEquals(1, library)
    }

    @Test
    fun withNoIdeaAtAllTheEmptyStateSendsTheReaderToRead() {
        show(FakeFeedService(run = emptyRun()), supply = FeedSupplySource { FeedSupply() })
        waitForFeeder(R.string.flux_end_never)
        compose.onNodeWithText(text(R.string.flux_end_never)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_supply, 0, 0, 0, 0)).assertIsDisplayed()
    }

    @Test
    fun theButtonsStayOffUntilTheAnswerHasEnoughWords() {
        show(FakeFeedService())
        compose.onNodeWithTag(SureTag).assertIsNotEnabled()
        compose.onNodeWithTag(UnsureTag).assertIsNotEnabled()
        typeAnswer("Pendant")
        compose.onNodeWithTag(SureTag).assertIsNotEnabled()
        compose.onNodeWithTag(UnsureTag).assertIsNotEnabled()
        typeAnswer(" le sommeil")
        compose.onNodeWithTag(SureTag).assertIsEnabled()
        compose.onNodeWithTag(UnsureTag).assertIsEnabled()
    }

    @Test
    fun everyButtonIsAtLeastFortyEightDpHigh() {
        show(FakeFeedService())
        for (tag in listOf(SureTag, UnsureTag, DeclineTag, SkipTag, HintTag, MicTag, MenuTag)) {
            try {
                compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
            } catch (e: AssertionError) {
                throw AssertionError("$tag: ${e.message}", e)
            }
        }
    }

    @Test
    fun theHintShowsUntilItIsUsedThenItsTextTakesTheButtonsPlace() {
        show(FakeFeedService())
        compose.onNodeWithTag(HintTextTag).assertDoesNotExist()
        compose.onNodeWithTag(HintTag).assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(HintTag).assertDoesNotExist()
        compose.onNodeWithTag(HintTextTag).assertIsDisplayed()
    }

    @Test
    fun theSureAndUnsureButtonsAreAboveTheFoldOnAPhone() {
        show(FakeFeedService())
        compose.onNodeWithTag(SureTag).assertIsDisplayed()
        compose.onNodeWithTag(UnsureTag).assertIsDisplayed()
    }

    @Test
    fun aLongDelayIsStatedBeforeTheLinesOfPoints() {
        val service = FakeFeedService()
        show(service)
        val item = FeedSamples.item(0)
        val base = FeedSamples.outcome(item, typedAttempt("Pendant le sommeil"), 1, FeedSamples.NOW, FeedSamples.board())
        service.outcomes.add(base.copy(judgement = base.judgement.copy(verdict = Verdict.RIGHT), event = base.event.copy(gapDays = 9f)))
        typeAnswer()
        compose.onNodeWithTag(SureTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.flux_gap_line, plural(R.plurals.flux_gap_days, 9, 9), "2,5")).assertIsDisplayed()
    }

    @Test
    fun aWrongAnswerNeverStatesTheDelayAsAFeat() {
        val service = FakeFeedService()
        show(service)
        val item = FeedSamples.item(0)
        val base = FeedSamples.outcome(item, typedAttempt("Pendant le sommeil"), 1, FeedSamples.NOW, FeedSamples.board())
        service.outcomes.add(
            base.copy(
                judgement = base.judgement.copy(verdict = Verdict.WRONG),
                event = base.event.copy(gapDays = 9f, points = 1, verdict = Verdict.WRONG),
            ),
        )
        typeAnswer()
        compose.onNodeWithTag(SureTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(PointsTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_gap_line, plural(R.plurals.flux_gap_days, 9, 9), "2,5")).assertDoesNotExist()
        compose.onNodeWithText(plural(R.plurals.flux_gap_days, 9, 9)).assertDoesNotExist()
    }

    @Test
    fun theBacklogIsCountedOnAnOrdinaryRun() {
        show(FakeFeedService())
        compose.onNodeWithText(text(R.string.flux_backlog, 7)).assertIsDisplayed()
    }

    @Test
    fun noBacklogCountOnARestartRun() {
        show(FakeFeedService(run = FeedSamples.run().copy(reprise = true)))
        compose.onNodeWithText(text(R.string.flux_backlog, 7)).assertDoesNotExist()
        compose.onNodeWithText(FeedSamples.item(0).prompt).assertIsDisplayed()
    }

    @Test
    fun theMenuHasNoEntryThatCouldLoseARunOrLeadToAnEmptyPage() {
        show(FakeFeedService())
        compose.onNodeWithTag(MenuTag).performClick()
        compose.onNodeWithTag(MenuHowTag).assertIsDisplayed()
        compose.onNodeWithTag(MenuDisableTag).assertIsDisplayed()
        compose.onNodeWithText("Créer des défis sur ce que j'ai lu").assertDoesNotExist()
        compose.onNodeWithTag(MenuSettingsTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_menu_settings)).assertIsDisplayed()
    }

    @Test
    fun theSettingsEntryOfTheMenuOpensTheSettings() {
        show(FakeFeedService())
        compose.onNodeWithTag(MenuTag).performClick()
        compose.onNodeWithTag(MenuSettingsTag).performClick()
        compose.waitForIdle()
        assertEquals(1, settings)
        compose.onNodeWithTag(MenuSettingsTag).assertDoesNotExist()
    }

    private fun offering(offer: Boolean, askFewer: Boolean = false) =
        FluxReminders(
            offer = offer,
            onAccept = { accepted++ },
            onLater = { later++ },
            askFewer = askFewer,
            onFewer = { fewer++ },
            onKeep = { kept++ },
        )

    private fun reachTheRecap() {
        show(FakeFeedService())
        repeat(5) { answerAndContinue() }
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithTag(RecapTag).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun theRecapOffersAReminderAndYesCallsTheAppOnceAndTheCardGoes() {
        reminders = offering(offer = true)
        reachTheRecap()
        compose.onNodeWithTag(ReminderOfferTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_reminder_offer)).assertIsDisplayed()
        compose.onNodeWithTag(ReminderLaterTag).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(ReminderYesTag).assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()
        assertEquals(1, accepted)
        assertEquals(0, later)
        compose.onNodeWithTag(ReminderOfferTag).assertDoesNotExist()
        compose.onNodeWithTag(MoreTag).assertIsDisplayed()
        compose.onNodeWithTag(FinishTag).assertIsDisplayed()
    }

    @Test
    fun notNowCallsTheAppOnceAndTheCardGoes() {
        reminders = offering(offer = true)
        reachTheRecap()
        compose.onNodeWithTag(ReminderLaterTag).performClick()
        compose.waitForIdle()
        assertEquals(1, later)
        assertEquals(0, accepted)
        compose.onNodeWithTag(ReminderOfferTag).assertDoesNotExist()
    }

    @Test
    fun noCardWithoutRemindersOrWithoutOffer() {
        reachTheRecap()
        compose.onNodeWithTag(ReminderOfferTag).assertDoesNotExist()
        reminders = offering(offer = false)
        compose.waitForIdle()
        compose.onNodeWithTag(ReminderOfferTag).assertDoesNotExist()
        compose.onNodeWithTag(MoreTag).assertIsDisplayed()
    }

    @Test
    fun aNewInstanceWithTheOfferShowsTheCardAgain() {
        reminders = offering(offer = true)
        reachTheRecap()
        compose.onNodeWithTag(ReminderYesTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ReminderOfferTag).assertDoesNotExist()
        // The app answers « no more question », then, on a later run, asks again.
        reminders = offering(offer = false)
        compose.waitForIdle()
        reminders = offering(offer = true)
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithTag(ReminderOfferTag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(ReminderLaterTag).performClick()
        compose.waitForIdle()
        assertEquals(1, accepted)
        assertEquals(1, later)
    }

    @Test
    fun theFewerQuestionHasItsTwoButtons() {
        reminders = offering(offer = false, askFewer = true)
        reachTheRecap()
        compose.onNodeWithTag(ReminderOfferTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_reminder_fewer_question)).assertIsDisplayed()
        compose.onNodeWithTag(ReminderYesTag).assertDoesNotExist()
        compose.onNodeWithTag(ReminderKeepTag).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(ReminderFewerTag).assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()
        assertEquals(1, fewer)
        assertEquals(0, kept)
        compose.onNodeWithTag(ReminderOfferTag).assertDoesNotExist()
    }

    @Test
    fun keepCallsTheAppOnceAndTheCardGoes() {
        reminders = offering(offer = false, askFewer = true)
        reachTheRecap()
        compose.onNodeWithTag(ReminderKeepTag).performClick()
        compose.waitForIdle()
        assertEquals(1, kept)
        assertEquals(0, fewer)
        compose.onNodeWithTag(ReminderOfferTag).assertDoesNotExist()
    }

    @Test
    fun theOfferTakesPrecedenceOverTheFewerQuestion() {
        reminders = offering(offer = true, askFewer = true)
        reachTheRecap()
        compose.onNodeWithTag(ReminderYesTag).assertIsDisplayed()
        compose.onNodeWithTag(ReminderFewerTag).assertDoesNotExist()
    }

    @Test
    fun theCardIsAlsoThereInSoberMode() {
        reminders = offering(offer = true)
        show(FakeFeedService().also { it.preferences = EngagementPrefs(sober = true) })
        repeat(5) { answerAndContinue() }
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithTag(RecapTag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(ReminderOfferTag).assertIsDisplayed()
        compose.onNodeWithTag(FinishTag).assertIsDisplayed()
    }

    @Test
    fun screenshotOfTheRecapWithTheReminderOfferInDark() {
        reminders = offering(offer = true)
        reachTheRecap()
        compose.onNodeWithTag(ReminderOfferTag).assertIsDisplayed()
        // Late in the evening the recap puts « Terminer » first and « Encore cinq » under it, below the card: the test runs at any hour.
        compose.onNodeWithTag(MoreTag).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(FinishTag).assertIsDisplayed()
        compose.onRoot().saveScreenshot("flux_recap_reminder_dark")
    }

    @Test
    fun theGoalMomentCoversTheScreenAfterTheAnswerThatReachedItAndSaysARestWon() {
        val service = FakeFeedService(board = FeedSamples.board().copy(todayPoints = 22, rests = 1))
        show(service)
        val base = FeedSamples.outcome(FeedSamples.item(0), typedAttempt("Pendant le sommeil"), 1, FeedSamples.NOW, service.boardState.value)
        service.outcomes.add(base.copy(board = base.board.copy(rests = 2)))
        typeAnswer()
        compose.onNodeWithTag(SureTag).performClick()
        compose.waitForIdle()
        // The verdict stays readable until the person moves on.
        compose.onNodeWithTag(GoalTag).assertDoesNotExist()
        compose.onNodeWithTag(NextTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(GoalTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_goal_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_goal_rest_gained)).assertIsDisplayed()
        compose.onRoot().saveScreenshot("flux_goal_dark")
        compose.onNodeWithTag(GoalContinueTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(GoalTag).assertDoesNotExist()
    }

    @Test
    fun aDisabledFluxOffersToComeBack() {
        val service = FakeFeedService().also { it.preferences = EngagementPrefs(enabled = false) }
        show(service)
        compose.onNodeWithText(text(R.string.flux_disabled)).assertIsDisplayed()
        compose.onNodeWithTag(EnableTag).performClick()
        compose.waitForIdle()
        assertTrue(service.preferences.enabled)
        compose.onNodeWithText(FeedSamples.item(0).prompt).assertIsDisplayed()
    }

    @Test
    fun whenTheServiceThrowsTheScreenIsUnavailableAndTheLibraryStaysOpen() {
        show(Broken(FakeFeedService()))
        compose.onNodeWithTag(FluxScreenTag).assertIsDisplayed()
        compose.onNodeWithTag(FluxUnavailableTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_unavailable)).assertIsDisplayed()
        compose.onNodeWithTag(RetryTag).assertIsDisplayed()
        compose.onNodeWithTag(LibraryTag).performClick()
        assertEquals(1, library)
    }

    @Test
    fun theStandaloneUnavailableViewOpensTheLibrary() {
        compose.setContent { LectioTheme(ThemeMode.DARK) { FluxUnavailable(onOpenLibrary = { library++ }) } }
        compose.onNodeWithTag(FluxUnavailableTag).assertIsDisplayed()
        compose.onNodeWithTag(LibraryTag).performClick()
        assertEquals(1, library)
    }

    @Test
    fun theHeaderShowsTheStreakTheRingAndTheLevel() {
        show(FakeFeedService())
        compose.onNodeWithText(text(R.string.flux_streak, 3)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_ring_text, 9, 24)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_level_chip, 1, "Éveil")).assertIsDisplayed()
    }

    @Test
    fun soberModeHidesTheGameButKeepsTheFeedAndTheVerdict() {
        val service = FakeFeedService().also { it.preferences = EngagementPrefs(sober = true) }
        show(service)
        compose.onNodeWithTag(RingTag).assertDoesNotExist()
        compose.onNodeWithTag(FlameTag).assertDoesNotExist()
        compose.onNodeWithTag(LevelChipTag).assertDoesNotExist()
        typeAnswer()
        compose.onNodeWithTag(SureTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(VerdictTag).assertIsDisplayed()
        compose.onNodeWithTag(PointsTag).assertDoesNotExist()
    }

    @Test
    fun theMenuOpensTheHelpAndDisablesFlux() {
        show(FakeFeedService())
        compose.onNodeWithTag(MenuTag).performClick()
        compose.onNodeWithTag(MenuHowTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(HowTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_how_caveat_thresholds)).assertIsDisplayed()
        compose.onNodeWithText(plural(R.plurals.flux_how_today_left, 3, 3, 27)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_how_gold)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_how_cloze_level)).assertIsDisplayed()

        compose.onNodeWithContentDescription(text(io.github.benidrissa.lectio.ui.R.string.ui_back)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(MenuTag).performClick()
        compose.onNodeWithTag(MenuDisableTag).performClick()
        compose.waitForIdle()
        assertEquals(1, library)
        compose.onNodeWithTag(DisabledTag).assertIsDisplayed()
    }

    @Test
    fun theScreenWiresItsOwnViewModelAndReportsTheFirstFrame() {
        var frames = 0
        val service = FakeFeedService()
        val graph = FakeGraph()
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph, LocalFeed provides service) {
                LectioTheme(ThemeMode.DARK) { FluxScreen(onOpenLibrary = {}, onOpenDocument = {}, onOpenSettings = {}, onFirstFrame = { frames++ }) }
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithText(FeedSamples.item(0).prompt).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        // Reported once the first load settled, and only once.
        assertEquals(1, frames)
    }

    @Test
    fun aLoadThatEndsUnavailableIsNotAGoodStartUntilARetryWorks() {
        var frames = 0
        val graph = FakeGraph()
        val service = Broken(FakeFeedService())
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph, LocalFeed provides service) {
                LectioTheme(ThemeMode.DARK) { FluxScreen(onOpenLibrary = {}, onOpenDocument = {}, onOpenSettings = {}, onFirstFrame = { frames++ }) }
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithTag(FluxUnavailableTag).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        // The app keeps its start marker: the next start opens on the library.
        assertEquals(0, frames)

        service.mended = true
        compose.onNodeWithTag(RetryTag).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithText(FeedSamples.item(0).prompt).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        assertEquals(1, frames)
    }

    @Test
    fun screenshotsOfTheCardTheFeedbackAndTheRecapInDark() {
        show(FakeFeedService(), mode = ThemeMode.DARK)
        compose.onRoot().saveScreenshot("flux_card_dark")
        typeAnswer()
        compose.onNodeWithTag(SureTag).performClick()
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("flux_feedback_dark")
        compose.onNodeWithTag(NextTag).performClick()
        compose.waitForIdle()
        repeat(4) { answerAndContinue() }
        compose.onNodeWithTag(RecapTag).assertIsDisplayed()
        compose.onRoot().saveScreenshot("flux_recap_dark")
    }

    @Test
    fun screenshotOfTheCardInLight() {
        show(FakeFeedService(), mode = ThemeMode.LIGHT)
        compose.onRoot().saveScreenshot("flux_card_light")
    }

    @Test
    fun screenshotOfTheDisabledStateInDark() {
        val service = FakeFeedService().also { it.preferences = EngagementPrefs(enabled = false) }
        show(service)
        compose.onRoot().saveScreenshot("flux_disabled_dark")
    }

    @Test
    fun screenshotOfTheUnavailableStateInDark() {
        show(Broken(FakeFeedService()))
        compose.onRoot().saveScreenshot("flux_unavailable_dark")
    }

    @Test
    fun screenshotOfTheCardWithItsHintInDark() {
        show(FakeFeedService())
        compose.onNodeWithTag(HintTag).performClick()
        compose.waitForIdle()
        compose.onRoot().saveScreenshot("flux_hint_dark")
    }

    /** A service whose first run never comes, so that the first load stays LOADING. */
    private class Slow(val inner: FakeFeedService) : FeedService by inner {
        override suspend fun nextRun(now: Long, size: Int): FeedRun = kotlinx.coroutines.awaitCancellation()
    }

    private fun showRemovable(service: FeedService, frames: () -> Unit): (Boolean) -> Unit {
        var visible by mutableStateOf(true)
        val graph = FakeGraph()
        val viewModel = FluxViewModel(feed = service, supply = null, documents = graph.documents, dictation = { graph.dictation }, workDispatcher = Dispatchers.Unconfined)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph, LocalFeed provides service) {
                LectioTheme(ThemeMode.DARK) {
                    if (visible) FluxRoute(viewModel, onOpenLibrary = {}, onOpenDocument = {}, onOpenSettings = {}, onFirstFrame = frames)
                }
            }
        }
        compose.waitForIdle()
        return { visible = it }
    }

    @Test
    fun leavingDuringTheFirstLoadReportsTheStartOnce() {
        var frames = 0
        val setVisible = showRemovable(Slow(FakeFeedService())) { frames++ }
        compose.onNodeWithTag(LoadingTag).assertIsDisplayed()
        assertEquals(0, frames)
        setVisible(false)
        compose.waitForIdle()
        assertEquals(1, frames)
    }

    @Test
    fun leavingWhileUnavailableKeepsTheStartMarker() {
        var frames = 0
        val setVisible = showRemovable(Broken(FakeFeedService())) { frames++ }
        compose.onNodeWithTag(FluxUnavailableTag).assertIsDisplayed()
        setVisible(false)
        compose.waitForIdle()
        assertEquals(0, frames)
    }

    /** A library that answers the question « what was read? » only when [gate] opens. */
    private class LateGraph(private val inner: FakeGraph, val gate: CompletableDeferred<Unit>) : LectioGraph by inner {
        override val documents: DocumentRepository =
            object : DocumentRepository by inner.documents {
                override fun observeAll() = flow { gate.await(); emitAll(inner.documents.observeAll()) }
            }
    }

    @Test
    fun theEmptyStateSaysNothingAboutReadingUntilTheFeederHasAnswered() {
        val graph = FakeGraph()
        graph.documents.seen[Samples.ARTICLE_ID] = mutableSetOf(1, 2)
        val gate = CompletableDeferred<Unit>()
        show(FakeFeedService(run = emptyRun()), supply = FeedSupplySource { FeedSupply() }, graph = LateGraph(graph, gate))
        compose.onNodeWithTag(EmptyTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_end_never)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.flux_end_never_read)).assertDoesNotExist()
        compose.onNodeWithTag(FeedButtonTag).assertDoesNotExist()
        gate.complete(Unit)
        waitForFeeder(R.string.flux_end_never_read)
        compose.onNodeWithText(text(R.string.flux_end_never)).assertDoesNotExist()
        compose.onNodeWithTag(FeedButtonTag).assertIsDisplayed()
    }

    @Test
    fun screenshotOfTheEmptyStateInDark() {
        show(FakeFeedService(run = emptyRun()), supply = FeedSupplySource { FeedSupply(cards = 25, questions = 9, recallIdeas = 4) }, mode = ThemeMode.DARK)
        compose.onRoot().saveScreenshot("flux_empty_dark")
    }

    @Test
    fun aRunThatEarnedNothingHasThePlainRecapTitle() {
        val one = FeedSamples.run().let { it.copy(items = it.items.take(1)) }
        show(FakeFeedService(run = one))
        compose.onNodeWithTag(DeclineTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(NextTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(RecapTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_recap_title_sober)).assertIsDisplayed()
        compose.onAllNodesWithText(plural(R.plurals.flux_recap_title, 0, 0)).assertCountEquals(0)
    }

    @Test
    fun theHeaderWrapsAtALargeFontAndNothingIsCut() {
        val service = FakeFeedService(board = FeedSamples.board().copy(welcomeDays = true, level = 12, levelName = "Explorateur de la mémoire"))
        show(service, fontScale = 1.5f)
        val width = 410.dp
        for (tag in listOf(FlameTag, RingTag, LevelChipTag, MenuTag)) {
            compose.onNodeWithTag(tag).assertIsDisplayed()
            val bounds = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag right edge ${bounds.right}", bounds.right <= width)
        }
        val welcome = compose.onNodeWithText(text(R.string.flux_welcome_days))
        welcome.assertIsDisplayed()
        assertTrue(welcome.getUnclippedBoundsInRoot().right <= width)
        compose.onRoot().saveScreenshot("flux_header_large_font_dark")
    }

    private fun readDocumentGraph(): FakeGraph =
        FakeGraph().also {
            it.documents.seen[Samples.ARTICLE_ID] = mutableSetOf(1, 2)
            it.documents.all.value = it.documents.all.value.map { doc -> doc.copy(lastOpenedAt = 1L) }
        }

    @Test
    fun anEmptyFluxAfterAReadingOffersToCreateChallengesAndSaysSo() {
        show(FakeFeedService(run = emptyRun()), supply = FeedSupplySource { FeedSupply() }, graph = readDocumentGraph())
        waitForFeeder(R.string.flux_end_never_read)
        compose.onNodeWithText(text(R.string.flux_end_never_read)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_end_never)).assertDoesNotExist()
        compose.onNodeWithTag(FeedButtonTag).assertIsDisplayed()
        compose.onNodeWithTag(ResumeTag).assertIsDisplayed()
        compose.onNodeWithTag(LibraryTag).assertIsDisplayed()
        compose.onRoot().saveScreenshot("flux_empty_feed_button_dark")
    }

    /** A library whose only read document has no text: the question service says so, for good. */
    private class NoTextGraph(inner: FakeGraph) : LectioGraph by inner {
        override val questions: QuestionService =
            object : QuestionService by inner.questions {
                override fun generate(documentId: String, plan: ReadingPlan, maxQuestions: Int): Flow<GenerationProgress> =
                    flow { emit(GenerationProgress.Failed(FluxFeederReasons.NO_TEXT)) }
            }
    }

    @Test
    fun whenEveryReadDocumentIsUnusableTheEmptyStateKeepsTheReasonAndInvitesToNothing() {
        show(FakeFeedService(run = emptyRun()), supply = FeedSupplySource { FeedSupply() }, graph = NoTextGraph(readDocumentGraph()))
        waitForFeeder(R.string.flux_end_never_read)
        compose.onNodeWithTag(FeedButtonTag).performClick()
        waitForFeeder(R.string.flux_feeder_no_text)
        // The feeder has nothing left to offer: the plain sentence replaces the invitation, and the reason stays.
        waitForFeeder(R.string.flux_end_never)
        compose.onNodeWithText(text(R.string.flux_end_never_read)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.flux_feeder_no_text)).assertIsDisplayed()
        compose.onNodeWithTag(FeedButtonTag).assertDoesNotExist()
        compose.onNodeWithTag(LibraryTag).assertIsDisplayed()
    }

    @Test
    fun theNeutralDayLineNeedsAStreakToKeep() {
        val board = FeedSamples.board().copy(validAttemptsToday = 0, streakDays = 0)
        show(FakeFeedService(run = emptyRun().copy(payableCount = 2), board = board), supply = FeedSupplySource { FeedSupply(cards = 3) })
        compose.onNodeWithTag(EmptyTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_neutral_day)).assertDoesNotExist()
    }
}
