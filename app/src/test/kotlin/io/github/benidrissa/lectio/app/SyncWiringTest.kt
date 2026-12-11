package io.github.benidrissa.lectio.app

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.benidrissa.lectio.app.incoming.IncomingIntents
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.app.sync.SyncJobs
import io.github.benidrissa.lectio.app.sync.SyncLinkingService
import io.github.benidrissa.lectio.data.LectioData
import io.github.benidrissa.lectio.model.SyncAccount
import io.github.benidrissa.lectio.model.SyncLinking
import io.github.benidrissa.lectio.model.SyncState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The synchronisation as the app wires it: there, silent until an account is linked, and never opening the library by itself. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SyncWiringTest {
    @get:Rule val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `without an account the synchronisation does nothing and does not open the library`() =
        runBlocking {
            var opened = 0
            val graph =
                AppGraph(context, NotificationGate(context)) {
                    opened++
                    LectioData.createForTest(context, folder.newFolder("lectio"))
                }
            val state = withTimeout(10_000) { graph.sync.state.first { it.loaded } }
            assertNull(state.account)
            // This build was made without Google identifiers: the person is asked for theirs.
            assertEquals(BuildConfig.GOOGLE_CLIENT_ID.isNotEmpty() && BuildConfig.GOOGLE_CLIENT_SECRET.isNotEmpty(), state.builtInClient)
            assertSame(graph.sync, graph.synchronisation)

            graph.synchronisation.appStarted()
            graph.sync.syncNow()
            assertFalse(graph.synchronisation.wantsBackgroundPass())
            assertFalse(graph.synchronisation.syncOnce())
            assertEquals(0, opened)
        }

    @Test
    fun `the pass that follows leaving the app waits for a network, and leaving again does not pile passes up`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val manager = WorkManager.getInstance(context)
        SyncJobs.plan(context)
        val first = manager.getWorkInfosForUniqueWork(SyncJobs.WORK_NAME).get().single()
        assertEquals(WorkInfo.State.ENQUEUED, first.state)
        assertEquals(NetworkType.CONNECTED, first.constraints.requiredNetworkType)

        // Left again and again while no network came: the pass that waits will carry everything, and stays the only one.
        repeat(5) { SyncJobs.plan(context) }
        assertEquals(listOf(first.id), manager.getWorkInfosForUniqueWork(SyncJobs.WORK_NAME).get().map { it.id })

        // Once it has run, leaving the app plans a new one.
        WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(first.id)
        assertTrue(manager.getWorkInfoById(first.id).get()!!.state.isFinished)
        SyncJobs.plan(context)
        val waiting = manager.getWorkInfosForUniqueWork(SyncJobs.WORK_NAME).get().filter { it.state == WorkInfo.State.ENQUEUED }
        assertEquals(1, waiting.size)
        assertTrue(waiting.single().id != first.id)
    }

    @Test
    fun `the address the browser is sent back to opens this app, and nothing is read from it`() {
        val back = SyncLinkingService.returnUrl(BuildConfig.APPLICATION_ID)
        assertEquals(BuildConfig.APPLICATION_ID + ":/connexion", back)
        // As a browser sends it: a link followed from a page.
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(back)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName)
        val opened = context.packageManager.queryIntentActivities(intent, 0).map { it.activityInfo.name }
        assertEquals(listOf(MainActivity::class.java.name), opened)
        // It is no document to import and names no tab: the app only comes back to the front, on the page it was showing.
        assertNull(IncomingIntents.importRequest(intent))
        assertNull(IncomingIntents.tab(intent))
        // Any page of the browser can send this address, with whatever it likes attached: it is known for what it is, so that
        // nothing it carries is read.
        assertTrue(IncomingIntents.isReturnFromSignIn(intent.putExtra(IncomingIntents.EXTRA_TAB, "settings"), BuildConfig.APPLICATION_ID))
        assertFalse(IncomingIntents.isReturnFromSignIn(Intent(Intent.ACTION_VIEW, Uri.parse("content://un/fichier.pdf")), BuildConfig.APPLICATION_ID))
        assertFalse(IncomingIntents.isReturnFromSignIn(Intent(Intent.ACTION_MAIN), BuildConfig.APPLICATION_ID))
        // Web addresses are none of its business: the app does not offer itself for them.
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://accounts.google.com/")).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName)
        assertEquals(emptyList<String>(), context.packageManager.queryIntentActivities(web, 0).map { it.activityInfo.name })
    }

    @Test
    fun `while a linking waits a service keeps the app awake, and it stops when the linking is over`() =
        runBlocking {
            val app = shadowOf(context as Application)
            val state = MutableStateFlow(SyncState(loaded = true))
            val following = launch(Dispatchers.Default) { SyncLinkingService.follow(context, state) }

            suspend fun next(what: String, take: () -> Intent?): Intent =
                withTimeout(5_000) {
                    var found = take()
                    while (found == null) {
                        delay(20)
                        found = take()
                    }
                    found
                }.also { assertEquals(what, SyncLinkingService::class.java.name, it.component!!.className) }

            // Nothing waits: the service is told to stop, which does nothing when it is not there.
            next("stopped at first") { app.nextStoppedService }
            assertNull(app.nextStartedService)

            state.value = SyncState(loaded = true, linking = SyncLinking("https://accounts.google.com/o/oauth2/v2/auth"))
            next("started") { app.nextStartedService }
            // The browser came back and the app finishes alone: still the same linking, nothing is started or stopped.
            state.value = SyncState(loaded = true, linking = SyncLinking("https://accounts.google.com/o/oauth2/v2/auth", answered = true))
            delay(200)
            assertNull(app.nextStartedService)
            assertNull(app.nextStoppedService)

            state.value = SyncState(loaded = true, account = SyncAccount("lectrice@example.org"))
            next("stopped") { app.nextStoppedService }
            following.cancelAndJoin()
        }

    @Test
    fun `the service says what it waits for, quietly, and cannot be started from outside the app`() {
        val service = Robolectric.buildService(SyncLinkingService::class.java).create().startCommand(0, 1).get()
        val shown = shadowOf(service).lastForegroundNotification
        assertNotNull(shown)
        assertEquals(SyncLinkingService.NOTIFICATION_ID, shadowOf(service).lastForegroundNotificationId)
        assertEquals("Connexion à Google Drive", shown.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Lectio attend votre accord sur la page de Google.", shown.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertFalse(shadowOf(service).isStoppedBySelf)
        val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(SyncLinkingService.CHANNEL_ID)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertFalse(channel.canShowBadge())

        val declared = context.packageManager.getServiceInfo(ComponentName(context, SyncLinkingService::class.java), 0)
        assertFalse(declared.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, declared.foregroundServiceType)
    }
}
