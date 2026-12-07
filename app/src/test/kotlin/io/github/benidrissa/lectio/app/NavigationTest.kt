package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.navigation.Routes
import io.github.benidrissa.lectio.app.navigation.tabTag
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.feature.library.ImportRequest
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The frame and the navigation with stand-in screens: the tabs, the bottom bar, and how a session moves from step to step. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class NavigationTest {
    @get:Rule val compose = createComposeRule()

    private val graph = FakeGraph()
    private val screens = StubScreens()
    private lateinit var nav: NavHostController

    private fun launch(pendingImport: ImportRequest? = null, pendingTab: String? = null) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.setContent {
            nav = rememberNavController()
            LectioApp(
                graph = graph,
                gate = NotificationGate(context),
                screens = screens,
                pendingImport = pendingImport,
                pendingTab = pendingTab,
                navController = nav,
            )
        }
        compose.waitForIdle()
    }

    private val route: String? get() = nav.currentBackStackEntry?.destination?.route

    private fun click(action: String) {
        compose.onNodeWithTag("action:$action").performClick()
        compose.waitForIdle()
    }

    private fun assertOn(screen: String) {
        compose.onNodeWithTag("screen:$screen").assertIsDisplayed()
    }

    private fun startSession(plan: ReadingPlan, goal: Goal = Goal.RETAIN) {
        val session = runBlocking { graph.sessions.start(Samples.ARTICLE_ID, DocType.SCIENTIFIC_ARTICLE, goal, 30, plan, "rule") }
        screens.sessionToStart = session.id
        launch()
        click("open-article")
        assertOn("document")
        click("start")
    }

    private fun sessionScreensOnStack(): List<String?> =
        nav.currentBackStack.value.map { it.destination.route }.filter {
            it in listOf(Routes.PREQUESTIONS, Routes.READER, Routes.RECALL, Routes.WRAPUP, Routes.DOCUMENT)
        }

    // ---- the tabs -------------------------------------------------------------------------------------------------------------

    @Test
    fun `the app starts on the library with the bottom bar`() {
        launch()
        assertOn("library")
        Routes.TABS.forEach { compose.onNodeWithTag(tabTag(it)).assertIsDisplayed() }
    }

    @Test
    fun `each tab of the bottom bar reaches its screen`() {
        launch()
        for (tab in listOf(Routes.REVIEWS, Routes.PROGRESS, Routes.SETTINGS, Routes.LIBRARY)) {
            compose.onNodeWithTag(tabTag(tab)).performClick()
            compose.waitForIdle()
            assertEquals(tab, route)
            assertOn(tab)
        }
    }

    @Test
    fun `the bottom bar shows only on the tabs`() {
        launch()
        click("open-article")
        assertOn("document")
        compose.onNodeWithTag(tabTag(Routes.LIBRARY)).assertDoesNotExistOrHidden()
        compose.runOnIdle { nav.popBackStack() }
        compose.waitForIdle()
        compose.onNodeWithTag(tabTag(Routes.LIBRARY)).assertIsDisplayed()
    }

    @Test
    fun `the reviews tab shows how many cards are due`() {
        graph.reviews.seed(dueAt = 0)
        val due = graph.reviews.all.value.size
        launch()
        // The count is made off the main thread, so wait for it rather than for the composition to be idle.
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(due.toString()) and hasAnyAncestor(hasTestTag(tabTag(Routes.REVIEWS))), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun `the sources and the voices open as settings pages above the current screen, and come back`() {
        launch()
        compose.onNodeWithTag(tabTag(Routes.REVIEWS)).performClick()
        compose.waitForIdle()
        click("sources")
        assertOn("settings-page")
        compose.onNodeWithTag("details:settings-page").assertTextContains("SOURCES", substring = true)
        click("exit")
        assertOn("reviews")
        click("voices")
        compose.onNodeWithTag("details:settings-page").assertTextContains("VOICES", substring = true)
    }

    @Test
    fun `a passage opened from the reviews goes to the reader at that block, outside any session`() {
        launch()
        compose.onNodeWithTag(tabTag(Routes.REVIEWS)).performClick()
        compose.waitForIdle()
        click("passage")
        assertOn("reader")
        compose.onNodeWithTag("details:reader").assertTextContains("doc=doc-article session=null block=3", substring = true)
        // Finishing there has no next step: it goes back to where the person came from.
        click("exit-done")
        assertOn("reviews")
    }

    @Test
    fun `the progress tab leads to the reviews tab`() {
        launch()
        compose.onNodeWithTag(tabTag(Routes.PROGRESS)).performClick()
        compose.waitForIdle()
        click("reviews")
        assertEquals(Routes.REVIEWS, route)
    }

    // ---- documents from outside -----------------------------------------------------------------------------------------------

    @Test
    fun `an import from another app brings the library to the front and is handed to it`() {
        val request = ImportRequest.FromUrl("https://example.org/a")
        launch(pendingImport = request)
        assertOn("library")
        compose.onNodeWithTag("details:library").assertTextContains("pending=$request", substring = true)
        click("consume-import")
        assertEquals(1, screens.consumedImports)
    }

    @Test
    fun `the reminder brings the reviews tab to the front`() {
        launch(pendingTab = Routes.REVIEWS)
        assertEquals(Routes.REVIEWS, route)
    }

    // ---- the session flow -----------------------------------------------------------------------------------------------------

    @Test
    fun `a skim alone goes document, reader, wrap-up, library`() {
        startSession(ReadingPlan(reading = ReadingMode.SKIM), Goal.TRIAGE)
        assertOn("reader")
        compose.onNodeWithTag("details:reader").assertTextContains("session=1", substring = true)
        click("exit-done")
        assertOn("wrapup")
        compose.onNodeWithTag("details:wrapup").assertTextContains("session=1", substring = true)
        click("finished")
        assertOn("library")
        assertTrue(sessionScreensOnStack().isEmpty())
    }

    @Test
    fun `pre-questions and reading go through the questions before the text, and have no recall`() {
        startSession(ReadingPlan(prequestions = true, spacedReviews = true))
        assertOn("prequestions")
        click("done")
        assertOn("reader")
        click("exit-done")
        assertOn("wrapup")
        click("finished")
        assertOn("library")
        assertTrue(sessionScreensOnStack().isEmpty())
    }

    @Test
    fun `the full routine goes through questions, text, recall and wrap-up`() {
        startSession(ReadingPlan(prequestions = true, reading = ReadingMode.SKIM_THEN_TARGETED, recall = true, spacedReviews = true))
        assertOn("prequestions")
        click("done")
        assertOn("reader")
        click("exit-done")
        assertOn("recall")
        click("done")
        assertOn("wrapup")
        click("finished")
        assertOn("library")
        assertTrue(sessionScreensOnStack().isEmpty())
    }

    @Test
    fun `the recall button of the reader leads to the recall, and the text is still under it`() {
        startSession(ReadingPlan(reading = ReadingMode.SKIM))
        click("exit-recall")
        assertOn("recall")
        click("back")
        assertOn("reader")
    }

    @Test
    fun `the questions button of the reader leads back to the same reader, not a second one`() {
        startSession(ReadingPlan(reading = ReadingMode.SKIM))
        click("exit-questions")
        assertOn("prequestions")
        click("done")
        assertOn("reader")
        assertEquals(1, nav.currentBackStack.value.count { it.destination.route == Routes.READER })
    }

    @Test
    fun `a passage opened from the recall goes to the text and back to the recall`() {
        startSession(ReadingPlan(reading = ReadingMode.SKIM, recall = true))
        click("exit-done")
        assertOn("recall")
        click("passage")
        assertOn("reader")
        compose.onNodeWithTag("details:reader").assertTextContains("session=null block=7", substring = true)
        click("back")
        assertOn("recall")
    }

    @Test
    fun `going back from the wrap-up after a recall returns to the text`() {
        startSession(ReadingPlan(reading = ReadingMode.SKIM, recall = true))
        click("exit-done")
        click("done")
        assertOn("wrapup")
        compose.runOnIdle { nav.popBackStack() }
        compose.waitForIdle()
        assertOn("reader")
    }
}

private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertDoesNotExistOrHidden() {
    val exists = runCatching { assertIsDisplayed() }.isSuccess
    assertTrue("The bottom bar must not be on screen here", !exists)
}
