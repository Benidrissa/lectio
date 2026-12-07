package io.github.benidrissa.lectio.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.benidrissa.lectio.data.db.LectioDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LectioDataTest : DataTestBase() {
    @get:Rule val migrations = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), LectioDatabase::class.java)

    @Test
    fun createGivesOneStoragePerAppUntilItIsClosed() = runBlocking {
        val first = LectioData.create(context)
        assertSame(first, LectioData.create(context.applicationContext))
        first.close()

        val second = LectioData.create(context)
        assertNotSame(first, second)
        second.close()
    }

    @Test
    fun theRealStorageSurvivesARestart() = runBlocking {
        val first = LectioData.create(context)
        val info = first.documents.add(newDocument("Durable"))
        first.settings.update { it.copy(onboardingDone = true) }
        first.close()

        val second = LectioData.create(context)
        try {
            assertEquals("Durable", second.documents.get(info.id)!!.title)
            assertEquals(sampleContent(10), second.documents.content(info.id))
            assertTrue(second.settings.current().onboardingDone)
        } finally {
            second.close()
        }
    }

    @Test
    fun foreignKeysAreOnAndTheSchemaIsVersionOne() {
        val database = data.database.openHelper.writableDatabase
        database.query("PRAGMA foreign_keys").use {
            it.moveToFirst()
            assertEquals(1, it.getInt(0))
        }
        assertEquals(1, database.version)
    }

    @Test
    fun theSchemaIsExportedAndAVersionOneDatabaseOpensWithTheMigrationsOfTheCode() {
        val schema = File("schemas/io.github.benidrissa.lectio.data.db.LectioDatabase/1.json")
        assertTrue("schema file at ${schema.absolutePath}", schema.isFile)

        // Build the database from the exported schema, as a phone that has the first release would have it, and open it with the code.
        migrations.createDatabase("migration-test", 1).close()
        val reopened =
            Room.databaseBuilder(context, LectioDatabase::class.java, "migration-test")
                .addMigrations(*LectioDatabase.MIGRATIONS)
                .build()
        try {
            val table = reopened.openHelper.writableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'review_cards'")
            table.use { assertTrue(it.moveToFirst()) }
            assertNotNull(reopened.documents())
        } finally {
            reopened.close()
        }
    }
}
