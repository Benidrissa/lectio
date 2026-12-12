package io.github.benidrissa.lectio.sync

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.benidrissa.lectio.model.SyncAccount
import io.github.benidrissa.lectio.model.SyncReport
import kotlinx.serialization.Serializable
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and decrypts what must not be read off the phone's storage. The seam between the phone's hardware-backed key storage
 * (which a unit test does not have) and the rest. The same construction as the one that keeps the AI key in `:core:ai`, with a key
 * of its own: forgetting the Google account never touches the AI key.
 */
internal interface SecretBox {
    /** The result holds everything needed to open it again (the nonce included) except the key. */
    fun seal(plain: ByteArray): ByteArray

    /** Throws [GeneralSecurityException] when the key is gone, or the data was altered or sealed with another key. */
    fun open(sealed: ByteArray): ByteArray

    /** Throws the key away, so that the next [seal] makes a new one. Whatever was sealed before can never be opened again. */
    fun reset() = Unit
}

/** What is stored is not something a box sealed: no key will ever open it. */
internal class MalformedSecretException(message: String) : GeneralSecurityException(message)

/**
 * The phone's key storage could not be used this time (locked, busy, just started). What is sealed is still there: it must not be
 * taken for "nothing is saved", or a passing failure would unlink the account and throw the person's identifiers away.
 */
internal class SecretStorageException(cause: Throwable) : java.io.IOException("The key storage is not available", cause)

/** AES-256 in GCM mode: one byte for the nonce's length, the nonce, then the ciphertext with its authentication tag. */
internal open class AesGcmBox(private val key: () -> SecretKey) : SecretBox {
    override fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // The nonce is chosen by the cipher itself: the Keystore refuses one that the caller picked.
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val nonce = cipher.iv
        val body = cipher.doFinal(plain)
        return ByteArray(1 + nonce.size + body.size).also {
            it[0] = nonce.size.toByte()
            nonce.copyInto(it, 1)
            body.copyInto(it, 1 + nonce.size)
        }
    }

    override fun open(sealed: ByteArray): ByteArray {
        if (sealed.isEmpty()) throw MalformedSecretException("Empty secret")
        val nonceLength = sealed[0].toInt() and 0xFF
        if (nonceLength < MIN_NONCE_BYTES || sealed.size <= 1 + nonceLength) throw MalformedSecretException("Malformed secret")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 1, nonceLength))
        return cipher.doFinal(sealed, 1 + nonceLength, sealed.size - 1 - nonceLength)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val MIN_NONCE_BYTES = 12
    }
}

/** The box whose key lives in the Android Keystore: created on first use, never exported. */
internal class KeystoreBox(private val alias: String = "lectio_sync_key") : AesGcmBox({ loadOrCreate(alias) }) {
    override fun reset() {
        try {
            val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
            if (store.containsAlias(alias)) store.deleteEntry(alias)
        } catch (_: GeneralSecurityException) {
            // Without a key storage there is no key to throw away.
        } catch (_: RuntimeException) {
            // Same.
        } catch (_: java.io.IOException) {
            // Same.
        }
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"

        @Synchronized
        fun loadOrCreate(alias: String): SecretKey {
            val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
            (store.getKey(alias, null) as? SecretKey)?.let { return it }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            generator.init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return generator.generateKey()
        }
    }
}

/** What is kept sealed: the Google client the person typed, and Google's authorisation for their account. */
internal class Secrets(val client: GoogleClient?, val refreshToken: String?)

/**
 * What the synchronisation keeps on this device, in a private preferences file: sealed, the Google client the person typed and,
 * apart from it, Google's authorisation; in clear, the name of the account, the two choices of the person and the last report.
 * Nothing of it is ever synchronised, and none of it is in a backup.
 *
 * The client and the authorisation are two entries, so that forgetting the authorisation never needs to open anything: it must
 * work, and leave the client alone, even when the key storage cannot be used at that moment.
 */
internal class SyncSecrets(private val preferences: SharedPreferences, private val box: SecretBox) {
    @Serializable
    private data class SealedClient(val id: String = "", val secret: String = "")

    /**
     * What is sealed, or null when there is nothing or it can never be opened again (the phone was restored, the key was lost).
     * Throws [SecretStorageException] when it is there and the key storage cannot be used just now.
     */
    @Synchronized
    fun load(): Secrets? {
        val client =
            read(CLIENT)?.let { text ->
                try {
                    SyncJson.decodeFromString(SealedClient.serializer(), text).takeIf { it.id.isNotEmpty() && it.secret.isNotEmpty() }?.let { GoogleClient(it.id, it.secret) }
                } catch (_: Exception) {
                    null
                }
            }
        val refreshToken = read(AUTHORISATION)?.takeIf { it.isNotEmpty() }
        return if (client == null && refreshToken == null) null else Secrets(client, refreshToken)
    }

    /** Remembers the client the person typed. False when the phone's key storage fails. */
    @Synchronized
    fun saveClient(client: GoogleClient): Boolean = write(CLIENT, SyncJson.encodeToString(SealedClient.serializer(), SealedClient(client.id, client.secret)))

