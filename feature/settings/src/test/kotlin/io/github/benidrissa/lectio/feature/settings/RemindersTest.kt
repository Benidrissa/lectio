package io.github.benidrissa.lectio.feature.settings

import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class RemindersTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val graph = FakeGraph()
    private val settings get() = graph.settings.state.value
    private var answerToPermission = false
    private val registry =
        ScriptedRegistry { contract, _ ->
            if (contract is ActivityResultContracts.RequestPermission) {
                // What the system does when the person says yes: notifications become allowed.
                if (answerToPermission) notificationsAllowed(true)
                answerToPermission
            } else {
                null
            }
        }

    private fun open() {
        compose.show(graph, registry) { SettingsHost(start = SettingsPage.REMINDERS) }
    }

    private fun notificationsAllowed(allowed: Boolean) {
        val manager = ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(manager).setNotificationsEnabled(allowed)
    }

    @Test
    fun `reminders are explained, with no server and one discreet notification a day at most`() {
        open()
        compose.onNodeWithText("Recevoir un rappel de révision").assertExists()
        compose.onNodeWithText("Une notification discrète par jour au plus, seulement quand des fiches sont à revoir.").assertExists()
        compose.onNodeWithText("Aucun serveur n'est utilisé", substring = true).assertExists()
        compose.onNodeWithText("sont indicatifs", substring = true).assertExists()
    }

    @Test
    fun `the switch persists, and the hour is only open while reminders are on`() {
        open()
        assertTrue(settings.remindersEnabled)
        compose.onNodeWithTag(ReminderHourTag).assertExists()
        compose.tap(RemindersSwitchTag)
        assertFalse(settings.remindersEnabled)
        compose.onNode(hasContentDescription("Heure du rappel", substring = true)).assertIsNotEnabled()
        compose.tap(RemindersSwitchTag)
        assertTrue(settings.remindersEnabled)
        compose.onNode(hasContentDescription("Heure du rappel", substring = true)).assertIsEnabled()
    }

    @Test
    fun `the hour is chosen from a drop-down that names the part of the day`() {
        open()
        compose.onNode(hasContentDescription("Heure du rappel: 18${NB}h")).assertExists()
        compose.onNode(hasContentDescription("Heure du rappel", substring = true)).performClick()
        compose.settle()
        compose.onNodeWithText("7${NB}h").performScrollTo().performClick()
        compose.settle()
        assertEquals(7, settings.reminderHour)
        compose.onNode(hasContentDescription("Heure du rappel: 7${NB}h")).assertExists()
    }

    @Test
    fun `switching on asks for the permission to notify, and a refusal is explained`() {
        graph.settings.state.value = AppSettings(remindersEnabled = false)
        notificationsAllowed(false)
        answerToPermission = false
        open()
        compose.onNodeWithTag(NotificationsWarningTag).assertDoesNotExist()

        compose.tap(RemindersSwitchTag)
        assertEquals(listOf<Any?>("android.permission.POST_NOTIFICATIONS"), registry.inputs)
        assertTrue(settings.remindersEnabled)
        compose.onNodeWithTag(NotificationsWarningTag).assertExists()
        compose.onNodeWithText("Les rappels ne s'afficheront pas", substring = true).assertExists()
        compose.onNodeWithText("réglages de notifications du téléphone", substring = true).assertExists()
        compose.onNodeWithTag(NotificationSettingsTag).assertExists()
    }

    @Test
    fun `when the permission is given there is no warning`() {
        graph.settings.state.value = AppSettings(remindersEnabled = false)
        notificationsAllowed(false)
        answerToPermission = true
        open()
        compose.tap(RemindersSwitchTag)
        assertEquals(1, registry.inputs.size)
        assertTrue(settings.remindersEnabled)
        compose.onNodeWithTag(NotificationsWarningTag).assertDoesNotExist()
    }

    @Test
    fun `nothing is asked when notifications are already allowed`() {
        graph.settings.state.value = AppSettings(remindersEnabled = false)
        notificationsAllowed(true)
        open()
        compose.tap(RemindersSwitchTag)
        assertTrue(registry.inputs.isEmpty())
        assertTrue(settings.remindersEnabled)
        compose.onNodeWithTag(NotificationsWarningTag).assertDoesNotExist()
    }

    @Test
    fun `reminders that are off give no warning even if notifications are blocked`() {
        graph.settings.state.value = AppSettings(remindersEnabled = false)
        notificationsAllowed(false)
        open()
        compose.onNodeWithTag(NotificationsWarningTag).assertDoesNotExist()
    }

    @Test
    fun `the warning leads to the notification settings of the phone`() {
        notificationsAllowed(false)
        open()
        compose.onNodeWithTag(NotificationsWarningTag).assertExists()
        compose.tap(NotificationSettingsTag)
        val started = shadowOf(compose.activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, started.action)
        assertEquals(compose.activity.packageName, started.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertNull(shadowOf(compose.activity).nextStartedActivity)
    }
}
