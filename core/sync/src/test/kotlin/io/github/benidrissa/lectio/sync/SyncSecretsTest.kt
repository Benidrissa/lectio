package io.github.benidrissa.lectio.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.SyncAccount
import io.github.benidrissa.lectio.model.SyncReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What the synchronisation keeps on the device: sealed where it must be, and never lost to a key storage that is only busy. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SyncSecretsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val preferences = context.getSharedPreferences("secrets_test_" + System.nanoTime(), Context.MODE_PRIVATE)
    private val box = SoftwareBox()
    private val secrets = SyncSecrets(preferences, box)
    private val client = GoogleClient("123-abc.apps.googleusercontent.com", "le-code-secret")

    private fun stored(): String = preferences.all.values.joinToString(" ")

    @Test
    fun nothingSecretIsEverWrittenInClear() {
        assertNull(secrets.load())
        assertTrue(secrets.saveAuthorisation(client, "durable-1"))
        secrets.account = SyncAccount("lectrice@example.org", "Une lectrice")
        secrets.report = SyncReport(at = 42, documents = 3, sent = 1)

        val saved = secrets.load()!!
        assertEquals(client, saved.client)
        assertEquals("durable-1", saved.refreshToken)
        assertEquals(SyncAccount("lectrice@example.org", "Une lectrice"), secrets.account)
        assertEquals(SyncReport(at = 42, documents = 3, sent = 1), secrets.report)
        assertFalse(stored(), stored().contains("durable-1"))
        assertFalse(stored(), stored().contains("le-code-secret"))
        assertFalse(stored(), stored().contains("123-abc"))
    }

    @Test
    fun forgettingTheAuthorisationKeepsTheClientAndNeedsNoKey() {
        secrets.saveAuthorisation(client, "durable-1")
        secrets.account = SyncAccount("lectrice@example.org")
        secrets.report = SyncReport(at = 42)
        // Even with a key storage that answers nothing: forgetting opens nothing.
        box.busy = true
        secrets.forgetAuthorisation()
        box.busy = false

        val saved = secrets.load()!!
        assertEquals(client, saved.client)
        assertNull(saved.refreshToken)
        assertNull(secrets.account)
        assertNull(secrets.report)
    }

    @Test
    fun aBusyKeyStorageIsSaidSoAndNotTakenForNothingSaved() {
        secrets.saveAuthorisation(client, "durable-1")
        box.busy = true
        try {
            secrets.load()
            fail("a key storage that cannot be used must not read as 'nothing is saved'")
        } catch (_: SecretStorageException) {
            // expected
        }
        // Nothing can be sealed meanwhile either, and that is said too.
        assertFalse(secrets.saveClient(GoogleClient("autre", "autre")))
        box.busy = false
        assertEquals("durable-1", secrets.load()!!.refreshToken)
        assertEquals(client, secrets.load()!!.client)
    }

    @Test
    fun whatWasSealedWithAKeyThatIsGoneOrIsNotOursReadsAsNothing() {
        secrets.saveAuthorisation(client, "durable-1")
        // Another phone's key (the data was restored here), then text that no box ever sealed.
        assertNull(SyncSecrets(preferences, SoftwareBox()).load())
        preferences.edit().putString("sealed_authorisation", "pas du base64 !").putString("sealed_client", "AAAA").commit()
        assertNull(secrets.load())
    }

    @Test
    fun aKeyThatCanNoLongerSealIsThrownAwayOnceWhenAnAuthorisationIsSaved() {
        secrets.saveClient(GoogleClient("ancien", "ancien"))
        box.broken = true
        assertTrue(secrets.saveAuthorisation(client, "durable-1"))
        assertEquals(1, box.resets)
        assertEquals(client, secrets.load()!!.client)
        assertEquals("durable-1", secrets.load()!!.refreshToken)
    }

    @Test
    fun theTwoChoicesStartOnAndAreKept() {
        assertTrue(secrets.auto)
        assertTrue(secrets.wifiOnly)
        secrets.auto = false
        secrets.wifiOnly = false
        val again = SyncSecrets(preferences, box)
        assertFalse(again.auto)
        assertFalse(again.wifiOnly)
    }
}
