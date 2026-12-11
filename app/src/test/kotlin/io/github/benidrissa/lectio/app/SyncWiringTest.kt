package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.benidrissa.lectio.app.notifications.NotificationGate
import io.github.benidrissa.lectio.app.sync.SyncJobs
import io.github.benidrissa.lectio.data.LectioData
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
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
}
