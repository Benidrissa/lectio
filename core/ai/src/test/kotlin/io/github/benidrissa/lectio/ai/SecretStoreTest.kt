package io.github.benidrissa.lectio.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.security.GeneralSecurityException
import java.util.UUID

/** The Keystore is not there under Robolectric, so these tests hold the contract of the cipher seam and of what is built on it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SecretStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val key = "sk-ant-api03-Zk3-secret-value-0123456789"

    private fun preferences() = context.getSharedPreferences("secret_" + UUID.randomUUID(), Context.MODE_PRIVATE)

    @Test
    fun `encrypting then decrypting gives back the secret`() {
        val cipher = SoftwareCipher()
        for (text in listOf(key, "a", "é à ü — « clé »", "x".repeat(5_000))) {
            val plain = text.toByteArray(Charsets.UTF_8)
            assertArrayEquals(plain, cipher.decrypt(cipher.encrypt(plain)))
        }
    }

    @Test
    fun `the same secret never encrypts the same way twice, and the ciphertext does not show it`() {
        val cipher = SoftwareCipher()
        val plain = key.toByteArray()
        val first = cipher.encrypt(plain)
        val second = cipher.encrypt(plain)
        assertFalse(first.contentEquals(second))
        assertFalse(String(first, Charsets.ISO_8859_1).contains(key))
    }

    @Test
    fun `an altered ciphertext is refused`() {
        val cipher = SoftwareCipher()
        val sealed = cipher.encrypt(key.toByteArray())
        for (index in listOf(1, 5, sealed.size / 2, sealed.size - 1)) {
            val altered = sealed.copyOf().also { it[index] = (it[index].toInt() xor 0x01).toByte() }
            try {
                cipher.decrypt(altered)
                fail("byte $index was altered and the secret still opened")
            } catch (_: GeneralSecurityException) {
                // Expected.
            }
        }
    }

    @Test
    fun `another key cannot open it, nor can garbage or nothing`() {
        val sealed = SoftwareCipher().encrypt(key.toByteArray())
        val other = SoftwareCipher()
        for (candidate in listOf(sealed, ByteArray(0), byteArrayOf(0), byteArrayOf(12, 1, 2, 3), ByteArray(64) { 7 })) {
            try {
                other.decrypt(candidate)
                fail("opened with the wrong key or from garbage")
            } catch (_: GeneralSecurityException) {
                // Expected.
            }
        }
    }

    @Test
    fun `a stored key round trips and the preferences file never holds it in clear`() {
        val preferences = preferences()
        val store = CloudKeyStore(preferences, SoftwareCipher())
        assertFalse(store.hasKey())
        assertNull(store.load())

        assertTrue(store.save(key))
        assertTrue(store.hasKey())
        assertEquals(key, store.load())

        val raw = preferences.all.values.joinToString { it.toString() }
        assertTrue(raw.isNotEmpty())
        assertFalse(raw.contains(key))
        assertFalse(raw.contains("sk-ant"))
    }

    @Test
    fun `a second instance on the same file and key reads it back`() {
        val preferences = preferences()
        val cipher = SoftwareCipher()
        assertTrue(CloudKeyStore(preferences, cipher).save(key))
        assertEquals(key, CloudKeyStore(preferences, cipher).load())
    }

    @Test
    fun `a key that can no longer be decrypted counts as no key and is erased`() {
        val preferences = preferences()
        assertTrue(CloudKeyStore(preferences, SoftwareCipher()).save(key))

        // As after a restore on another phone: the ciphertext is there, the Keystore key is not.
        val lost = CloudKeyStore(preferences, SoftwareCipher())
        assertTrue(lost.hasKey())
        assertNull(lost.load())
        assertFalse(lost.hasKey())
    }

    @Test
    fun `corrupt stored data counts as no key`() {
        val preferences = preferences()
        preferences.edit().putString("cloud_key", "%%% not base64 %%%").commit()
        val store = CloudKeyStore(preferences, SoftwareCipher())
        assertNull(store.load())
        assertFalse(store.hasKey())
    }

    @Test
    fun `erasing removes the ciphertext and destroys the encryption key`() {
        val preferences = preferences()
        val cipher = SoftwareCipher()
        val store = CloudKeyStore(preferences, cipher)
        store.save(key)
        store.erase()
        assertFalse(store.hasKey())
        assertTrue(preferences.all.isEmpty())
        assertEquals(1, cipher.destroyed)
    }

    @Test
    fun `a failing key storage stores nothing and says so`() {
        val broken =
            object : SecretCipher {
                override fun encrypt(plain: ByteArray): ByteArray = throw GeneralSecurityException("no keystore")

                override fun decrypt(sealed: ByteArray): ByteArray = throw GeneralSecurityException("no keystore")

                override fun destroyKey() = throw GeneralSecurityException("no keystore")
            }
        val preferences = preferences()
        val store = CloudKeyStore(preferences, broken)
        assertFalse(store.save(key))
        assertFalse(store.hasKey())
        store.erase()
        assertNotEquals(key, preferences.all.values.firstOrNull())
    }

    @Test
    fun `the Keystore cipher fails soft where there is no Keystore`() {
        // Whatever this environment has, saving through the real cipher must return a verdict and never throw.
        val store = CloudKeyStore(preferences(), KeystoreCipher("lectio_test_alias"))
        val saved = store.save(key)
        if (saved) assertEquals(key, store.load()) else assertFalse(store.hasKey())
        store.erase()
    }
}
