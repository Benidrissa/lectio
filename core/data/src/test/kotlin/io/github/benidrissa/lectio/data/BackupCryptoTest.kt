package io.github.benidrissa.lectio.data

import io.github.benidrissa.lectio.data.backup.BackupCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Random

/** The container of the backup, without Android: plain JUnit. */
class BackupCryptoTest {
    private val password = "mot de passe".toCharArray()
    private val iterations = 2_000
    private val chunk = BackupCrypto.CHUNK_SIZE

    private fun payload(size: Int): ByteArray = ByteArray(size).also { Random(size.toLong()).nextBytes(it) }

    private fun encrypt(data: ByteArray, writeSizes: Int = data.size.coerceAtLeast(1)): ByteArray {
        val out = ByteArrayOutputStream()
        BackupCrypto.encrypt(out, password, iterations).use { stream ->
            var offset = 0
            while (offset < data.size) {
                val n = minOf(writeSizes, data.size - offset)
                stream.write(data, offset, n)
                offset += n
            }
        }
        return out.toByteArray()
    }

    private fun decrypt(bytes: ByteArray, withPassword: CharArray = password): ByteArray {
        val stream = BackupCrypto.decrypt(ByteArrayInputStream(bytes), withPassword)
        val result = stream.readBytes()
        stream.drain()
        return result
    }

    private fun failureOf(block: () -> Unit): BackupFailure {
        try {
            block()
        } catch (e: BackupFailureException) {
            return e.failure
        }
        fail("Expected a BackupFailureException")
        throw AssertionError()
    }

    @Test
    fun dataOfEverySizeAroundTheChunkBoundariesRoundTrips() {
        for (size in listOf(0, 1, 15, 16, 17, chunk - 1, chunk, chunk + 1, 2 * chunk, 3 * chunk + 17)) {
            val data = payload(size)
            assertArrayEquals("size $size", data, decrypt(encrypt(data)))
        }
    }

    @Test
    fun smallAndOddWritesGiveTheSameResult() {
        val data = payload(chunk * 2 + 5)
        assertArrayEquals(data, decrypt(encrypt(data, writeSizes = 1000)))
        assertArrayEquals(data, decrypt(encrypt(data, writeSizes = chunk + 3)))
        val single = ByteArrayOutputStream()
        BackupCrypto.encrypt(single, password, iterations).use { stream -> data.forEach { stream.write(it.toInt()) } }
        assertArrayEquals(data, decrypt(single.toByteArray()))
    }

    @Test
    fun theFileSizeOnlyAddsTheHeaderAndAFewBytesPerChunk() {
        val data = payload(10 * chunk)
        val encrypted = encrypt(data)
        // Header of 58 bytes, then 10 chunks that each add a 4-byte length and a 16-byte tag.
        assertEquals(data.size + 58 + 10 * 20, encrypted.size)
    }

    @Test
    fun aWrongPasswordIsToldApartFromADamagedFile() {
        val encrypted = encrypt(payload(1000))
        assertEquals(BackupFailure.WRONG_PASSWORD, failureOf { decrypt(encrypted, "autre".toCharArray()) })
        val damaged = encrypted.copyOf().also { it[encrypted.size - 3] = (it[encrypted.size - 3].toInt() xor 0x10).toByte() }
        assertEquals(BackupFailure.CORRUPTED, failureOf { decrypt(damaged) })
        // The header is authenticated: changing a parameter in it is caught by the password check.
        val header = encrypted.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }
        assertEquals(BackupFailure.WRONG_PASSWORD, failureOf { decrypt(header) })
    }

    @Test
    fun cuttingAtAChunkBoundaryIsDetectedBecauseTheLastChunkIsMarked() {
        val encrypted = encrypt(payload(3 * chunk + 100))
        val secondChunk = 58 + 4 + (ByteBuffer.wrap(encrypted, 58, 4).int and 0x7FFFFFFF)
        assertEquals(BackupFailure.TRUNCATED, failureOf { decrypt(encrypted.copyOf(secondChunk)) })
        assertEquals(BackupFailure.TRUNCATED, failureOf { decrypt(encrypted.copyOf(encrypted.size - 1)) })
        assertEquals(BackupFailure.TRUNCATED, failureOf { decrypt(encrypted.copyOf(40)) })
    }

    @Test
    fun reorderingChunksOrMarkingAChunkAsLastIsDetected() {
        val encrypted = encrypt(payload(3 * chunk + 100))
        val size = 4 + chunk + 16
        val start = 58
        // Swap the first two chunks (same length).
        val swapped = encrypted.copyOf()
        System.arraycopy(encrypted, start + size, swapped, start, size)
        System.arraycopy(encrypted, start, swapped, start + size, size)
        assertEquals(BackupFailure.CORRUPTED, failureOf { decrypt(swapped) })

        // Claim that the first chunk is the last one.
        val early = encrypted.copyOf().also { it[start] = (it[start].toInt() or 0x80).toByte() }
        assertEquals(BackupFailure.CORRUPTED, failureOf { decrypt(early) })
    }

    @Test
    fun anAbortedExportLeavesAFileThatNeverLooksFinished() {
        val out = ByteArrayOutputStream()
        val stream = BackupCrypto.encrypt(out, password, iterations)
        stream.write(payload(2 * chunk + 10))
        stream.abort()
        stream.abort()

        assertEquals(BackupFailure.TRUNCATED, failureOf { decrypt(out.toByteArray()) })
    }

    @Test
    fun filesThatAreNotBackupsOrComeFromTheFutureAreRecognised() {
        assertEquals(BackupFailure.NOT_A_BACKUP, failureOf { decrypt(ByteArray(0)) })
        assertEquals(BackupFailure.NOT_A_BACKUP, failureOf { decrypt("PK\u0003\u0004 a zip file".toByteArray()) })
        assertEquals(BackupFailure.NOT_A_BACKUP, failureOf { decrypt("LECTIO".toByteArray()) })
        val future = encrypt(payload(10)).also { it[8] = 2 }
        assertEquals(BackupFailure.TOO_NEW, failureOf { decrypt(future) })
        val absurd = encrypt(payload(10)).also { ByteBuffer.wrap(it).putInt(10, Int.MAX_VALUE) }
        assertEquals("a huge iteration count must not make the phone work for hours", BackupFailure.CORRUPTED, failureOf { decrypt(absurd) })
    }

    @Test
    fun everyFileIsUniqueEvenForTheSameDataAndPassword() {
        val data = payload(500)
        assertFalse(encrypt(data).contentEquals(encrypt(data)))
    }
}
