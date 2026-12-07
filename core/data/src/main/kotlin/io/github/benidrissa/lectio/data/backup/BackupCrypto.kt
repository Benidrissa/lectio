package io.github.benidrissa.lectio.data.backup

import io.github.benidrissa.lectio.data.BackupFailure
import io.github.benidrissa.lectio.data.BackupFailureException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * The container of a backup: a header, then the payload cut into chunks that are each encrypted with AES-256-GCM, so that a large
 * library is written and read as a stream, one chunk at a time.
 *
 * ```
 * header (58 bytes, all of it authenticated)
 *   "LECTIOBK" | version u8 | kdf u8 (1 = PBKDF2-HMAC-SHA256) | iterations u32 | salt length u8 | salt (16)
 *   | nonce prefix (7) | chunk size u32 | check (16)
 * chunk, repeated
 *   u32: ciphertext length, with the top bit set on the last chunk | ciphertext (at most chunk size + 16 for the GCM tag)
 * ```
 *
 * Keys: PBKDF2-HMAC-SHA256 of the password and a random salt gives a master key; the AES key and the key of the check are derived
 * from it with HMAC. The check (HMAC of the header) tells a wrong password from a damaged file without decrypting anything.
 * The nonce of each chunk is the 7-byte prefix, the chunk counter and a last-chunk flag, and the whole header is the associated
 * data. So chunks cannot be reordered, cut at a chunk boundary (the last-chunk flag would be missing), or taken from another file.
 */
internal object BackupCrypto {
    const val DEFAULT_ITERATIONS = 310_000
    const val CHUNK_SIZE = 64 * 1024

    private const val MAGIC = "LECTIOBK"
    private const val VERSION = 1
    private const val KDF_PBKDF2_SHA256 = 1
    private const val SALT_SIZE = 16
    private const val PREFIX_SIZE = 7
    private const val CHECK_SIZE = 16
    private const val TAG_SIZE = 16
    private const val HEADER_SIZE = 8 + 1 + 1 + 4 + 1 + SALT_SIZE + PREFIX_SIZE + 4 + CHECK_SIZE
    private const val LAST_FLAG = 0x80000000.toInt()
    private const val MIN_ITERATIONS = 1_000
    private const val MAX_ITERATIONS = 10_000_000
    private const val MAX_CHUNK_SIZE = 1 shl 24

    private val random = SecureRandom()

    private class Keys(val cipherKey: SecretKeySpec, val checkKey: SecretKeySpec)

    /** Writes the header to [sink] and returns the stream that encrypts what is written to it. [iterations] is for tests only. */
    fun encrypt(sink: OutputStream, password: CharArray, iterations: Int = DEFAULT_ITERATIONS): EncryptingOutputStream {
        val salt = ByteArray(SALT_SIZE).also(random::nextBytes)
        val prefix = ByteArray(PREFIX_SIZE).also(random::nextBytes)
        val keys = deriveKeys(password, salt, iterations)
        val unchecked =
            ByteBuffer.allocate(HEADER_SIZE - CHECK_SIZE)
                .put(MAGIC.toByteArray(Charsets.US_ASCII))
                .put(VERSION.toByte())
                .put(KDF_PBKDF2_SHA256.toByte())
                .putInt(iterations)
                .put(SALT_SIZE.toByte())
                .put(salt)
                .put(prefix)
                .putInt(CHUNK_SIZE)
                .array()
        val header = unchecked + headerCheck(keys, unchecked)
        sink.write(header)
        return EncryptingOutputStream(sink, keys.cipherKey, header, prefix, CHUNK_SIZE)
    }

    /**
     * Reads and verifies the header of [source], and returns the stream of decrypted bytes.
     * Throws [BackupFailureException]: NOT_A_BACKUP, TOO_NEW, TRUNCATED, CORRUPTED or WRONG_PASSWORD.
     */
    fun decrypt(source: InputStream, password: CharArray): DecryptingInputStream {
        val magic = MAGIC.toByteArray(Charsets.US_ASCII)
        val start = ByteArray(magic.size)
        val read = readUpTo(source, start)
        if (read < magic.size || !start.contentEquals(magic)) throw BackupFailureException(BackupFailure.NOT_A_BACKUP)
        val header = ByteArray(HEADER_SIZE)
        System.arraycopy(start, 0, header, 0, start.size)
        if (readUpTo(source, header, start.size) < HEADER_SIZE - start.size) throw BackupFailureException(BackupFailure.TRUNCATED)

        val buffer = ByteBuffer.wrap(header)
        buffer.position(magic.size)
        val version = buffer.get().toInt() and 0xFF
        val kdf = buffer.get().toInt() and 0xFF
        if (version > VERSION || kdf != KDF_PBKDF2_SHA256) throw BackupFailureException(BackupFailure.TOO_NEW)
        if (version < 1) throw BackupFailureException(BackupFailure.CORRUPTED)
        val iterations = buffer.getInt()
        val saltSize = buffer.get().toInt() and 0xFF
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS || saltSize != SALT_SIZE) throw BackupFailureException(BackupFailure.CORRUPTED)
        val salt = ByteArray(SALT_SIZE).also(buffer::get)
        val prefix = ByteArray(PREFIX_SIZE).also(buffer::get)
        val chunkSize = buffer.getInt()
        if (chunkSize !in 1..MAX_CHUNK_SIZE) throw BackupFailureException(BackupFailure.CORRUPTED)
        val storedCheck = ByteArray(CHECK_SIZE).also(buffer::get)

