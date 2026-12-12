package io.github.benidrissa.lectio.ai

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and decrypts small secrets. The seam between the key storage (the phone's hardware-backed Android Keystore, which a
 * unit test does not have) and the rest. Implementations must be safe to call from any thread.
 */
internal interface SecretCipher {
    /** The ciphertext holds everything needed to decrypt it again (nonce included) except the key. */
    fun encrypt(plain: ByteArray): ByteArray

    /** Throws [GeneralSecurityException] when the key is gone, or the data was altered or was made with another key. */
    fun decrypt(sealed: ByteArray): ByteArray

    /** Forgets the key itself: whatever was encrypted can never be read again. */
    fun destroyKey()
}

/**
 * AES-256 in GCM mode (confidentiality and tamper detection together). The layout is one byte for the nonce's length, the nonce,
 * then the ciphertext with its authentication tag. [keyProvider] hands out the key; the Keystore one never lets it leave.
 */
internal open class AesGcmCipher(
    private val keyProvider: () -> SecretKey,
    private val onDestroy: () -> Unit = {},
) : SecretCipher {
    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // The nonce is chosen by the cipher itself: the Keystore refuses a nonce that the caller picked.
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
        val nonce = cipher.iv
        val body = cipher.doFinal(plain)
        return ByteArray(1 + nonce.size + body.size).also {
            it[0] = nonce.size.toByte()
            nonce.copyInto(it, 1)
            body.copyInto(it, 1 + nonce.size)
        }
    }

    override fun decrypt(sealed: ByteArray): ByteArray {
        if (sealed.isEmpty()) throw GeneralSecurityException("Empty secret")
        val nonceLength = sealed[0].toInt() and 0xFF
        if (nonceLength < MIN_NONCE_BYTES || sealed.size <= 1 + nonceLength) throw GeneralSecurityException("Malformed secret")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(TAG_BITS, sealed, 1, nonceLength))
        return cipher.doFinal(sealed, 1 + nonceLength, sealed.size - 1 - nonceLength)
    }

    override fun destroyKey() = onDestroy()

    companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val MIN_NONCE_BYTES = 12
    }
}

/** The cipher whose key lives in the Android Keystore, under [alias]: created on first use, never exported. */
internal class KeystoreCipher(private val alias: String = DEFAULT_ALIAS) :
    AesGcmCipher(keyProvider = { loadOrCreate(alias) }, onDestroy = { delete(alias) }) {
    companion object {
        const val DEFAULT_ALIAS = "lectio_ai_cloud_key"
        private const val PROVIDER = "AndroidKeyStore"
        private const val KEY_BITS = 256

        @Synchronized
        private fun loadOrCreate(alias: String): SecretKey {
            val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
            (store.getKey(alias, null) as? SecretKey)?.let { return it }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            generator.init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(KEY_BITS)
                    .build(),
            )
            return generator.generateKey()
        }

        @Synchronized
        private fun delete(alias: String) {
            val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
            if (store.containsAlias(alias)) store.deleteEntry(alias)
        }
    }
}

/**
 * The person's API key: encrypted with [cipher], the ciphertext in a private preferences file. The key is never logged. It leaves
 * this module by one door only, [LectioAi.cloudKey], for the synchronisation to seal it into the person's own Drive folder. A
 * ciphertext that cannot be read (the phone was restored from a backup, the Keystore key was lost) is treated as no key at all.
 */
internal class CloudKeyStore(private val preferences: SharedPreferences, private val cipher: SecretCipher) {
    /** True when something is stored. It does not decrypt it: whether it can be read is found out when it is used. */
    fun hasKey(): Boolean = preferences.contains(ENTRY)

    /** Stores [key] encrypted. Returns false (and stores nothing) when the phone's key storage fails. */
    fun save(key: String): Boolean =
        try {
            val sealed = cipher.encrypt(key.toByteArray(Charsets.UTF_8))
            preferences.edit().putString(ENTRY, Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()
        } catch (_: GeneralSecurityException) {
            false
        } catch (_: RuntimeException) {
            // The Keystore reports some failures (a locked or broken provider) as plain runtime exceptions.
            false
        }

    /** The key, or null when there is none or it cannot be decrypted (then the stored ciphertext is erased). */
    fun load(): String? {
        val stored = preferences.getString(ENTRY, null) ?: return null
        return try {
            String(cipher.decrypt(Base64.decode(stored, Base64.NO_WRAP)), Charsets.UTF_8).takeIf { it.isNotEmpty() }
        } catch (_: GeneralSecurityException) {
            erase()
            null
        } catch (_: IllegalArgumentException) {
            erase()
            null
        } catch (_: RuntimeException) {
            erase()
            null
        }
    }

    /** Removes the ciphertext and the encryption key with it. */
    fun erase() {
        preferences.edit().remove(ENTRY).commit()
        try {
            cipher.destroyKey()
        } catch (_: GeneralSecurityException) {
            // Without a Keystore there is nothing more to remove.
        } catch (_: RuntimeException) {
            // Same.
        }
    }

    companion object {
        const val FILE = "lectio_ai_secret"
        private const val ENTRY = "cloud_key"

        fun open(context: Context, cipher: SecretCipher = KeystoreCipher()): CloudKeyStore =
            CloudKeyStore(context.getSharedPreferences(FILE, Context.MODE_PRIVATE), cipher)
    }
}
