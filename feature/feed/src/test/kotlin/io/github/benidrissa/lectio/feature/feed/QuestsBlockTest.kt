package io.github.benidrissa.lectio.feature.feed

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.feed.Quest
import io.github.benidrissa.lectio.feed.QuestBoard
import io.github.benidrissa.lectio.feed.QuestKind
import io.github.benidrissa.lectio.feed.service.QuestSource
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.FeedSamples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The quests of the day as the person sees them: the block, the chip of the header and the line under an answer. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w410dp-h900dp-xhdpi")
class QuestsBlockTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)
    private fun plural(id: Int, count: Int): String = context.resources.getQuantityString(id, count, count)

    private fun board(effort: Int = 2, revenge: Int = 1, lucid: Int = 1) =
        QuestBoard(20_000L, listOf(Quest(QuestKind.EFFORT, 5, effort), Quest(QuestKind.REVENGE, 1, revenge), Quest(QuestKind.LUCID, 3, lucid)))

    /** Answers each reading with the next board; the last one stays. */
    private class Scripted(vararg boards: QuestBoard) : QuestSource {
        private val left = ArrayDeque(boards.toList())

        override suspend fun board(now: Long): QuestBoard = if (left.size > 1) left.removeFirst() else left.first()
    }

    private fun showBlock(board: QuestBoard, mode: ThemeMode = ThemeMode.DARK, open: Boolean = true) {
        compose.setContent { LectioTheme(mode) { QuestsBlock(board, startOpen = open) } }
        compose.waitForIdle()
    }

    private fun showFlux(service: FakeFeedService, quests: QuestSource) {
        val graph = FakeGraph()
        val viewModel =
            FluxViewModel(feed = service, supply = null, documents = graph.documents, dictation = { graph.dictation }, workDispatcher = Dispatchers.Unconfined, quests = quests)
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph, LocalFeed provides service, LocalFeedSupply provides null) {
                LectioTheme(ThemeMode.DARK) { FluxRoute(viewModel, onOpenLibrary = {}, onOpenDocument = {}, onOpenSettings = {}) }
            }
        }
        compose.waitForIdle()
    }

    private fun answer(value: String = "Une réponse de plusieurs mots") {
        compose.onNodeWithTag(AnswerFieldTag).performTextInput(value)
        compose.waitForIdle()
        compose.onNodeWithTag(SureTag).performClick()
        compose.waitForIdle()
    }

    @Test
    fun theBlockNamesEachQuestWithWhatToDoHowFarAndWhy() {
        showBlock(board(lucid = 2))

        compose.onNodeWithText(text(R.string.flux_quests_title)).assertIsDisplayed()
        compose.onNodeWithTag(QuestsCountTag, useUnmergedTree = true).assertTextContains(text(R.string.flux_quests_count, 1, 3))
        // A quest under way: its name, its goal, « 2 sur 5 » and the line that says why.
        compose.onNodeWithTag(questTag(QuestKind.EFFORT), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_quest_effort_name)).assertIsDisplayed()
        compose.onNodeWithText(plural(R.plurals.flux_quest_effort_goal, 5)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_quest_progress, 2, 5)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_quest_effort_why)).assertIsDisplayed()
        // A quest done says so with a word.
        compose.onNodeWithText(plural(R.plurals.flux_quest_revenge_goal, 1)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_quest_complete)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_quest_progress, 2, 3)).assertIsDisplayed()
        compose.onAllNodesWithTag(QuestsAllDoneTag).assertCountEquals(0)
        compose.onRoot().saveScreenshot("flux_quests_block_dark")
    }

    @Test
    fun theReasonsOpenAndCloseWithATouchOnTheTitle() {
        showBlock(board(), open = false)
        // Closed: what to do and how far, without the reasons.
        compose.onNodeWithText(plural(R.plurals.flux_quest_effort_goal, 5)).assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.flux_quest_effort_why)).assertCountEquals(0)

        compose.onNodeWithTag(QuestsToggleTag).assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.flux_quest_effort_why)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_quest_lucid_why)).assertIsDisplayed()

        compose.onNodeWithTag(QuestsToggleTag).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(text(R.string.flux_quest_effort_why)).assertCountEquals(0)
    }

    @Test
    fun theBlockSaysWhenEveryQuestIsDoneInBothThemes() {
        showBlock(board(effort = 5, revenge = 1, lucid = 3), ThemeMode.LIGHT)

        compose.onNodeWithTag(QuestsCountTag, useUnmergedTree = true).assertTextContains(text(R.string.flux_quests_count, 3, 3))
        compose.onNodeWithTag(QuestsAllDoneTag).assertIsDisplayed()
        compose.onRoot().saveScreenshot("flux_quests_all_done_light")
    }

    @Test
    fun aDayWithoutQuestsDrawsNothing() {
        compose.setContent {
            LectioTheme(ThemeMode.DARK) {
                QuestsBlock(QuestBoard(20_000L, emptyList()))
                QuestsChip(QuestBoard(20_000L, emptyList()))
            }
        }
        compose.waitForIdle()

        compose.onAllNodesWithTag(QuestsBlockTag).assertCountEquals(0)
        compose.onAllNodesWithTag(QuestsChipTag).assertCountEquals(0)
    }

    @Test
    fun everyQuestHasItsWords() {
        for (kind in QuestKind.values()) {
            val look = questLook(kind)
            for (target in listOf(1, 2, 5)) check(plural(look.goal, target).contains(target.toString())) { "$kind: goal for $target" }
            check(text(look.name).isNotBlank() && text(look.why).isNotBlank()) { "$kind: name or reason" }
        }
    }

    @Test
    fun theHeaderCountsTheQuestsAndAnAnswerThatCompletesOneSaysSo() {
        showFlux(FakeFeedService(), Scripted(board(lucid = 2), board(effort = 3, lucid = 3)))
        compose.onNodeWithTag(QuestsChipTag, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_quests_chip, 1, 3)).assertIsDisplayed()

        answer()

        compose.onNodeWithTag(QuestDoneTag).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_quest_done_line, text(R.string.flux_quest_lucid_name))).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_quests_chip, 2, 3)).assertIsDisplayed()
        compose.onRoot().saveScreenshot("flux_quests_done_dark")
    }

    @Test
    fun theHelpPageSaysWhatAQuestIsAndThatItPaysNothing() {
        showFlux(FakeFeedService(), Scripted(board()))
        compose.onNodeWithTag(MenuTag).performClick()
        compose.onNodeWithTag(MenuHowTag).performClick()
        compose.waitForIdle()

        compose.onNodeWithText(text(R.string.flux_how_quests_title)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_how_quests_pay)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theRecapShowsTheQuestsOfTheDay() {
        val service = FakeFeedService(run = FeedSamples.run().copy(items = listOf(FeedSamples.item(0))))
        showFlux(service, Scripted(board()))
        answer()
        compose.onNodeWithTag(NextTag).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(RecapTag).assertIsDisplayed()
        compose.onNodeWithTag(QuestsBlockTag).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.flux_quest_lucid_name)).assertIsDisplayed()
        // On the recap the reasons stay closed, so that the way on stays in sight without scrolling.
        compose.onAllNodesWithText(text(R.string.flux_quest_lucid_why)).assertCountEquals(0)
        compose.onNodeWithTag(FinishTag).assertIsDisplayed()
        compose.onRoot().saveScreenshot("flux_quests_recap_dark")
    }

    @Test
    fun theSoberModeShowsNoQuest() {
        val service = FakeFeedService(run = FeedSamples.run().copy(items = listOf(FeedSamples.item(0))))
        service.preferences = EngagementPrefs(sober = true)
        showFlux(service, Scripted(board(lucid = 2), board(lucid = 3)))
        compose.onAllNodesWithTag(QuestsChipTag, useUnmergedTree = true).assertCountEquals(0)

        answer()
        compose.onAllNodesWithTag(QuestDoneTag).assertCountEquals(0)
        compose.onNodeWithTag(NextTag).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(RecapTag).assertIsDisplayed()
        compose.onAllNodesWithTag(QuestsBlockTag).assertCountEquals(0)
    }
}
