package io.github.benidrissa.lectio.feature.progress

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ProgressSummary
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ProgressScreenTest {
    @get:Rule val compose = createComposeRule()

    private var reviews = 0
    private var sources = 0

    // Tuesday 14 November 2023, the day of the figures of FakeProgress.
    private val today = LocalDate.of(2023, 11, 14).toEpochDay()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun show(summary: ProgressSummary, mode: ThemeMode = ThemeMode.LIGHT, fontScale: Float? = null) {
        compose.setContent {
            val density = LocalDensity.current
            val provided = if (fontScale == null) density else Density(density.density, fontScale)
            CompositionLocalProvider(LocalDensity provides provided) {
                LectioTheme(mode) {
                    ProgressContent(
                        state = ProgressUiState(loaded = true, summary = summary),
                        today = today,
                        onOpenReviews = { reviews++ },
                        onOpenSources = { sources++ },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    /** What the sample person has done: figures of `FakeProgress`, with a calendar that matches today. */
    private fun sample(): ProgressSummary =
        FakeGraph().progress.summary.value.copy(
            activeDays = listOf(today - 19, today - 18, today - 16, today - 12, today - 11, today - 10, today - 8, today - 5, today - 4, today - 3, today - 1, today),
            activeDaysThisWeek = 2,
        )

    private fun everythingShown(): String = compose.onRoot(useUnmergedTree = true).printToString(Int.MAX_VALUE)

    @Test
    fun `the figures of the progress repository are shown as plain figures`() {
        show(sample())
        compose.onNodeWithTag("progress-quiz").assertTextContains(text(R.string.progress_out_of_percent, 9, 12, 75), substring = true)
        compose.onNodeWithTag("progress-recall").assertTextContains(text(R.string.progress_out_of_percent, 11, 16, 69), substring = true)
        compose.onNodeWithTag("progress-reviews-done").assertTextContains(text(R.string.progress_out_of_percent, 11, 14, 79), substring = true)
        compose.onNodeWithTag("progress-documents").assertTextContains(text(R.string.progress_out_of_percent, 1, 3, 33), substring = true)
        compose.onNodeWithTag("progress-useful").assertTextContains(text(R.string.progress_out_of_percent, 4, 5, 80), substring = true)
        compose.onNodeWithTag("progress-sessions").assertTextContains("7", substring = true)
    }

    @Test
    fun `the time spent is shown in hours and minutes as time spent mastering the documents`() {
        show(sample())
        compose.onNodeWithTag("progress-time").performScrollTo().assertTextContains("1 h 36", substring = true)
        compose.onNodeWithTag("progress-time").assertTextContains(text(R.string.progress_time_label), substring = true)
        compose.onNodeWithText(text(R.string.progress_time_note)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `regularity shows the days of the week and a calendar that is read as one sentence`() {
        show(sample())
        compose.onNodeWithTag("progress-week-days").performScrollTo().assertTextContains("2 jours actifs cette semaine")
        compose.onNodeWithTag(CalendarTag).performScrollTo().assertContentDescriptionContains("12 jours actifs", substring = true)
        compose.onNodeWithTag(CalendarTag).assertIsDisplayed()
    }

    @Test
    fun `one day is said in the singular`() {
        show(sample().copy(activeDaysThisWeek = 1))
        compose.onNodeWithTag("progress-week-days").performScrollTo().assertTextContains("1 jour actif cette semaine")
    }

    @Test
    fun `nothing in the screen speaks of reading speed, streaks or rankings`() {
        show(sample())
        val shown = everythingShown().lowercase()
        listOf("mots/minute", "mots par minute", "wpm", "vitesse", "série", "classement", "badge", "record").forEach {
            assertFalse("the screen must not show « $it »", shown.contains(it))
        }
        assertFalse(shown.contains('!'))
    }

    @Test
    fun `the review button appears only when cards are due`() {
        show(sample())
        compose.onNodeWithTag(ReviewNowTag).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Réviser maintenant").assertIsDisplayed()
        compose.onNodeWithTag(ReviewNowTag).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(ReviewNowTag).performClick()
        assertEquals(1, reviews)
    }

    @Test
    fun `without a card due there is no review button`() {
        show(sample().copy(cardsDue = 0))
        compose.onNodeWithTag("progress-cards-total").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ReviewNowTag).assertDoesNotExist()
    }

    @Test
    fun `without any card the screen says where cards come from and offers no button`() {
        show(sample().copy(cardsTotal = 0, cardsDue = 0))
        compose.onNodeWithText(text(R.string.progress_cards_empty)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ReviewNowTag).assertDoesNotExist()
    }

    @Test
    fun `the footer says the figures stay on the phone and opens the sources`() {
        show(sample())
        compose.onNodeWithText(text(R.string.progress_privacy)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Sur quoi s'appuie Lectio ?".replace(" ?", " ?")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(SourcesTag).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(SourcesTag).performClick()
        assertEquals(1, sources)
    }

    @Test
    fun `without data the screen says what will appear and shows no bar and no button`() {
        show(ProgressSummary())
        compose.onNodeWithText(text(R.string.progress_memory_empty)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.progress_documents_empty)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.progress_sessions_empty)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.progress_regularity_empty)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.progress_cards_empty)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(ReviewNowTag).assertDoesNotExist()
        compose.onNodeWithTag(EncouragementTag).assertDoesNotExist()
        compose.onNodeWithTag(CalendarTag).assertDoesNotExist()
    }

    @Test
    fun `with some data only, each missing figure says when it will appear`() {
        show(ProgressSummary(documentsTotal = 1, quizCorrect = 2, quizTotal = 4, sessionsTotal = 1, minutesActive = 12))
        compose.onNodeWithTag("progress-quiz").assertTextContains(text(R.string.progress_out_of_percent, 2, 4, 50), substring = true)
        compose.onNodeWithText(text(R.string.progress_recall_empty)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.progress_reviews_done_empty)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.progress_sessions_useful_empty)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("progress-time").performScrollTo().assertTextContains("12 min", substring = true)
    }

    @Test
    fun `an encouraging line shows only when it was earned`() {
        show(sample().copy(activeDaysThisWeek = 1, reviewsDone = 3, reviewsRemembered = 3))
        compose.onNodeWithTag(EncouragementTag).assertDoesNotExist()
    }

    @Test
    fun `an encouraging line is shown for a regular week`() {
        show(sample().copy(activeDaysThisWeek = 4, reviewsDone = 2, reviewsRemembered = 1))
        compose.onNodeWithTag(EncouragementTag).assertTextContains(text(R.string.progress_encourage_regular))
    }

    @Test
    fun `the screen keeps working with a very large system font`() {
        show(sample(), fontScale = 2f)
        compose.onNodeWithTag("progress-quiz").assertIsDisplayed()
        compose.onNodeWithTag(ReviewNowTag).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `the public screen follows the progress repository of the graph`() {
        val graph = FakeGraph()
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(ThemeMode.LIGHT) {
                    ProgressRoute(
                        onOpenReviews = { reviews++ },
                        onOpenSources = { sources++ },
                        clock = { today * 86_400_000L + 12 * 3_600_000L },
                        zone = ZoneOffset.UTC,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("progress-quiz").assertTextContains(text(R.string.progress_out_of_percent, 9, 12, 75), substring = true)
        graph.progress.summary.value = graph.progress.summary.value.copy(quizCorrect = 12, quizTotal = 12)
        compose.waitForIdle()
        compose.onNodeWithTag("progress-quiz").assertTextContains(text(R.string.progress_out_of_percent, 12, 12, 100), substring = true)
    }

    @Test
    fun `the exported entry point draws the screen`() {
        val graph = FakeGraph()
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                LectioTheme(ThemeMode.LIGHT) { ProgressScreen(onOpenReviews = { reviews++ }, onOpenSources = { sources++ }) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.progress_title)).assertIsDisplayed()
        compose.onNodeWithTag("progress-quiz").assertIsDisplayed()
    }
}
