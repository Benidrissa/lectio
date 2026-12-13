package io.github.benidrissa.lectio.feature.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.model.TranslationAvailability
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationFailure
import io.github.benidrissa.lectio.model.TranslationHint
import io.github.benidrissa.lectio.model.TranslationPhase
import io.github.benidrissa.lectio.model.TranslationProblem
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The translation in the reader's screen: entry, sheets, strip, text, problem card and long press, on the JVM against `FakeTranslator`. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ReaderTranslationScreenTest {
    @get:Rule val compose = createComposeRule()

    private val id = Samples.ARTICLE_ID

    /**
     * [noteSeen]: the person has already said yes to the cloud for translation; false shows the confirmation of a first use.
     * [used]: the person has turned the translation on once on this phone, so the text answers a long press.
     */
    private fun show(graph: LectioGraph, startBlock: Int? = null, theme: ThemeMode = ThemeMode.LIGHT, noteSeen: Boolean = true, used: Boolean = true) {
        if (noteSeen) runBlocking { graph.settings.update { it.copy(hintsSeen = it.hintsSeen + AppSettings.HINT_TRANSLATION_NOTE) } }
        if (used) runBlocking { graph.settings.update { it.copy(hintsSeen = it.hintsSeen + AppSettings.HINT_TRANSLATION_USED) } }
        compose.setContent {
            Themed(graph, theme) {
                ReaderScreen(
                    documentId = id,
                    sessionId = null,
                    onExit = {},
                    onOpenVoices = {},
                    onOpenSources = {},
                    onBack = {},
                    startBlock = startBlock,
                )
            }
        }
        compose.waitForReader()
    }

    private fun FakeGraph.display(display: TranslationDisplay) = runBlocking { translator.setDisplay(id, display) }

    private fun FakeGraph.shownDisplay() = runBlocking { translator.document(id).first().display }

    private fun translated(prefix: String) = hasText("[T] $prefix", substring = true)

    private fun noCloud(graph: FakeGraph, local: Boolean = false) {
        graph.translator.availability = TranslationAvailability(if (local) AiEngineKind.LOCAL_MODEL else null, cloudReady = false, localReady = local, hint = TranslationHint.ADD_CLOUD_KEY)
    }

    // ---- entry and sheet ----------------------------------------------------------------------------------------------------

    @Test
    fun theTranslationButtonOpensTheSheetWithItsTwoDropdownsAndTheNote() {
        show(FakeGraph())
        compose.onNodeWithTag("reader_translation").assertIsDisplayed()
        compose.onNodeWithTag("reader_translation").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("reader_tr_language").assertIsDisplayed()
        compose.onNodeWithTag("reader_tr_display").assertIsDisplayed()
        compose.onNodeWithTag("reader_tr_direction").assertIsDisplayed()
        compose.onNodeWithText("Du français vers l'anglais").assertIsDisplayed()
        compose.onNode(hasText("Traduction automatique", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("Rien n'a été dépensé pour ce document.").assertIsDisplayed()
    }

    @Test
    fun theMenuHasTheSameEntry() {
        show(FakeGraph())
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_translation").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("reader_tr_display").assertIsDisplayed()
    }

    @Test
    fun theSheetShowsWhatTheDocumentHasCost() {
        val graph = FakeGraph()
        graph.translator.setSpent(id, 0.12)
        show(graph)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.await { compose.exists("reader_tr_spent") }
        compose.onNodeWithTag("reader_tr_spent").assertIsDisplayed()
        assertTrue(compose.onNodeWithTag("reader_tr_spent").fetchSemanticsNode().config.toString().contains("0,12"))
    }

    @Test
    fun choosingTheTranslationInTheSheetShowsTheTranslatedText() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.onNodeWithContentDescription("Affichage: Texte original").performClick()
        compose.onNodeWithText("La traduction remplace le texte").performClick()
        compose.await { compose.onAllNodes(translated("Le survol consiste")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(TranslationDisplay.TRANSLATION, graph.shownDisplay())
        assertFalse("the sheet closes when the person chose", compose.exists("reader_sheet"))
    }

    @Test
    fun correctingTheLanguageChangesTheDirectionInWords() {
        val graph = FakeGraph()
        show(graph)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.onNodeWithContentDescription("Langue du document: Français").performClick()
        compose.onNodeWithText("Le texte est traduit en français").performClick()
        compose.await { compose.onAllNodes(hasText("De l'anglais vers le français")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("en", runBlocking { graph.translator.document(id).first().sourceLanguage })
    }

    // ---- the text -----------------------------------------------------------------------------------------------------------

    @Test
    fun theTranslationReplacesTheTextAndTheOriginalIsGone() {
        val graph = FakeGraph()
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph)
        compose.await { compose.onAllNodes(translated("Le survol consiste")).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasText("Le survol consiste à parcourir un texte plus vite", substring = true).and(androidx.compose.ui.test.hasText("[T]", substring = true).not()))
            .fetchSemanticsNodes().let { assertTrue("the original paragraph is not shown twice", it.isEmpty()) }
        assertTrue(graph.translator.calls.any { it.startsWith("follow $id") })
    }

    @Test
    fun bothShowsTheOriginalThenItsTranslationUnderIt() {
        val graph = FakeGraph()
        graph.display(TranslationDisplay.BOTH)
        show(graph)
        compose.await { compose.exists("reader_translated_under") }
        compose.onNode(hasText("Le survol consiste à parcourir un texte plus vite", substring = true).and(hasText("[T]", substring = true).not())).assertExists()
        compose.onNode(translated("Le survol consiste")).assertExists()
        // A heading is repeated too, in its own style; a block kept as it is appears once (the references are kept by the fake).
        compose.onNodeWithTag("reader_list").performScrollToIndex(17)
        compose.await { compose.onAllNodes(hasText("Duggan, G. B.", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, compose.onAllNodes(hasText("Duggan, G. B.", substring = true)).fetchSemanticsNodes().size)
    }

    @Test
    fun aBlockNotTranslatedYetShowsTheOriginalAndNothingMoves() {
        val graph = FakeGraph()
        graph.translator.translateOnFollow = false
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph, startBlock = 7)
        compose.advance(900)
        val before = compose.firstVisibleBlock()
        compose.onNode(hasText("Environ trente-deux étudiants", substring = true)).assertExists()
        // The translation of blocks above the screen arrives: the list does not move.
        val session = graph.translator.sessions.last()
        compose.runOnIdle { for (i in 2..6) session.translateBlock(i) }
        compose.advance(300)
        assertEquals(before, compose.firstVisibleBlock())
        assertEquals(7, compose.firstVisibleBlock())
    }

    @Test
    fun aBlockTheEngineCouldNotTranslateStaysInTheOriginalWithAWayToTryAgain() {
        val graph = FakeGraph()
        graph.translator.translateOnFollow = false
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph)
        compose.await { graph.translator.sessions.isNotEmpty() }
        compose.runOnIdle { graph.translator.sessions.last().fail(2, TranslationFailure.REFUSED) }
        compose.await { compose.exists("reader_translation_failed") }
        compose.onNode(hasText("Le survol consiste à parcourir", substring = true)).assertExists()
        compose.onNodeWithText("Ce passage n'a pas pu être traduit.").assertIsDisplayed()
        graph.translator.translateOnFollow = true
        compose.onNodeWithTag("reader_translation_retry").performClick()
        compose.await { compose.onAllNodes(translated("Le survol consiste")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(graph.translator.calls.any { it == "retranslate $id 2" })
    }

    @Test
    fun searchShowsTheOriginalBecauseItWorksOnTheOriginalText() {
        val graph = FakeGraph()
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph)
        compose.await { compose.onAllNodes(translated("Le survol consiste")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("reader_search").performClick()
        compose.await { compose.onAllNodes(translated("Le survol consiste")).fetchSemanticsNodes().isEmpty() }
        compose.onNode(hasText("Le survol consiste à parcourir", substring = true)).assertExists()
        val calls = graph.translator.calls.size
        compose.onNodeWithTag("reader_search_close").performClick()
        compose.await { compose.onAllNodes(translated("Le survol consiste")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(graph.translator.calls.size >= calls)
    }

    // ---- the strip ----------------------------------------------------------------------------------------------------------

    @Test
    fun noStripBeforeTheTranslationHasBeenUsed() {
        show(FakeGraph())
        assertFalse(compose.exists("reader_tr_strip"))
    }

    @Test
    fun theStripSwitchesBetweenTheTranslationAndTheOriginalWithOneTouch() {
        val graph = FakeGraph()
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph)
        compose.await { compose.exists("reader_tr_strip") }
        compose.onNodeWithText("Traduction en anglais · Voir l'original").assertIsDisplayed()
        compose.onNodeWithTag("reader_tr_strip").performClick()
        compose.await { compose.onAllNodes(hasText("Texte original · Voir la traduction")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(TranslationDisplay.ORIGINAL, graph.shownDisplay())
        compose.await { compose.onAllNodes(translated("Le survol consiste")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("reader_tr_strip").performClick()
        compose.await { compose.onAllNodes(translated("Le survol consiste")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(TranslationDisplay.TRANSLATION, graph.shownDisplay())
    }

    @Test
    fun theStripSaysTextAndTranslationInBothAndWorkInProgress() {
        val graph = FakeGraph()
        graph.display(TranslationDisplay.BOTH)
        show(graph)
        compose.await { compose.exists("reader_tr_strip") }
        compose.onNodeWithText("Texte et traduction · Voir l'original").assertIsDisplayed()
        compose.runOnIdle { graph.translator.sessions.last().set(phase = TranslationPhase.WORKING, pendingBlocks = 3) }
        compose.await { compose.onAllNodes(hasText("Traduction en cours…", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { graph.translator.sessions.last().set(phase = TranslationPhase.IDLE, pendingBlocks = 0) }
        compose.await { compose.onAllNodes(hasText("Traduction en cours…", substring = true)).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun theStripGoesWithTheBars() {
        val graph = FakeGraph()
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph)
        compose.await { compose.exists("reader_tr_strip") }
        compose.onRoot().performTouchInput { click(Offset(width * 0.5f, height * 0.4f)) }
        compose.advance(600)
        assertFalse("bars hidden: the strip is out of the semantics tree", compose.exists("reader_tr_strip"))
        compose.onRoot().performTouchInput { click(Offset(width * 0.5f, height * 0.4f)) }
        compose.advance(600)
        assertTrue(compose.exists("reader_tr_strip"))
    }

    // ---- first use ----------------------------------------------------------------------------------------------------------

    @Test
    fun theFirstUseSheetStoresTheKeyAndTheConsentThenShowsTheTranslation() {
        val graph = FakeGraph()
        noCloud(graph, local = false)
        show(graph)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.onNodeWithContentDescription("Affichage: Texte original").performClick()
        compose.onNodeWithText("La traduction remplace le texte").performClick()
        compose.await { compose.exists("reader_tr_key") }
        // What is sent, to whom, and what it costs.
        compose.onNodeWithTag("reader_tr_setup_sent").assertIsDisplayed()
        compose.onNodeWithTag("reader_tr_setup_cost").assertIsDisplayed()
        // The agreement is off by default and nothing can be saved without it and a key.
        compose.onNodeWithTag("reader_tr_save").assertIsNotEnabled()
        compose.onNodeWithTag("reader_tr_key").performTextInput("sk-ant-test-key")
        compose.onNodeWithTag("reader_tr_save").assertIsNotEnabled()
        // The key is masked: the field is a password field (its text is shown as dots and is not read aloud).
        assertTrue(compose.onNodeWithTag("reader_tr_key").fetchSemanticsNode().config.contains(androidx.compose.ui.semantics.SemanticsProperties.Password))
        compose.onNodeWithTag("reader_tr_consent").performClick()
        compose.onNodeWithTag("reader_tr_save").assertIsEnabled()
        // With no model on the phone, the sheet says where to install one.
        compose.onNodeWithTag("reader_tr_setup_no_model").assertExists()
        assertTrue(graph.translator.calls.none { it.startsWith("open") })
        // The sheet is longer now: the button is reached by scrolling, as a person does.
        compose.onNodeWithTag("reader_tr_save").performScrollTo()
        compose.onNodeWithTag("reader_tr_save").performClick()
        compose.await { compose.onAllNodes(translated("Le survol consiste")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(graph.ai.status.value.cloudKeySet)
        assertTrue(graph.ai.status.value.cloudConsent)
        assertEquals(TranslationDisplay.TRANSLATION, graph.shownDisplay())
    }

    @Test
    fun withoutAModelOnThePhoneTheFirstUseSheetOffersNoPhoneChoice() {
        val graph = FakeGraph()
        noCloud(graph, local = false)
        show(graph)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.onNodeWithContentDescription("Affichage: Texte original").performClick()
        compose.onNodeWithText("Les deux").performClick()
        compose.await { compose.exists("reader_tr_key") }
        assertFalse(compose.exists("reader_tr_use_phone"))
        assertTrue(textOf("reader_tr_setup_no_model").contains("Réglages, IA"))
    }

    // ---- the cloud agreement given before translation existed; the phone's model ------------------------------------------

    @Test
    fun theFirstUseSheetSaysWhatTheLongPressSends() {
        val graph = FakeGraph()
        show(graph, noteSeen = false)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.onNodeWithContentDescription("Affichage: Texte original").performClick()
        compose.onNodeWithText("La traduction remplace le texte").performClick()
        compose.await { compose.exists("reader_tr_confirm") }
        val said = textOf("reader_tr_setup_sent")
        assertTrue(said, said.contains("rien tant que le texte original est affiché, hormis le passage ou le mot sur lequel vous appuyez longuement"))
    }

    @Test
    fun theTranslationSheetSaysInOneLineThatALongPressShowsTheTranslation() {
        show(FakeGraph())
        compose.onNodeWithTag("reader_translation").performClick()
        compose.await { compose.exists("reader_tr_longpress_hint") }
        assertEquals("Un appui long sur un passage en montre la traduction.", textOf("reader_tr_longpress_hint"))
    }

    @Test
    fun aLongPressOnTheTextDoesNothingUntilTheTranslationHasBeenUsed() {
        val graph = FakeGraph()
        show(graph, used = false)
        compose.onNode(hasText("Lire coûte du temps", substring = true)).performTouchInput { longClick() }
        compose.advance(1_000)
        assertFalse(compose.exists("reader_peek_original"))
        assertFalse(compose.exists("reader_tr_key"))
        assertTrue("nothing was sent or opened: " + graph.translator.calls, graph.translator.calls.isEmpty())
    }

    @Test
    fun aKeyAndAnAgreementGivenBeforeAskForOneYesBeforeTheFirstTranslationAndItNeverComesBack() {
        val graph = FakeGraph()
        show(graph, noteSeen = false)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.onNodeWithContentDescription("Affichage: Texte original").performClick()
        compose.onNodeWithText("La traduction remplace le texte").performClick()
        compose.await { compose.exists("reader_tr_confirm") }
        // What is sent and to whom, the cost, a button that says yes; no key to type and no switch.
        compose.onNodeWithTag("reader_tr_setup_sent").assertIsDisplayed()
        compose.onNodeWithTag("reader_tr_setup_cost").assertIsDisplayed()
        assertFalse(compose.exists("reader_tr_key"))
        assertFalse(compose.exists("reader_tr_consent"))
        compose.advance(1_000)
        assertTrue("nothing is sent before the yes", graph.translator.calls.none { it.startsWith("open") || it.startsWith("follow") })
        compose.onNodeWithTag("reader_tr_confirm").performClick()
        compose.await { compose.onAllNodes(translated("Le survol consiste")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(TranslationDisplay.TRANSLATION, graph.shownDisplay())
        assertTrue(AppSettings.HINT_TRANSLATION_NOTE in graph.settings.state.value.hintsSeen)
        // Back to the original and to the translation again: no sheet.
        compose.onNodeWithTag("reader_tr_strip").performClick()
        compose.await { compose.exists("reader_tr_strip") && graph.shownDisplay() == TranslationDisplay.ORIGINAL }
        compose.onNodeWithTag("reader_tr_strip").performClick()
        compose.await { graph.shownDisplay() == TranslationDisplay.TRANSLATION }
        assertFalse(compose.exists("reader_tr_confirm"))
    }

    @Test
    fun withoutAKeyAModelOnThePhoneTranslatesAtOnceAndTheStripSaysSoAndOffersAKey() {
        val graph = FakeGraph()
        noCloud(graph, local = true)
        show(graph, noteSeen = false)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.onNodeWithContentDescription("Affichage: Texte original").performClick()
        compose.onNodeWithText("La traduction remplace le texte").performClick()
        compose.await { compose.onAllNodes(translated("Le survol consiste")).fetchSemanticsNodes().isNotEmpty() }
        assertFalse("no first-use sheet", compose.exists("reader_tr_key") || compose.exists("reader_tr_confirm"))
        compose.await { compose.exists("reader_tr_strip_phone") }
        assertTrue(textOf("reader_tr_strip_phone").contains("nettement plus basse"))
        compose.onNodeWithTag("reader_tr_strip_add_key").performClick()
        compose.await { compose.exists("reader_tr_key") }
    }

    @Test
    fun withoutAKeyAModelOnThePhoneAnswersALongPressAtOnce() {
        val graph = FakeGraph()
        noCloud(graph, local = true)
        show(graph, noteSeen = false)
        compose.onNode(hasText("Lire coûte du temps", substring = true)).performTouchInput { longClick() }
        compose.await { compose.exists("reader_peek_original") }
        assertFalse(compose.exists("reader_tr_key") || compose.exists("reader_tr_confirm"))
        compose.await { graph.translator.calls.any { it == "translateBlock $id 4" } }
    }

    @Test
    fun theTranslationSheetSaysThatThePhoneIsTranslatingAndOffersAKey() {
        val graph = FakeGraph()
        noCloud(graph, local = true)
        show(graph)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.await { compose.exists("reader_tr_phone_note") }
        assertTrue(textOf("reader_tr_phone_note").contains("nettement plus basse"))
        compose.onNodeWithTag("reader_tr_add_key").performClick()
        compose.await { compose.exists("reader_tr_key") }
    }

    // ---- problems -----------------------------------------------------------------------------------------------------------

    private fun withProblem(problem: TranslationProblem, local: Boolean = true, spent: Double = 2.0): FakeGraph {
        val graph = FakeGraph()
        graph.translator.availability = TranslationAvailability(AiEngineKind.CLOUD, cloudReady = true, localReady = local, hint = TranslationHint.NONE)
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph)
        compose.await { graph.translator.sessions.isNotEmpty() && compose.exists("reader_tr_strip") }
        compose.runOnIdle { graph.translator.sessions.last().set(phase = TranslationPhase.STOPPED, problem = problem, spentUsd = spent) }
        compose.await { compose.exists("reader_tr_problem") }
        return graph
    }

    private fun problemText() = compose.onNodeWithTag("reader_tr_problem_text").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text

    @Test
    fun everyProblemSaysOneSentenceAndOffersItsActions() {
        val expected =
            mapOf(
                TranslationProblem.KEY_REFUSED to "La clé n'a pas été acceptée par Anthropic.",
                TranslationProblem.BILLING to "Le crédit de votre compte Anthropic est épuisé, ou sa limite de dépense est atteinte.",
                TranslationProblem.OFFLINE to "Pas de connexion.",
                TranslationProblem.SERVICE_BUSY to "Le service est occupé.",
                TranslationProblem.RATE_LIMITED to "Le service est occupé.",
                TranslationProblem.SPENDING_PAUSE to "La traduction de ce document a coûté environ 2,00 $. Continuer ?",
                TranslationProblem.SAME_LANGUAGE to "Ce texte semble déjà être en anglais.",
                TranslationProblem.QUALITY to "Plusieurs passages n'ont pas pu être traduits correctement. La traduction est arrêtée.",
            )
        val graph = FakeGraph()
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph)
        compose.await { graph.translator.sessions.isNotEmpty() }
        for ((problem, text) in expected) {
            compose.runOnIdle { graph.translator.sessions.last().set(phase = TranslationPhase.STOPPED, problem = problem, spentUsd = 2.0) }
            compose.await { compose.exists("reader_tr_problem_text") && problemText() == text }
            assertEquals("$problem", text, problemText())
            for (action in problemActions(problem, phoneReady = true)) assertTrue("$problem $action", compose.exists("reader_tr_action_${action.name.lowercase()}"))
        }
    }

    @Test
    fun aSpendingPauseNeedsTheButtonAndTheButtonResumes() {
        val graph = withProblem(TranslationProblem.SPENDING_PAUSE)
        compose.advance(5_000)
        assertTrue(graph.translator.calls.none { it.startsWith("resume") })
        compose.onNodeWithTag("reader_tr_action_continue").performClick()
        compose.await { graph.translator.calls.any { it.startsWith("resume") } }
        compose.await { !compose.exists("reader_tr_problem") }
    }

    @Test
    fun theCardOffersThePhoneOnlyWhenAModelIsInstalledAndTheButtonDoesIt() {
        val graph = withProblem(TranslationProblem.OFFLINE, local = true)
        compose.onNodeWithTag("reader_tr_action_phone").assertIsDisplayed()
        compose.onNodeWithText("La qualité du modèle du téléphone est nettement plus basse.").assertIsDisplayed()
        assertTrue(graph.translator.calls.none { it.startsWith("continueOnPhone") })
        compose.onNodeWithTag("reader_tr_action_phone").performClick()
        compose.await { graph.translator.calls.any { it.startsWith("continueOnPhone") } }
    }

    @Test
    fun withoutAModelTheCardOffersNoPhone() {
        withProblem(TranslationProblem.OFFLINE, local = false)
        assertFalse(compose.exists("reader_tr_action_phone"))
        assertTrue(compose.exists("reader_tr_action_retry"))
    }

    @Test
    fun theOriginalButtonOfTheCardGoesBackToTheOriginal() {
        val graph = withProblem(TranslationProblem.QUALITY)
        compose.onNodeWithTag("reader_tr_action_original").performClick()
        compose.await { graph.shownDisplay() == TranslationDisplay.ORIGINAL }
        compose.await { !compose.exists("reader_tr_problem") }
        assertTrue(graph.translator.sessions.last().closed)
    }

    @Test
    fun aRefusedKeyOpensTheFirstUseSheetFromTheCard() {
        withProblem(TranslationProblem.KEY_REFUSED)
        compose.onNodeWithTag("reader_tr_action_fix_key").performClick()
        compose.await { compose.exists("reader_tr_key") }
    }

    @Test
    fun theProblemCardIsAPoliteLiveRegion() {
        withProblem(TranslationProblem.OFFLINE)
        val config = compose.onNodeWithTag("reader_tr_problem_text").fetchSemanticsNode().config
        assertEquals(androidx.compose.ui.semantics.LiveRegionMode.Polite, config[androidx.compose.ui.semantics.SemanticsProperties.LiveRegion])
    }

    // ---- failures, withdrawn agreement, and what a screen reader hears ----------------------------------------------------------------------------------------------

    private fun textOf(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text }

    @Test
    fun theProblemCardGoesWhileTheSearchShowsTheOriginal() {
        val graph = withProblem(TranslationProblem.OFFLINE)
        compose.onNodeWithTag("reader_search").performClick()
        compose.await { !compose.exists("reader_tr_problem") }
        assertFalse(compose.exists("reader_tr_strip"))
        compose.onNodeWithTag("reader_search_close").performClick()
        compose.await { compose.exists("reader_tr_problem") }
        assertTrue(graph.translator.calls.contains("rest $id"))
    }

    @Test
    fun theStripIsNotALiveRegionSoItIsNotReadEachTimeTheWorkStartsOrStops() {
        val graph = FakeGraph()
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph)
        compose.await { compose.exists("reader_tr_strip") }
        val strip = compose.onNodeWithTag("reader_tr_strip", useUnmergedTree = true).fetchSemanticsNode()
        val live = ArrayList<Any>()
        fun walk(node: androidx.compose.ui.semantics.SemanticsNode) {
            if (node.config.contains(androidx.compose.ui.semantics.SemanticsProperties.LiveRegion)) live.add(node)
            node.children.forEach(::walk)
        }
        walk(strip)
        assertTrue(live.isEmpty())
    }

    @Test
    fun aWithdrawnAgreementWithAStoredKeyAsksOnlyForTheAgreement() {
        val graph = FakeGraph()
        runBlocking {
            graph.ai.setCloudKey("sk-ant-stored")
            graph.ai.setCloudConsent(false)
        }
        graph.translator.availability = TranslationAvailability(null, cloudReady = false, localReady = false, hint = TranslationHint.ADD_CLOUD_KEY)
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph)
        compose.await { graph.translator.sessions.isNotEmpty() }
        compose.runOnIdle { graph.translator.sessions.last().set(phase = TranslationPhase.STOPPED, problem = TranslationProblem.CONSENT_WITHDRAWN) }
        compose.await { compose.exists("reader_tr_problem") }
        compose.onNodeWithTag("reader_tr_action_configure").performClick()
        compose.await { compose.exists("reader_tr_consent") }
        assertFalse(compose.exists("reader_tr_key"))
        compose.onNodeWithTag("reader_tr_key_stored").assertIsDisplayed()
        compose.onNodeWithTag("reader_tr_save").assertIsNotEnabled()
        compose.onNodeWithTag("reader_tr_consent").performClick()
        compose.onNodeWithTag("reader_tr_save").assertIsEnabled()
        compose.onNodeWithTag("reader_tr_save").performClick()
        compose.await { !compose.exists("reader_tr_consent") }
        assertTrue(graph.ai.status.value.cloudConsent)
    }

    private fun readAhead(graph: FakeGraph, on: Boolean) {
        graph.settings.state.value = graph.settings.state.value.copy(translation = graph.settings.state.value.translation.copy(readAhead = on))
    }

    private fun firstUseSentence(ahead: Boolean): String {
        val graph = FakeGraph()
        readAhead(graph, ahead)
        noCloud(graph)
        show(graph)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.onNodeWithContentDescription("Affichage: Texte original").performClick()
        compose.onNodeWithText("La traduction remplace le texte").performClick()
        compose.await { compose.exists("reader_tr_setup_sent") }
        return textOf("reader_tr_setup_sent")
    }

    @Test
    fun theFirstUseSheetTellsWhatIsSentWithThePagesAheadWhenTheyAreRead() {
        val sent = firstUseSentence(ahead = true)
        assertTrue(sent, "titre du document" in sent && "section" in sent && "termes" in sent && "pages d'avance" in sent)
        assertFalse("The old claim was untrue", sent.contains("Rien d'autre n'est envoyé"))
    }

    @Test
    fun theFirstUseSheetMentionsNoPagesAheadWhenTheyAreNotRead() {
        val sent = firstUseSentence(ahead = false)
        assertTrue(sent, "titre du document" in sent)
        assertFalse(sent, "d'avance" in sent)
    }

    @Test
    fun theSheetSaysTablesAreTranslatedAndPagesAheadOnlyWhenTheyAre() {
        val graph = FakeGraph()
        readAhead(graph, false)
        show(graph)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.await { compose.exists("reader_tr_scope") }
        val note = textOf("reader_tr_scope")
        assertTrue(note, "tableaux le sont aussi" in note)
        assertFalse(note, "d'avance" in note)
    }

    @Test
    fun anAmountBelowOneCentIsNotShownAsZero() {
        val graph = FakeGraph()
        graph.translator.setSpent(id, 0.003)
        show(graph)
        compose.onNodeWithTag("reader_translation").performClick()
        compose.await { compose.exists("reader_tr_spent") }
        val text = textOf("reader_tr_spent")
        assertTrue(text, text.startsWith("Moins de 0,01\u00A0$"))
    }

    // ---- long press ---------------------------------------------------------------------------------------------------------

    @Test
    fun aLongPressOpensThePeekWithoutTogglingTheBarsOrAnythingElse() {
        val graph = FakeGraph()
        show(graph)
        assertTrue(compose.exists("reader_tool_display"))
        compose.onNode(hasText("Lire coûte du temps", substring = true)).performTouchInput { longClick() }
        compose.await { compose.exists("reader_peek_original") }
        compose.onNodeWithTag("reader_peek_translation").assertIsDisplayed()
        compose.await { graph.translator.calls.any { it.startsWith("lookup") } }
        assertTrue(graph.translator.calls.any { it == "translateBlock $id 4" })
        assertTrue(graph.translator.calls.none { it.startsWith("follow") })
        compose.onNodeWithTag("reader_peek_word").assertExists()
        // The bars are still there after the sheet goes.
        compose.onNodeWithTag("reader_peek_close").performClick()
        compose.await { !compose.exists("reader_sheet") }
        compose.advance(600)
        assertTrue("a long press does not hide the bars", compose.exists("reader_tool_display"))
        assertEquals(TranslationDisplay.ORIGINAL, graph.shownDisplay())
        assertTrue(graph.translator.sessions.last().closed)
    }

    @Test
    fun aShortTouchStillTogglesTheBars() {
        show(FakeGraph())
        compose.onNode(hasText("Lire coûte du temps", substring = true)).performClick()
        compose.advance(600)
        assertFalse(compose.exists("reader_tool_display"))
    }

    @Test
    fun theLongPressOnTheTranslationShowsTheOriginalSentenceAndTheTranslation() {
        val graph = FakeGraph()
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph)
        compose.await { compose.onAllNodes(translated("Lire coûte")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(translated("Lire coûte")).performTouchInput { longClick(Offset(20f, 20f)) }
        compose.await { compose.exists("reader_peek_original") }
        val original = compose.onNodeWithTag("reader_peek_original").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text
        assertTrue(original, original.startsWith("Lire coûte du temps"))
        val translation = compose.onNodeWithTag("reader_peek_translation").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text
        assertTrue(translation, translation.startsWith("[T] Lire coûte du temps"))
        compose.onNodeWithTag("reader_peek_from_here").assertIsDisplayed()
    }

    @Test
    fun translatingFromHereSwitchesTheDisplay() {
        val graph = FakeGraph()
        show(graph)
        compose.onNode(hasText("Lire coûte du temps", substring = true)).performTouchInput { longClick() }
        compose.await { compose.exists("reader_peek_from_here") }
        compose.onNodeWithTag("reader_peek_from_here").performClick()
        compose.await { compose.onAllNodes(translated("Lire coûte")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(TranslationDisplay.TRANSLATION, graph.shownDisplay())
        assertFalse(compose.exists("reader_peek_original"))
    }

    @Test
    fun aLongPressWithoutAnEngineOpensTheFirstUseSheet() {
        val graph = FakeGraph()
        noCloud(graph)
        show(graph)
        compose.onNode(hasText("Lire coûte du temps", substring = true)).performTouchInput { longClick() }
        compose.await { compose.exists("reader_tr_key") }
        assertTrue(graph.translator.calls.none { it.startsWith("lookup") || it.startsWith("open") })
    }

    // ---- the table of contents ------------------------------------------------------------------------------------------------

    private fun openToc() {
        compose.onNodeWithTag("reader_menu").performClick()
        compose.onNodeWithTag("reader_menu_toc").performClick()
        compose.await { compose.exists("reader_toc_list") }
    }

    /** The texts of the line of the table for [section], as a screen reader gets them: the title, and what is under it. */
    private fun tocLine(section: Int): List<String> =
        compose.onAllNodes(hasTestTag("reader_toc_$section")).fetchSemanticsNodes().firstOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()

    private val headingBlocks = tocEntries(Samples.articleContent()).map { it.firstBlock }

    @Test
    fun theTableOfContentsReadsInTheLanguageOfTheTranslation() {
        val graph = FakeGraph()
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph)
        openToc()
        compose.await { tocLine(2) == listOf("[T] Introduction") }
        // Every title the table shows, in the place of the original.
        assertEquals(listOf("[T] Résumé"), tocLine(1))
        assertEquals(listOf("[T] Références"), tocLine(6))
        // The table asked for titles and nothing else: every block it named is a heading of the document.
        val asked = graph.translator.calls.filter { it.startsWith("followTitles $id ") }.flatMap { it.substringAfterLast(' ').split(',').filter(String::isNotEmpty).map(String::toInt) }
        assertTrue(asked.isNotEmpty())
        assertTrue("only headings: $asked", headingBlocks.containsAll(asked))
        // The filter finds a title by the words it is read in, and a touch still goes to its section.
        compose.onNodeWithTag("reader_toc_filter").performTextInput("[t] conc")
        compose.await { !compose.exists("reader_toc_3") }
        compose.onNodeWithTag("reader_toc_5").performClick()
        compose.await { !compose.exists("reader_sheet") }
        compose.await { compose.onAllNodes(translated("Conclusion")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("followTitles $id ", graph.translator.calls.last { it.startsWith("followTitles") })
    }

    @Test
    fun withBothShownTheTableHasEachTitleAndItsTranslationUnderIt() {
        val graph = FakeGraph()
        graph.display(TranslationDisplay.BOTH)
        show(graph)
        openToc()
        compose.await { tocLine(2) == listOf("Introduction", "[T] Introduction") }
        assertTrue(compose.onAllNodes(hasTestTag("reader_toc_translated_2"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertEquals(listOf("Méthode", "[T] Méthode"), tocLine(3))
    }

    @Test
    fun withTheOriginalShownTheTableIsTheDocumentsOwnAndAsksForNothing() {
        val graph = FakeGraph()
        show(graph)
        openToc()
        assertEquals(listOf("Introduction"), tocLine(2))
        compose.advance(1_000)
        assertEquals(listOf("Introduction"), tocLine(2))
        assertTrue(graph.translator.calls.none { it.startsWith("followTitles") || it.startsWith("open") })
    }

    @Test
    fun aTitleStaysAsWrittenUntilItsTranslationComes() {
        val graph = FakeGraph()
        graph.translator.translateOnFollow = false
        graph.display(TranslationDisplay.TRANSLATION)
        show(graph)
        openToc()
        compose.await { graph.translator.calls.any { it.startsWith("followTitles $id ") } }
        assertEquals(listOf("Introduction"), tocLine(2))
        // The translation arrives: the line changes without the table being touched.
        graph.translator.translateOnFollow = true
        graph.translator.sessions.last().followTitles(listOf(headingBlocks[2]))
        compose.await { tocLine(2) == listOf("[T] Introduction") }
        assertEquals(listOf("Méthode"), tocLine(3))
    }
}
