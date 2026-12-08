package io.github.benidrissa.lectio.engagement

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.FactId
import io.github.benidrissa.lectio.model.FeedEvent
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.AnswerMode
import io.github.benidrissa.lectio.model.EvidenceClass
import io.github.benidrissa.lectio.model.Freshness
import io.github.benidrissa.lectio.model.ItemKind
import io.github.benidrissa.lectio.model.Verdict
import io.github.benidrissa.lectio.testing.FeedSamples
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LectioEngagementFileTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val sample =
        FeedEvent(
            at = FeedSamples.NOW, day = 20_000, documentId = FeedSamples.DOCUMENT_ID, factId = FactId("fact-0"), itemKey = "item-0",
            kind = ItemKind.CARD, variant = 0, freshness = Freshness.DUE, verdict = Verdict.RIGHT, evidence = EvidenceClass.RULES,
            engine = AiEngineKind.entries.first(), confidence = null, mode = AnswerMode.TYPED, words = 4, hintUsed = false,
            contested = false, points = 3, anchorPoints = 0, gapDays = null, runId = 1, durationMs = 900,
        )

    @Test
    fun theFileIsNamedAndKeepsItsRowsAcrossClose() = runTest {
        val first = LectioEngagement.create(context)
        try {
            val id = first.store.append(sample)
            first.store.kvPut("prefs", "x")
            assertTrue(context.getDatabasePath("lectio_engagement.db").exists())
            first.close()

            val second = LectioEngagement.create(context)
            try {
                assertNotSame(first, second)
                assertEquals(listOf(sample.copy(id = id)), second.store.all())
                assertEquals("x", second.store.kvGet("prefs"))
            } finally {
                second.close()
            }
        } finally {
            first.close()
        }
    }

    @Test
    fun oneInstancePerProcessUntilClosed() {
        val a = LectioEngagement.create(context)
        try {
            assertSame(a, LectioEngagement.create(context))
        } finally {
            a.close()
        }
    }

    @Test
    fun theLibraryFileIsNeverCreated() = runTest {
        val e = LectioEngagement.create(context)
        try {
            e.store.append(sample)
            assertFalse(context.getDatabasePath("lectio.db").exists())
        } finally {
            e.close()
        }
    }

    @Test
    fun aCorruptFileIsNotDeletedAndOpeningFails() {
        val file = context.getDatabasePath(LectioEngagement.FILE_NAME)
        file.parentFile?.mkdirs()
        val garbage = ByteArray(4096) { (it * 31 + 7).toByte() }
        file.writeBytes(garbage)
        val e = LectioEngagement.create(context)
        try {
            var failure: Throwable? = null
            try {
                runBlocking { e.store.all() }
            } catch (t: Throwable) {
                failure = t
            }
            assertNotNull("Opening a file of garbage must fail", failure)
            assertTrue(file.exists())
            assertArrayEquals(garbage, file.readBytes())
        } finally {
            runCatching { e.close() }
            file.delete()
        }
    }
}