    /**
     * Keeps the authorisation Google just gave, with the client it was given to. False when the key storage fails. A key that
     * can no longer seal anything (some phones leave one behind after a reset of their key storage) is thrown away once and made
     * again: at this point nothing that is sealed is worth keeping, since everything is being written anew.
     */
    @Synchronized
    fun saveAuthorisation(client: GoogleClient, refreshToken: String): Boolean {
        if (saveClient(client) && write(AUTHORISATION, refreshToken)) return true
        preferences.edit().remove(CLIENT).remove(AUTHORISATION).commit()
        box.reset()
        if (saveClient(client) && write(AUTHORISATION, refreshToken)) return true
        preferences.edit().remove(AUTHORISATION).commit()
        return false
    }

    /** Forgets Google's authorisation and the account. The client the person typed is kept: linking again does not ask for it. */
    @Synchronized
    fun forgetAuthorisation() {
        preferences.edit().remove(AUTHORISATION).remove(ACCOUNT_EMAIL).remove(ACCOUNT_NAME).remove(REPORT).commit()
    }

    var account: SyncAccount?
        get() = preferences.getString(ACCOUNT_EMAIL, null)?.let { SyncAccount(it, preferences.getString(ACCOUNT_NAME, null)) }
        set(value) {
            preferences.edit().apply {
                if (value == null) remove(ACCOUNT_EMAIL).remove(ACCOUNT_NAME) else putString(ACCOUNT_EMAIL, value.email).putString(ACCOUNT_NAME, value.name)
            }.commit()
        }

    var auto: Boolean
        get() = preferences.getBoolean(AUTO, true)
        set(value) {
            preferences.edit().putBoolean(AUTO, value).commit()
        }

    var wifiOnly: Boolean
        get() = preferences.getBoolean(WIFI_ONLY, true)
        set(value) {
            preferences.edit().putBoolean(WIFI_ONLY, value).commit()
        }

    var report: SyncReport?
        get() =
            try {
                preferences.getString(REPORT, null)?.let { SyncJson.decodeFromString(StoredReport.serializer(), it).toReport() }
            } catch (_: Exception) {
                null
            }
        set(value) {
            preferences.edit().apply {
                if (value == null) remove(REPORT) else putString(REPORT, SyncJson.encodeToString(StoredReport.serializer(), StoredReport.of(value)))
            }.commit()
        }

    @Serializable
    private data class StoredReport(
        val at: Long = 0,
        val documents: Int = 0,
        val sent: Int = 0,
        val received: Int = 0,
        val removed: Int = 0,
        val waitingForWifi: Int = 0,
        val failed: Int = 0,
        val newerVersionSeen: Boolean = false,
        val aiSent: Int = 0,
        val aiReceived: Int = 0,
        val historySent: Int = 0,
        val historyReceived: Int = 0,
        val gameSent: Int = 0,
        val gameReceived: Int = 0,
    ) {
        fun toReport() =
            SyncReport(at, documents, sent, received, removed, waitingForWifi, failed, newerVersionSeen, aiSent, aiReceived, historySent, historyReceived, gameSent, gameReceived)

        companion object {
            fun of(r: SyncReport) = StoredReport(r.at, r.documents, r.sent, r.received, r.removed, r.waitingForWifi, r.failed, r.newerVersionSeen, r.aiSent, r.aiReceived, r.historySent, r.historyReceived, r.gameSent, r.gameReceived)
        }
    }

    /** The text sealed under [entry], or null when there is none or it can never be opened again. */
    private fun read(entry: String): String? {
        val stored = preferences.getString(entry, null) ?: return null
        val plain =
            try {
                box.open(Base64.decode(stored, Base64.NO_WRAP))
            } catch (_: IllegalArgumentException) {
                return null // not Base64: not something this class stored
            } catch (_: MalformedSecretException) {
                return null
            } catch (_: AEADBadTagException) {
                return null // sealed with a key that no longer exists
            } catch (_: KeyPermanentlyInvalidatedException) {
                return null
            } catch (e: GeneralSecurityException) {
                throw SecretStorageException(e)
            } catch (e: RuntimeException) {
                // The Keystore reports a locked or busy provider as a plain runtime exception.
                throw SecretStorageException(e)
            }
        return String(plain, Charsets.UTF_8)
    }

    private fun write(entry: String, text: String): Boolean =
        try {
            val bytes = box.seal(text.toByteArray(Charsets.UTF_8))
            preferences.edit().putString(entry, Base64.encodeToString(bytes, Base64.NO_WRAP)).commit()
        } catch (_: GeneralSecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }

    companion object {
        const val FILE = "lectio_sync"
        private const val CLIENT = "sealed_client"
        private const val AUTHORISATION = "sealed_authorisation"
        private const val ACCOUNT_EMAIL = "account_email"
        private const val ACCOUNT_NAME = "account_name"
        private const val AUTO = "auto"
        private const val WIFI_ONLY = "wifi_only"
        private const val REPORT = "report"

        fun open(context: Context, box: SecretBox = KeystoreBox()): SyncSecrets = SyncSecrets(context.getSharedPreferences(FILE, Context.MODE_PRIVATE), box)
    }
}
