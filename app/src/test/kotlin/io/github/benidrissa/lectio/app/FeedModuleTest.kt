package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.feed.FeedModule
import io.github.benidrissa.lectio.app.feed.FluxSwitch
import io.github.benidrissa.lectio.data.LectioData
import io.github.benidrissa.lectio.engagement.LectioEngagement
import io.github.benidrissa.lectio.testing.FakeFeedService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The Flux layer of the app over the real files of an empty phone, and the marker that makes a failed start fall back to the library. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class FeedModuleTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(FluxSwitch.FILE, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        runCatching { LectioEngagement.create(context).close() }
        runCatching { runBlocking { LectioData.create(context).close() } }
    }

    @Test
    fun `the module is built on an empty phone and opens on Flux`() {
        val module = FeedModule.create(context)
        assertNotNull(module.service)
        assertNotNull(module.supply)
        assertEquals(true, module.startPrefs()?.enabled)
    }

    @Test
    fun `a run can be asked on an empty phone`() {
        val real = FeedModule.create(context).service
        assertNotNull(real)
        val run = runBlocking { real!!.nextRun() }
        assertTrue(run.items.isEmpty())
        assertTrue(run.exhausted)
    }

    @Test
    fun `switching Flux off is remembered by the next start`() {
        runBlocking { FeedModule.create(context).service!!.updatePrefs { it.copy(enabled = false) } }
        assertEquals(false, FeedModule.create(context).startPrefs()?.enabled)
    }

    @Test
    fun `without a service there are no start preferences`() {
        assertNull(FeedModule(null, null, FluxSwitch(context)).startPrefs())
    }

    @Test
    fun `a start on Flux that reached no frame makes the next start open on the library`() {
        val first = FeedModule(service, null, FluxSwitch(context))
        assertEquals(true, first.startPrefs()?.enabled)
        first.onStartingOnFlux()
        // The process ended here: no first frame.
        val second = FeedModule(service, null, FluxSwitch(context))
        assertEquals(false, second.startPrefs()?.enabled)
        // Still on the library at the start after, until the Flux tab has drawn a frame.
        val third = FeedModule(service, null, FluxSwitch(context))
        assertEquals(false, third.startPrefs()?.enabled)
        third.onFirstFrame()
        assertEquals(true, third.startPrefs()?.enabled)
        assertEquals(true, FeedModule(service, null, FluxSwitch(context)).startPrefs()?.enabled)
    }

    @Test
    fun `a first frame clears the marker`() {
        val module = FeedModule(service, null, FluxSwitch(context))
        module.onStartingOnFlux()
        module.onFirstFrame()
        assertEquals(true, FeedModule(service, null, FluxSwitch(context)).startPrefs()?.enabled)
    }

    @Test
    fun `preferences of the wrong type do not throw and leave Flux on`() {
        context.getSharedPreferences(FluxSwitch.FILE, Context.MODE_PRIVATE).edit()
            .putString(FluxSwitch.KEY_ENABLED, "oui")
            .putInt(FluxSwitch.KEY_START, 7)
            .commit()
        val switch = FluxSwitch(context)
        assertTrue(switch.enabled)
        assertFalse(switch.failedStart)
        switch.markStarting()
        switch.markFrameDrawn()
    }

    private val service = FakeFeedService()
}
