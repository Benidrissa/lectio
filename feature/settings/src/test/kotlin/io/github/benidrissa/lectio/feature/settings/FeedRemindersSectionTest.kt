package io.github.benidrissa.lectio.feature.settings

import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.DailyGoal
import io.github.benidrissa.lectio.model.EngagementPrefs
import io.github.benidrissa.lectio.model.FeedService
import io.github.benidrissa.lectio.model.JudgeMode
import io.github.benidrissa.lectio.model.NudgeMode
import io.github.benidrissa.lectio.testing.FakeFeedService
import io.github.benidrissa.lectio.testing.FakeGraph
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class FeedRemindersSectionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val graph = FakeGraph()
    private val fake = FakeFeedService()
    private var service: FeedService = fake
    private var answerToPermission = false
    private val registry =
        ScriptedRegistry { contract, _ ->
            if (contract is ActivityResultContracts.RequestPermission) {
                if (answerToPermission) notificationsAllowed(true)
                answerToPermission
            } else {
                null
            }
        }

    /** A Tuesday morning, UTC. */
    private val now = Instant.parse("2026-12-08T10:00:00Z").toEpochMilli()
    private val week = 7L * 24 * 60 * 60 * 1000
    private val prefs get() = fake.preferences

    private fun notificationsAllowed(allowed: Boolean) {
        val manager = ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(manager).setNotificationsEnabled(allowed)
    }

    /** The whole page, with the service of Flux provided (or not). */
    private fun openPage(provided: FeedService? = service) {
        compose.show(graph, registry) {
            CompositionLocalProvider(LocalFeedSettings provides provided) { SettingsHost(start = SettingsPage.REMINDERS) }
        }
        compose.settle()
    }

    /** The section alone, with a clock that stands still. */
    private fun openSection(settings: AppSettings = AppSettings()) {
        compose.show(graph, registry) {
            CompositionLocalProvider(LocalFeedSettings provides service) {
                Scrolling { FeedRemindersSection(settings, notificationsAllowed = true, onNotificationsNeeded = {}, clock = { now }, zone = ZoneOffset.UTC) }
            }
        }
        compose.settle()
    }

    @Composable
    private fun Scrolling(content: @Composable () -> Unit) {
        Column(Modifier.verticalScroll(rememberScrollState())) { content() }
    }

    private fun dropdown(label: String, shown: String) = compose.onNode(hasContentDescription("$label: $shown"))

    private fun pick(label: String, shown: String, option: String) {
        dropdown(label, shown).performScrollTo().performClick()
        compose.settle()
        compose.onAllNodesWithText(option).onLast().performClick()
        compose.settle()
    }

    // ---- nothing provided: the page is what it was ----

    @Test
    fun `without a service the section is absent and the page keeps its own sentences`() {
        openPage(provided = null)
        compose.onNodeWithTag(FluxSectionTag).assertDoesNotExist()
        compose.onNodeWithTag(FluxUnreadableTag).assertDoesNotExist()
        compose.onNodeWithText("Une notification discrète par jour au plus, seulement quand des fiches sont à revoir.").assertExists()
        compose.onNodeWithText("il ne s'affiche que lorsque des fiches sont à revoir", substring = true).assertExists()
    }

    @Test
    fun `nothing is shown until the preferences are read`() {
        val gate = CompletableDeferred<Unit>()
        service =
            object : FeedService by fake {
                override suspend fun prefs(): EngagementPrefs {
                    gate.await()
                    return fake.prefs()
                }
            }
        openPage()
        compose.onNodeWithTag(FluxSectionTag).assertDoesNotExist()
        compose.onNodeWithTag(FluxEnabledTag).assertDoesNotExist()
        // While Flux's settings are being read the page guesses nothing: neither the sentence of before Flux nor the one of Flux.
        compose.onNodeWithText("Une notification discrète par jour au plus, seulement quand des fiches sont à revoir.").assertDoesNotExist()
        compose.onNodeWithText("Les rappels de Flux remplacent", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Aucun serveur n'est utilisé", substring = true).assertDoesNotExist()
        gate.complete(Unit)
        compose.settle()
        compose.onNodeWithTag(FluxSectionTag).assertExists()
        compose.onNodeWithText("Les rappels de Flux remplacent", substring = true).assertExists()
    }

    // ---- each control writes what it shows, and shows it again after the write ----

    @Test
    fun `the goal drop-down writes its value and shows it again`() {
        openSection()
        dropdown("Objectif du jour", "Normal").assertExists()
        pick("Objectif du jour", "Normal", "Soutenu")
        assertEquals(DailyGoal.STEADY, prefs.goal)
        dropdown("Objectif du jour", "Soutenu").assertExists()
        pick("Objectif du jour", "Soutenu", "Doux")
        assertEquals(DailyGoal.SOFT, prefs.goal)
        dropdown("Objectif du jour", "Doux").assertExists()
        compose.onNodeWithText("Peu de points, pour les jours chargés.").assertExists()
    }

    @Test
    fun `the goal says no number, only that the first days are lighter`() {
        openSection()
        compose.onNodeWithText("Les trois premiers jours, l'objectif est réduit de moitié.", substring = true).assertExists()
    }

    @Test
    fun `the reminders drop-down writes its value and shows it again`() {
        openSection()
        dropdown("Rappels", "Un par jour et série en danger").assertExists()
        pick("Rappels", "Un par jour et série en danger", "Un par jour")
        assertEquals(NudgeMode.DAILY, prefs.nudges)
        dropdown("Rappels", "Un par jour").assertExists()
        pick("Rappels", "Un par jour", "Aucun")
        assertEquals(NudgeMode.NONE, prefs.nudges)
        dropdown("Rappels", "Aucun").assertExists()
    }

    @Test
    fun `the exercises drop-down writes dictation on or off`() {
        openSection()
        pick("Exercices", "Tous", "Sans dictée")
        assertFalse(prefs.dictationEnabled)
        dropdown("Exercices", "Sans dictée").assertExists()
        pick("Exercices", "Sans dictée", "Tous")
        assertTrue(prefs.dictationEnabled)
    }

    @Test
    fun `the judgement drop-down writes the mode, and says what a self-graded answer is worth`() {
        openSection()
        pick("Jugement", "Automatique", "Auto-évaluation")
        assertEquals(JudgeMode.SELF, prefs.judgeMode)
        dropdown("Jugement", "Auto-évaluation").assertExists()
        pick("Jugement", "Auto-évaluation", "Automatique")
        assertEquals(JudgeMode.RULES, prefs.judgeMode)
        dropdown("Jugement", "Automatique").assertExists()
    }

    @Test
    fun `the descriptions of the judgement are the true ones`() {
        openSection()
        dropdown("Jugement", "Automatique").performScrollTo().performClick()
        compose.settle()
        compose.onAllNodesWithText("Une réponse auto-évaluée rapporte moitié moins de points.", substring = true).onLast().assertExists()
        compose.onAllNodesWithText("compare votre réponse aux mots clés", substring = true).onLast().assertExists()
    }

    @Test
    fun `haptics and the sober mode are switches that write, and there is no sound option`() {
        openSection()
        assertTrue(prefs.haptics)
        compose.tap(FluxHapticsTag)
        assertFalse(prefs.haptics)
        compose.tap(FluxHapticsTag)
        assertTrue(prefs.haptics)
        assertFalse(prefs.sober)
        compose.tap(FluxSoberTag)
        assertTrue(prefs.sober)
        assertFalse(prefs.sound)
        compose.onNodeWithText("Vibration et son", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Son", substring = true).assertDoesNotExist()
    }

    @Test
    fun `switching Flux off hides the rest, says what stays, and switching on brings it back`() {
        openSection()
        compose.onNodeWithTag(FluxGoalTag).assertExists()
        compose.tap(FluxEnabledTag)
        assertFalse(prefs.enabled)
        compose.onNodeWithTag(FluxGoalTag).assertDoesNotExist()
        compose.onNodeWithTag(FluxPauseTag).assertDoesNotExist()
        compose.onNodeWithTag(FluxOffNoteTag).assertExists()
        compose.onNodeWithText("Rien n'est supprimé", substring = true).assertExists()
        compose.tap(FluxEnabledTag)
        assertTrue(prefs.enabled)
        compose.onNodeWithTag(FluxGoalTag).assertExists()
        compose.onNodeWithTag(FluxOffNoteTag).assertDoesNotExist()
    }

    @Test
    fun `a change is made on the stored value, not on a copy the screen kept`() {
        openSection()
        // Another writer changes a preference after the section has read it.
        fake.preferences = fake.preferences.copy(sober = true, haptics = false)
        pick("Objectif du jour", "Normal", "Soutenu")
        assertEquals(DailyGoal.STEADY, prefs.goal)
        assertTrue(prefs.sober)
        assertFalse(prefs.haptics)
    }

    @Test
    fun `what is shown is what the service stored, even when it adjusted the value`() {
        service =
            object : FeedService by fake {
                override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) {
                    fake.updatePrefs { transform(it).let { next -> if (next.goal == DailyGoal.STEADY) next.copy(goal = DailyGoal.NORMAL) else next } }
                }
            }
        openSection()
        pick("Objectif du jour", "Normal", "Soutenu")
        dropdown("Objectif du jour", "Normal").assertExists()
        assertEquals(DailyGoal.NORMAL, prefs.goal)
    }

    // ---- quiet hours: only wider ----

    @Test
    fun `the quiet hours are the night by default, and a longer night writes both hours`() {
        openSection()
        dropdown("Heures calmes", "Nuit").assertExists()
        compose.onNodeWithTag(FluxQuietStartTag).assertDoesNotExist()
        pick("Heures calmes", "Nuit", "Nuit longue")
        assertEquals(21, prefs.quietStartHour)
        assertEquals(9, prefs.quietEndHour)
        dropdown("Heures calmes", "Nuit longue").assertExists()
        pick("Heures calmes", "Nuit longue", "Nuit")
        assertEquals(22, prefs.quietStartHour)
        assertEquals(8, prefs.quietEndHour)
    }

    @Test
    fun `custom quiet hours offer only a start from 18 to 22 and an end from 8 to 12`() {
        openSection()
        pick("Heures calmes", "Nuit", "Personnalisées")
        dropdown("Heures calmes", "Personnalisées").assertExists()
        compose.onNodeWithTag(FluxQuietStartTag).assertExists()
        dropdown("Début des heures calmes", "22${NB}h").performScrollTo().performClick()
        compose.settle()
        for (hour in 18..22) compose.onAllNodesWithText("$hour${NB}h").onLast().assertExists()
        for (hour in listOf(17, 23, 0)) compose.onAllNodesWithText("$hour${NB}h").assertCountEquals(0)
        compose.onAllNodesWithText("20${NB}h").onLast().performClick()
        compose.settle()
        assertEquals(20, prefs.quietStartHour)
        assertEquals(8, prefs.quietEndHour)

        dropdown("Fin des heures calmes", "8${NB}h").performScrollTo().performClick()
        compose.settle()
        for (hour in 8..12) compose.onAllNodesWithText("$hour${NB}h").onLast().assertExists()
        for (hour in listOf(7, 13)) compose.onAllNodesWithText("$hour${NB}h").assertCountEquals(0)
        compose.onAllNodesWithText("11${NB}h").onLast().performClick()
        compose.settle()
        assertEquals(11, prefs.quietEndHour)
        dropdown("Début des heures calmes", "20${NB}h").assertExists()
        dropdown("Fin des heures calmes", "11${NB}h").assertExists()
    }

    @Test
    fun `a stored hour that would narrow the night is shown as the planner reads it`() {
        fake.preferences = EngagementPrefs(quietStartHour = 23, quietEndHour = 5)
        openSection()
        dropdown("Heures calmes", "Nuit").assertExists()
        assertEquals(22, effectiveQuietStart(23))
        assertEquals(22, effectiveQuietStart(0))
        assertEquals(8, effectiveQuietEnd(5))
        assertEquals(8, effectiveQuietEnd(23))
        assertEquals(19, effectiveQuietStart(19))
        assertEquals(10, effectiveQuietEnd(10))
        assertEquals(10, effectiveQuietStart(10))
        assertEquals(20, effectiveQuietEnd(20))
    }

    @Test
    fun `an early start and a late end that the planner ignores are shown as the night`() {
        fake.preferences = EngagementPrefs(quietStartHour = 3, quietEndHour = 6)
        openSection()
        dropdown("Heures calmes", "Nuit").assertExists()
        compose.onNodeWithTag(FluxQuietStartTag).assertDoesNotExist()
        // Choosing the night again writes the real night, so what is stored is what is shown.
        pick("Heures calmes", "Nuit", "Nuit longue")
        pick("Heures calmes", "Nuit longue", "Nuit")
        assertEquals(22, prefs.quietStartHour)
        assertEquals(8, prefs.quietEndHour)
    }

    @Test
    fun `a stored custom hour outside the offered ones is still listed`() {
        fake.preferences = EngagementPrefs(quietStartHour = 15, quietEndHour = 9)
        openSection()
        dropdown("Heures calmes", "Personnalisées").assertExists()
        dropdown("Début des heures calmes", "15${NB}h").assertExists()
        dropdown("Fin des heures calmes", "9${NB}h").assertExists()
    }

    // ---- the master switch of the page ----

    @Test
    fun `the reminders drop-down is closed, with its reason, while the master switch is off`() {
        graph.settings.state.value = AppSettings(remindersEnabled = false)
        openPage()
        compose.onNode(hasContentDescription("Rappels: ", substring = true)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag(FluxNudgesBlockedTag).performScrollTo().assertExists()
        compose.tap(RemindersSwitchTag)
        compose.onNode(hasContentDescription("Rappels: ", substring = true)).assertIsEnabled()
        compose.onNodeWithTag(FluxNudgesBlockedTag).assertDoesNotExist()
    }

    @Test
    fun `the page never writes the master switch or the hour from the Flux section`() {
        openPage()
        val before = graph.settings.state.value
        pick("Rappels", "Un par jour et série en danger", "Aucun")
        compose.tap(FluxEnabledTag)
        assertEquals(before, graph.settings.state.value)
    }

    // ---- the sentences of the page follow Flux ----

    @Test
    fun `with Flux on the master switch says what Flux does, and the old sentence is gone`() {
        openPage()
        compose.onNodeWithText("Les rappels de Flux remplacent le rappel de révision d'avant.", substring = true).assertExists()
        compose.onNodeWithText("Une notification discrète par jour au plus, seulement quand des fiches sont à revoir.").assertDoesNotExist()
        compose.onAllNodesWithText("lorsqu'il y a quelque chose à raviver", substring = true).assertCountEquals(2)
    }

    @Test
    fun `with Flux on and its reminders at none the page says no notification is sent`() {
        fake.preferences = EngagementPrefs(nudges = NudgeMode.NONE)
        openPage()
        compose.onNodeWithText("aucune notification n'est envoyée", substring = true).assertExists()
    }

    @Test
    fun `with Flux off the old sentences come back`() {
        fake.preferences = EngagementPrefs(enabled = false)
        openPage()
        compose.onNodeWithText("Une notification discrète par jour au plus, seulement quand des fiches sont à revoir.").assertExists()
        compose.onNodeWithTag(FluxGoalTag).assertDoesNotExist()
        compose.onNodeWithTag(FluxEnabledTag).performScrollTo().assertExists()
    }

    // ---- the permission ----

    @Test
    fun `choosing a mode that notifies asks for the permission when it is missing`() {
        notificationsAllowed(false)
        fake.preferences = EngagementPrefs(nudges = NudgeMode.NONE)
        openPage()
        pick("Rappels", "Aucun", "Un par jour")
        assertEquals(listOf<Any?>("android.permission.POST_NOTIFICATIONS"), registry.inputs)
        assertEquals(NudgeMode.DAILY, prefs.nudges)
    }

    @Test
    fun `nothing is asked when notifications are allowed, nor when none is chosen`() {
        notificationsAllowed(true)
        fake.preferences = EngagementPrefs(nudges = NudgeMode.NONE)
        openPage()
        pick("Rappels", "Aucun", "Un par jour")
        assertTrue(registry.inputs.isEmpty())

        notificationsAllowed(false)
        pick("Rappels", "Un par jour", "Aucun")
        assertTrue(registry.inputs.isEmpty())
        assertEquals(NudgeMode.NONE, prefs.nudges)
    }

    // ---- the pause ----

    @Test
    fun `the pause writes now plus seven days, then shows the last day and a button to end it`() {
        openSection()
        compose.onNodeWithTag(FluxPauseRunningTag).assertDoesNotExist()
        compose.tap(FluxPauseTag)
        assertEquals(now + week, prefs.pausedUntil)
        compose.onNodeWithTag(FluxPauseRunningTag).assertExists()
        compose.onNodeWithText("jusqu'au mardi 15 décembre inclus", substring = true).assertExists()
        compose.onNodeWithText("aucun rappel n'est envoyé", substring = true).assertExists()
        compose.onNodeWithTag(FluxPauseTag).assertDoesNotExist()
        compose.onNodeWithTag(FluxPauseEndTag).assertExists()

        compose.tap(FluxPauseEndTag)
        assertEquals(0L, prefs.pausedUntil)
        compose.onNodeWithTag(FluxPauseRunningTag).assertDoesNotExist()
        compose.onNodeWithTag(FluxPauseTag).assertExists()
    }

    @Test
    fun `ending the pause with a service that stops it now shows no pause`() {
        service =
            object : FeedService by fake {
                override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) {
                    fake.updatePrefs { before ->
                        val after = transform(before)
                        // What the real service does: a pause cancelled while it runs stops now and keeps its start.
                        if (after.pausedUntil <= now && before.pausedUntil > now) after.copy(pausedUntil = now) else after
                    }
                }
            }
        fake.preferences = EngagementPrefs(pausedUntil = now + week, pausedFrom = now - 1000)
        openSection()
        compose.onNodeWithTag(FluxPauseRunningTag).assertExists()
        compose.tap(FluxPauseEndTag)
        assertEquals(now, prefs.pausedUntil)
        compose.onNodeWithTag(FluxPauseRunningTag).assertDoesNotExist()
        compose.onNodeWithTag(FluxPauseEndTag).assertDoesNotExist()
        compose.onNodeWithTag(FluxPauseTag).assertExists()
    }

    @Test
    fun `a pause that has ended is not shown as running`() {
        fake.preferences = EngagementPrefs(pausedUntil = now - 1, pausedFrom = now - week)
        openSection()
        compose.onNodeWithTag(FluxPauseRunningTag).assertDoesNotExist()
        compose.onNodeWithTag(FluxPauseTag).assertExists()
    }

    // ---- the reset ----

    @Test
    fun `the reset asks first, says what is reset and what is kept, and writes nothing when cancelled`() {
        openSection()
        compose.tap(FluxResetTag)
        compose.onNodeWithText("Vos lectures, cartes et réponses restent intactes.", substring = true).assertExists()
        compose.onNodeWithText("La série de jours, les points affichés et les niveaux", substring = true).assertExists()
        assertEquals(0L, prefs.resetAt)
        compose.onNodeWithTag(FluxResetCancelTag).performClick()
        compose.settle()
        assertEquals(0L, prefs.resetAt)
        compose.onNodeWithTag(FluxResetConfirmTag).assertDoesNotExist()
        compose.onNodeWithTag(FluxResetDoneTag).assertDoesNotExist()
    }

    @Test
    fun `confirming the reset writes the moment and shows the day`() {
        openSection()
        compose.tap(FluxResetTag)
        compose.onNodeWithTag(FluxResetConfirmTag).performClick()
        compose.settle()
        assertEquals(now, prefs.resetAt)
        compose.onNodeWithText("Dernière réinitialisation", substring = true).performScrollTo().assertExists()
        compose.onNodeWithText("8 décembre 2026", substring = true).assertExists()
    }

    @Test
    fun `a second reset asks again and the reset never happens without the confirmation`() {
        openSection()
        compose.tap(FluxResetTag)
        compose.onNodeWithTag(FluxResetConfirmTag).performClick()
        compose.settle()
        assertEquals(now, prefs.resetAt)
        fake.preferences = fake.preferences.copy(resetAt = 5L)
        compose.tap(FluxResetTag)
        compose.onNodeWithTag(FluxResetConfirmTag).assertExists()
        assertEquals(5L, prefs.resetAt)
    }

    // ---- when the service fails ----

    @Test
    fun `when the preferences cannot be read there is one calm line and no control`() {
        service =
            object : FeedService by fake {
                override suspend fun prefs(): EngagementPrefs = throw IllegalStateException("the database does not open")
            }
        openPage()
        compose.onNodeWithTag(FluxUnreadableTag).performScrollTo().assertExists()
        compose.onNodeWithText("Les réglages de Flux n'ont pas pu être lus.").assertExists()
        for (tag in listOf(FluxSectionTag, FluxEnabledTag, FluxGoalTag, FluxNudgesTag, FluxQuietTag, FluxPauseTag, FluxResetTag, FluxSoberTag)) {
            compose.onNodeWithTag(tag).assertDoesNotExist()
        }
        // Flux is unavailable: the page keeps the reminder of before, and says so.
        compose.onNodeWithText("Une notification discrète par jour au plus, seulement quand des fiches sont à revoir.").assertExists()
    }

    @Test
    fun `a write that fails says so and shows what is stored`() {
        service =
            object : FeedService by fake {
                override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) = throw IllegalStateException("disk full")
            }
        openSection()
        pick("Objectif du jour", "Normal", "Soutenu")
        compose.onNodeWithTag(FluxNotSavedTag).assertExists()
        dropdown("Objectif du jour", "Normal").assertExists()
    }

    // ---- leaving the page ----

    @Test
    fun `changes made just before the page goes away are still written, in order, each on the stored value`() {
        val gate = CompletableDeferred<Unit>()
        val slow =
            object : FeedService by fake {
                override suspend fun updatePrefs(transform: (EngagementPrefs) -> EngagementPrefs) {
                    gate.await()
                    fake.updatePrefs(transform)
                }
            }
        val store = ViewModelStore()
        val viewModel =
            ViewModelProvider(store, viewModelFactory { initializer { FeedRemindersViewModel(slow) } })[FeedRemindersViewModel::class.java]
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(viewModel.state.value is FeedRemindersState.Ready)

        viewModel.update { it.copy(goal = DailyGoal.SOFT) }
        viewModel.update { it.copy(sober = true) }
        store.clear()
        gate.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(DailyGoal.SOFT, prefs.goal)
        assertTrue(prefs.sober)
    }

    // ---- the words ----

    @Test
    fun `no string of the section has an exclamation mark`() {
        val resources = compose.activity.resources
        val names = R.string::class.java.fields.filter { "_flux" in it.name || it.name.endsWith("_flux") }
        assertTrue(names.size > 40)
        for (field in names) {
            val text = resources.getString(field.getInt(null))
            assertFalse("${field.name} has an exclamation mark", '!' in text)
            assertFalse("${field.name} says bravo", text.contains("bravo", ignoreCase = true))
        }
    }

    @Test
    fun `the lines that promise a reminder name only what the reminders do`() {
        openSection()
        compose.onNodeWithText("Pas ce soir", substring = true).performScrollTo().assertExists()
        compose.onNodeWithText("Plus de rappels", substring = true).assertExists()
        compose.onNodeWithText("Le journal de Flux n'est pas encore dans la sauvegarde de Lectio.").performScrollTo().assertExists()
        compose.onNodeWithText("Non restreinte", substring = true).assertExists()
        // What the notes say about the notifications is what the planner does, and no more.
        compose.onNodeWithText("Aucun rappel n'est envoyé pendant ces heures.", substring = true).performScrollTo().assertExists()
        compose.onNodeWithText("Si l'heure du rappel du jour y tombe, il arrive à leur fin.", substring = true).assertExists()
        compose.onNodeWithText("Les rappels ne parlent plus de série, de points ni de niveau", substring = true).performScrollTo().assertExists()
        compose.onNodeWithText("deux heures au moins après le rappel du jour", substring = true).performScrollTo().assertExists()
        compose.onNodeWithText("Si trois rappels", substring = true).assertDoesNotExist()
    }

    // ---- the line of the main page of the settings ----

    private fun openMain(provided: FeedService? = service) {
        compose.show(graph, registry) {
            CompositionLocalProvider(LocalFeedSettings provides provided) { SettingsHost(start = SettingsPage.MAIN) }
        }
        compose.settle()
    }

    @Test
    fun `the main page says which reminders come, with Flux and without`() {
        openMain(provided = null)
        compose.onNodeWithText("Chaque jour à 18${NB}h, si des fiches sont à revoir").performScrollTo().assertExists()
    }

    @Test
    fun `with Flux on the main page says how many reminders a day, without an hour the quiet hours could move`() {
        openMain()
        compose.onNodeWithText("Deux par jour au plus, s'il y a quelque chose à raviver").performScrollTo().assertExists()
        compose.onNodeWithText("si des fiches sont à revoir", substring = true).assertDoesNotExist()
    }

    @Test
    fun `with Flux on and one reminder a day the main page says one`() {
        fake.preferences = EngagementPrefs(nudges = NudgeMode.DAILY)
        openMain()
        compose.onNodeWithText("Un par jour au plus, s'il y a quelque chose à raviver").performScrollTo().assertExists()
    }

    @Test
    fun `the note about the evening reminder states the window and the gap of the planner`() {
        val note = ApplicationProvider.getApplicationContext<Context>().getString(R.string.settings_flux_nudges_note)
        val start = io.github.benidrissa.lectio.feed.NudgeThresholds.STREAK_WINDOW_START_MINUTE
        val end = io.github.benidrissa.lectio.feed.NudgeThresholds.STREAK_WINDOW_END_MINUTE
        assertEquals(0, start % 60)
        assertTrue(note, note.contains("entre ${start / 60}${NB}h et ${end / 60}${NB}h${NB}${end % 60}"))
        assertEquals(120, io.github.benidrissa.lectio.feed.NudgeThresholds.MIN_GAP_MINUTES)
        assertTrue(note, note.contains("deux heures au moins"))
    }

    @Test
    fun `a pause that is running says when the reminders come back if it is ended`() {
        fake.preferences = EngagementPrefs(pausedUntil = now + week, pausedFrom = now)
        openSection()
        compose.onNodeWithText("les rappels reprennent demain", substring = true).performScrollTo().assertExists()
    }

    @Test
    fun `with Flux on and no reminder chosen the main page says so`() {
        fake.preferences = EngagementPrefs(nudges = NudgeMode.NONE)
        openMain()
        compose.onNodeWithText("Aucun rappel").performScrollTo().assertExists()
        compose.onNodeWithText("s'il y a quelque chose à raviver", substring = true).assertDoesNotExist()
    }

    @Test
    fun `with Flux switched off the main page keeps the line of the review reminder`() {
        fake.preferences = EngagementPrefs(enabled = false)
        openMain()
        compose.onNodeWithText("Chaque jour à 18${NB}h, si des fiches sont à revoir").performScrollTo().assertExists()
    }
}
