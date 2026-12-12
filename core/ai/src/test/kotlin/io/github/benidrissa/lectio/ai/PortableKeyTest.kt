package io.github.benidrissa.lectio.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.PortableSecret
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The key as it follows the person to their other devices: what this device says about it to the synchronisation, and what it
 * does with what the synchronisation brings. The person's wishes (a key given, a key removed) are dated; losing the key is not
 * a wish.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PortableKeyTest {
    private val harnesses = mutableListOf<Harness>()
    private val key = "sk-ant-api03-AbCdEf-0123456789"

    // Invented values, made of plain words on purpose: nothing here is, or looks like, a real key.
    private val older = "une-cle-plus-ancienne"
    private val newer = "une-cle-plus-recente"

    @After
    fun tearDown() {
        harnesses.forEach { it.close() }
    }

    private fun harness(): Harness = Harness().also { harnesses += it }

    @Test
    fun `a key the person types is dated, and so is its removal`() = runBlocking {
        val h = harness()
        val ai = h.build()
        assertNull(ai.cloudKey().value)
        assertEquals(0L, ai.cloudKey().at)

        h.now = 5_000
        ai.setCloudKey("  $key  ")
        val given = ai.cloudKey()
        assertEquals(key, given.value)
        assertEquals(5_000L, given.at)

        h.now = 9_000
        ai.setCloudKey(null)
        val removed = ai.cloudKey()
        // No key, and the date of the wish: that is what tells a removal from a loss.
        assertNull(removed.value)
        assertEquals(9_000L, removed.at)
        assertFalse(ai.status.value.cloudKeySet)
    }

    @Test
    fun `the date survives a restart`() = runBlocking {
        val h = harness()
        h.now = 5_000
        h.build().setCloudKey(key)

        val again = h.build().cloudKey()

        assertEquals(key, again.value)
        assertEquals(5_000L, again.at)
    }

    @Test
    fun `a key given before its date was kept says so`() = runBlocking {
        val h = harness()
        // As a version from before this one stored it: the key, and nothing about when.
        assertTrue(h.keys.save(key))

        val known = h.build().cloudKey()

        assertEquals(key, known.value)
        assertEquals(0L, known.at)
    }

    @Test
    fun `a key that was lost is not a key the person removed`() = runBlocking {
        val h = harness()
        h.now = 5_000
        h.build().setCloudKey(key)
        // The phone was restored: what is stored was sealed with a key that no longer exists.
        val restored = h.build(CloudKeyStore(h.secretPreferences, SoftwareCipher()))

        val lost = restored.cloudKey()

        assertNull(lost.value)
        assertEquals(0L, lost.at)
        assertFalse(restored.status.value.cloudKeySet)
    }

    @Test
    fun `a key brought by another device is kept with its own date, and never gives the agreement`() = runBlocking {
        val h = harness()
        val ai = h.build()
        h.now = 50_000

        assertTrue(ai.adoptCloudKey(PortableSecret(key, 7_000)))

        assertTrue(ai.status.value.cloudKeySet)
        assertEquals(key, ai.cloudKey().value)
        // The date is the one of the device where the person typed it, not the moment it arrived here.
        assertEquals(7_000L, ai.cloudKey().at)
        // Text only leaves a device where the person said so, on that device.
        assertFalse(ai.status.value.cloudConsent)
        assertNull(ai.ready(io.github.benidrissa.lectio.model.LlmRoute.CLOUD))
    }

    @Test
    fun `a removal brought by another device removes the key here`() = runBlocking {
        val h = harness()
        val ai = h.build()
        h.now = 5_000
        ai.setCloudKey(key)
        ai.setCloudConsent(true)

        assertTrue(ai.adoptCloudKey(PortableSecret(null, 8_000)))

        assertFalse(ai.status.value.cloudKeySet)
        val now = ai.cloudKey()
        assertNull(now.value)
        assertEquals(8_000L, now.at)
        assertFalse(h.keys.hasKey())
    }

    @Test
    fun `what the person said here later is not undone by an older word from elsewhere`() = runBlocking {
        val h = harness()
        val ai = h.build()
        h.now = 9_000
        ai.setCloudKey(key)

        // The folder speaks of 7 000; the person typed this key at 9 000, perhaps while the synchronisation was looking.
        assertFalse(ai.adoptCloudKey(PortableSecret(older, 7_000)))
        assertEquals(key, ai.cloudKey().value)
        assertEquals(9_000L, ai.cloudKey().at)

        // The same for a key they removed here later than the one offered.
        h.now = 12_000
        ai.setCloudKey(null)
        assertFalse(ai.adoptCloudKey(PortableSecret(older, 10_000)))
        assertNull(ai.cloudKey().value)

        // A later word from elsewhere is taken.
        assertTrue(ai.adoptCloudKey(PortableSecret(newer, 15_000)))
        assertEquals(newer, ai.cloudKey().value)
    }

    @Test
    fun `what is not a key is not kept, wherever it comes from`() = runBlocking {
        val h = harness()
        val ai = h.build()
        h.now = 5_000
        ai.setCloudKey(key)

        assertFalse(ai.adoptCloudKey(PortableSecret("une clé avec des espaces", 9_000)))
        assertFalse(ai.adoptCloudKey(PortableSecret("", 9_000)))
        assertFalse(ai.adoptCloudKey(PortableSecret("x".repeat(600), 9_000)))
        assertFalse(ai.adoptCloudKey(PortableSecret("clé-accentuée", 9_000)))

        // The key the person typed is still the one in use, with its date.
        assertEquals(key, ai.cloudKey().value)
        assertEquals(5_000L, ai.cloudKey().at)
    }

    @Test
    fun `what is far too long to be a key is not kept when it is typed either`() = runBlocking {
        val h = harness()
        val ai = h.build()

        // Kept here, it would be sealed into the folder, where no other device could believe it.
        ai.setCloudKey("x".repeat(600))

        assertFalse(ai.status.value.cloudKeySet)
        assertNull(ai.cloudKey().value)
        assertTrue(ai.status.value.lastError != null)
    }

    @Test
    fun `a key storage that refuses keeps nothing and says so`() = runBlocking {
        val refusing =
            object : SecretCipher {
                override fun encrypt(plain: ByteArray): ByteArray = throw java.security.GeneralSecurityException("Keystore operation failed")

                override fun decrypt(sealed: ByteArray): ByteArray = throw java.security.GeneralSecurityException("Keystore operation failed")

                override fun destroyKey() = Unit
            }
        val h = Harness(cipherOverride = refusing).also { harnesses += it }
        val ai = h.build()

        assertFalse(ai.adoptCloudKey(PortableSecret(key, 7_000)))

        assertFalse(ai.status.value.cloudKeySet)
        assertEquals(0L, ai.cloudKey().at)
    }

    @Test
    fun `a secret is never printed`() {
        assertFalse(PortableSecret(key, 7_000).toString().contains(key))
    }
}