        val keys = deriveKeys(password, salt, iterations)
        val expected = headerCheck(keys, header.copyOf(HEADER_SIZE - CHECK_SIZE))
        if (!MessageDigest.isEqual(expected, storedCheck)) throw BackupFailureException(BackupFailure.WRONG_PASSWORD)
        return DecryptingInputStream(source, keys.cipherKey, header, prefix, chunkSize)
    }

    private fun deriveKeys(password: CharArray, salt: ByteArray, iterations: Int): Keys {
        // The same visible password must give the same key whatever keyboard typed it (composed or decomposed accents).
        val normalized = Normalizer.normalize(String(password), Normalizer.Form.NFKC).toCharArray()
        val spec = PBEKeySpec(normalized, salt, iterations, 256)
        try {
            val master = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return Keys(
                cipherKey = SecretKeySpec(hmac(master, "lectio-backup-aes-v1".toByteArray()), "AES"),
                checkKey = SecretKeySpec(hmac(master, "lectio-backup-check-v1".toByteArray()), "HmacSHA256"),
            )
        } finally {
            spec.clearPassword()
            normalized.fill('\u0000')
        }
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    private fun headerCheck(keys: Keys, unchecked: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(keys.checkKey)
            doFinal(unchecked).copyOf(CHECK_SIZE)
        }

    private fun cipher(mode: Int, key: SecretKeySpec, header: ByteArray, prefix: ByteArray, counter: Int, last: Boolean): Cipher {
        val nonce = ByteBuffer.allocate(12).put(prefix).putInt(counter).put(if (last) 1 else 0).array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(TAG_SIZE * 8, nonce))
            updateAAD(header)
        }
    }

    /** Reads up to the size of [into] bytes starting at [offset]; returns how many were read (fewer only at the end of the stream). */
    private fun readUpTo(source: InputStream, into: ByteArray, offset: Int = 0): Int {
        var total = 0
        while (offset + total < into.size) {
            val n = source.read(into, offset + total, into.size - offset - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    /** Encrypts what is written, chunk by chunk. [close] writes the last chunk; [abort] leaves the file visibly unfinished. */
    class EncryptingOutputStream internal constructor(
        private val sink: OutputStream,
        private val key: SecretKeySpec,
        private val header: ByteArray,
        private val prefix: ByteArray,
        private val chunkSize: Int,
    ) : OutputStream() {
        private val buffer = ByteArray(chunkSize)
        private var filled = 0
        private var counter = 0
        private var closed = false

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            check(!closed) { "Stream closed" }
            var offset = off
            var remaining = len
            while (remaining > 0) {
                // A full chunk is only written when more data follows, so that the last chunk is known when it is written.
                if (filled == chunkSize) emit(last = false)
                val n = minOf(remaining, chunkSize - filled)
                System.arraycopy(b, offset, buffer, filled, n)
                filled += n
                offset += n
                remaining -= n
            }
        }

        override fun flush() {
            sink.flush()
        }

        private fun emit(last: Boolean) {
            val encrypted =
                try {
                    cipher(Cipher.ENCRYPT_MODE, key, header, prefix, counter, last).doFinal(buffer, 0, filled)
                } catch (e: GeneralSecurityException) {
                    throw IOException("Encryption failed", e)
                }
            sink.write(ByteBuffer.allocate(4).putInt(if (last) encrypted.size or LAST_FLAG else encrypted.size).array())
            sink.write(encrypted)
            counter++
            filled = 0
        }

        /** Writes the last chunk and closes the sink. */
        override fun close() {
            if (closed) return
            closed = true
            try {
                emit(last = true)
                sink.flush()
            } finally {
                sink.close()
            }
        }

        /** Closes the sink without a last chunk: whoever reads the file later finds it truncated, not a valid backup. */
        fun abort() {
            if (closed) return
            closed = true
            sink.close()
        }
    }

    /** Decrypts and authenticates chunk by chunk. Reaching the end of the data without the last chunk is a TRUNCATED failure. */
    class DecryptingInputStream internal constructor(
        private val source: InputStream,
        private val key: SecretKeySpec,
        private val header: ByteArray,
        private val prefix: ByteArray,
        private val chunkSize: Int,
    ) : InputStream() {
        private var plain = ByteArray(0)
        private var position = 0
        private var counter = 0
        private var finished = false

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (position >= plain.size) {
                if (finished) return -1
                loadChunk()
            }
            val n = minOf(len, plain.size - position)
            System.arraycopy(plain, position, b, off, n)
            position += n
            return n
        }

        /** Reads to the end, so that the last chunk is verified. Call it once the payload has been consumed. */
        fun drain() {
            val sink = ByteArray(8 * 1024)
            while (read(sink, 0, sink.size) >= 0) {
                // only the checks matter
            }
        }

        override fun close() {
            source.close()
        }

        private fun loadChunk() {
            val lengthBytes = ByteArray(4)
            if (readUpTo(source, lengthBytes) < 4) throw BackupFailureException(BackupFailure.TRUNCATED)
            val raw = ByteBuffer.wrap(lengthBytes).getInt()
            val last = raw and LAST_FLAG != 0
            val size = raw and LAST_FLAG.inv()
            if (size < TAG_SIZE || size > chunkSize + TAG_SIZE) throw BackupFailureException(BackupFailure.CORRUPTED)
            val encrypted = ByteArray(size)
            if (readUpTo(source, encrypted) < size) throw BackupFailureException(BackupFailure.TRUNCATED)
            plain =
                try {
                    cipher(Cipher.DECRYPT_MODE, key, header, prefix, counter, last).doFinal(encrypted)
                } catch (e: AEADBadTagException) {
                    throw BackupFailureException(BackupFailure.CORRUPTED, e)
                } catch (e: GeneralSecurityException) {
                    throw BackupFailureException(BackupFailure.CORRUPTED, e)
                }
            position = 0
            counter++
            finished = last
        }
    }
}
