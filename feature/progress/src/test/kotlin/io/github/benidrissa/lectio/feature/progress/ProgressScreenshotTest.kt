package io.github.benidrissa.lectio.feature.progress

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ProgressSummary
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.ui.LectioTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

/**
 * Screenshots of the whole screen. The test phone is as tall as the screen's content, so that the picture shows it all instead of
 * the first 740 dp that a real phone shows before scrolling.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h1900dp-xhdpi")
class ProgressScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val today = LocalDate.of(2023, 11, 14).toEpochDay()

    private fun sample(): ProgressSummary =
        FakeGraph().progress.summary.value.copy(
            activeDays = listOf(today - 19, today - 18, today - 16, today - 12, today - 11, today - 10, today - 8, today - 5, today - 4, today - 3, today - 1, today),
            activeDaysThisWeek = 2,
        )

    private fun shoot(summary: ProgressSummary, mode: ThemeMode, name: String) {
        compose.setContent {
            LectioTheme(mode) {
                ProgressContent(ProgressUiState(loaded = true, summary = summary), today, onOpenReviews = {}, onOpenSources = {})
            }
        }
        compose.waitForIdle()
        compose.onRoot().saveScreenshot(name)
    }

    @Test
    fun `with data, light`() = shoot(sample(), ThemeMode.LIGHT, "progress_data_light")

    @Test
    fun `with data, dark`() = shoot(sample(), ThemeMode.DARK, "progress_data_dark")

    @Test
    fun `with an earned encouragement, sepia`() =
        shoot(sample().copy(activeDaysThisWeek = 4, reviewsDone = 14, reviewsRemembered = 12, cardsDue = 0), ThemeMode.SEPIA, "progress_earned_sepia")

    @Test
    fun `without data, light`() = shoot(ProgressSummary(), ThemeMode.LIGHT, "progress_empty_light")

    @Test
    fun `without data, dark`() = shoot(ProgressSummary(), ThemeMode.DARK, "progress_empty_dark")
}
