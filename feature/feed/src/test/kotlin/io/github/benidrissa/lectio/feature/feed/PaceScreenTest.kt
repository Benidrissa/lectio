package io.github.benidrissa.lectio.feature.feed

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.feed.DropRisk
import io.github.benidrissa.lectio.feed.PaceSignal
import io.github.benidrissa.lectio.feed.RunAdvice
import io.github.benidrissa.lectio.feed.service.PaceSource
import io.github.benidrissa.lectio.model.FeedItem
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.FeedSamples
import io.github.benidrissa.lectio.testing.typedAttempt
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The adaptation of a run as the person sees it: the card brought forward, the recap of a shortened run, the help page. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w410dp-h900dp-xhdpi")
class PaceScreenTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    /** Answers each call with the next advice, then with « change nothing ». */
    private class Scripted(vararg advices: RunAdvice) : PaceSource {
        private val left = ArrayDeque(advices.toList())

        override suspend fun advice(now: Long, rest: List<FeedItem>, skipsInARow: Int, atRunStart: Boolean): RunAdvice = left.removeFirstOrNull() ?: RunAdvice.NONE
    }

    private val misses = setOf(PaceSignal.MISSES_IN_A_ROW)

    /** What the screen handed to the tutor. */
    private val invites = ArrayList<FluxTutorInvite>()

    private fun showFlux(pace: PaceSource, mode: ThemeMode = ThemeMode.DARK, tutor: Boolean = false, service: FakeFeedService = FakeFeedService()) {
        val graph = FakeGraph()
        val record: (FluxTutorInvite) -> Unit = { invites.add(it) }
        val openTutor = if (tutor) record else null
        val viewModel = FluxViewModel(feed = service, supply = null, documents = graph.documents, dictation = { graph.dictation }, workDispatcher = Dispatchers.Unconfined, pace = pace)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph, LocalFeed provides service, LocalFeedSupply provides null) {
                LectioTheme(mode) { FluxRoute(viewModel, onOpenLibrary = {}, onOpenDocument = {}, onOpenSettings = {}, onOpenTutor = openTutor) }
            }
        }
        compose.waitForIdle()
    }

    private val typed = "Une réponse de plusieurs mots"

    private fun answer() {
        compose.onNodeWithTag(AnswerFieldTag).performTextInput(typed)
        compose.waitForIdle()
        compose.onNodeWithTag(SureTag).performClick()
        compose.waitForIdle()
    }

    private fun answerAndMoveOn() {
        answer()
        compose.onNodeWithTag(NextTag).performScrollTo().performClick()
        compose.waitForIdle()
    }

    /** The source proposes a talk about the first card once it is answered. */
    private fun talkAboutTheFirstCard() = Scripted(RunAdvice.NONE, RunAdvice(DropRisk.RISING, misses, talk = FeedSamples.item(0).fact.id))

    /** A service whose first answer is judged wrong, on a run of [cards] cards. */
    private fun missingFirst(cards: Int = 5): FakeFeedService {
        val service = FakeFeedService(run = FeedSamples.run().copy(items = List(cards) { FeedSamples.item(it) }))
        val right = FeedSamples.outcome(FeedSamples.item(0), typedAttempt(typed), runId = 1, now = FeedSamples.NOW, board = FeedSamples.board())
        service.outcomes.add(
            right.copy(
                judgement = right.judgement.copy(verdict = Verdict.WRONG, coverage = 0.3f),
                event = right.event.copy(verdict = Verdict.WRONG, points = 0, anchorPoints = 0),
                lines = emptyList(),
                levelTo = right.levelFrom,
            ),
        )
        return service
    }

    @Test
    fun aRunLeftAloneShowsNothingOfTheAdaptation() {
        showFlux(Scripted())
        answerAndMoveOn()

        compose.onNodeWithText(FeedSamples.item(1).prompt).assertIsDisplayed()
        compose.onAllNodesWithTag(BreatherTag).assertCountEquals(0)
    }

    @Test
    fun theCardBroughtForwardIsNextAndSaysSo() {
        showFlux(Scripted(RunAdvice.NONE, RunAdvice(DropRisk.RISING, misses, nextKey = FeedSamples.item(3).key)))
        compose.onAllNodesWithTag(BreatherTag).assertCountEquals(0)
        answerAndMoveOn()

        compose.onNodeWithText(FeedSamples.item(3).prompt).assertIsDisplayed()
        compose.onNodeWithTag(BreatherTag).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_pace_breather)).assertIsDisplayed()
        compose.onRoot().saveScreenshot("flux_pace_breather_dark")
    }

    @Test
    fun theRecapOfAShortenedRunSaysWhy() {
        showFlux(Scripted(RunAdvice.NONE, RunAdvice(DropRisk.HIGH, misses, keep = 0)))
        answerAndMoveOn()

        compose.onNodeWithTag(RecapTag).assertIsDisplayed()
        compose.onNodeWithTag(PaceNoteTag).assertIsDisplayed().assertTextEquals(text(R.string.flux_pace_cut_misses))
        // The feed is never closed: the way on is there.
        compose.onNodeWithTag(MoreTag).assertIsDisplayed()
        compose.onRoot().saveScreenshot("flux_pace_recap_dark")
    }

    @Test
    fun aGentleStartIsSaidOnItsRecapInTheLightThemeToo() {
        showFlux(Scripted(RunAdvice(DropRisk.RISING, setOf(PaceSignal.LONGER_AWAY_THAN_USUAL), keep = 0)), ThemeMode.LIGHT)
        answerAndMoveOn()

        compose.onNodeWithTag(PaceNoteTag).assertIsDisplayed().assertTextEquals(text(R.string.flux_pace_gentle_after_days))
    }

    @Test
    fun anIdeaThatResistsProposesATalkAndHandsTheIdeaOverOnTheTouch() {
        showFlux(talkAboutTheFirstCard(), tutor = true, service = missingFirst())
        compose.onAllNodesWithTag(TutorOfferTag).assertCountEquals(0)
        answer()

        compose.onNodeWithTag(TutorOfferTag).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_tutor_title)).assertIsDisplayed()
        compose.onRoot().saveScreenshot("flux_tutor_offer_dark")
        // Nothing is handed over before the touch.
        assertTrue(invites.isEmpty())

        compose.onNodeWithTag(TutorButtonTag).performScrollTo().performClick()
        compose.waitForIdle()
        val item = FeedSamples.item(0)
        assertEquals(listOf(FluxTutorInvite(item.fact.documentId, item.fact.passage.block, item.prompt, typed)), invites)
    }

    @Test
    fun inAnAppWithoutATutorNoTalkIsProposedNorSpokenOf() {
        showFlux(talkAboutTheFirstCard(), tutor = false, service = missingFirst())
        answer()
        compose.onAllNodesWithTag(TutorOfferTag).assertCountEquals(0)

        compose.onNodeWithTag(MenuTag).performClick()
        compose.onNodeWithTag(MenuHowTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.flux_how_pace_title)).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.flux_how_pace_tutor)).assertCountEquals(0)
    }

    @Test
    fun theRecapProposesTheTalkAgainUntilItWasOpened() {
        showFlux(Scripted(RunAdvice(DropRisk.LOW, emptySet(), talk = FeedSamples.item(0).fact.id)), tutor = true, service = missingFirst(cards = 1))
        answerAndMoveOn()

        compose.onNodeWithTag(RecapTag).assertIsDisplayed()
        compose.onNodeWithTag(TutorOfferTag).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_tutor_recap_title)).assertIsDisplayed()
        compose.onNodeWithText(FeedSamples.item(0).prompt).assertIsDisplayed()
        compose.onRoot().saveScreenshot("flux_tutor_recap_dark")

        compose.onNodeWithTag(TutorButtonTag).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, invites.size)
        compose.onAllNodesWithTag(TutorOfferTag).assertCountEquals(0)
    }

    @Test
    fun withATutorTheHelpPageSaysWhenATalkIsProposed() {
        showFlux(Scripted(), tutor = true)
        compose.onNodeWithTag(MenuTag).performClick()
        compose.onNodeWithTag(MenuHowTag).performClick()
        compose.waitForIdle()

        compose.onNodeWithText(text(R.string.flux_how_pace_tutor)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theHelpPageSaysHowFluxAdaptsAndWhatItNeverChanges() {
        showFlux(Scripted())
        compose.onNodeWithTag(MenuTag).performClick()
        compose.onNodeWithTag(MenuHowTag).performClick()
        compose.waitForIdle()

        compose.onNodeWithText(text(R.string.flux_how_pace_title)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_how_pace_habits)).performScrollTo().assertIsDisplayed()
    }
}
